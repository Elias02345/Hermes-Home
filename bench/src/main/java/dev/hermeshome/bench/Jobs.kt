package dev.hermeshome.bench

import android.app.ActivityManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import com.k2fsa.sherpa.onnx.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt

/** Each job runs alone in a fresh process, so one crash or OOM only costs that one result. */
object Jobs {
    private const val KROKO = "sherpa-onnx-streaming-zipformer-de-kroko-2025-08-06"
    private const val NEMOTRON = "sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11"
    private const val CANARY = "sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8"
    private const val FASTCONF = "sherpa-onnx-nemo-fast-conformer-transducer-be-de-en-es-fr-hr-it-pl-ru-uk-20k-int8"
    private const val PARAKEET = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
    private const val SUPERTONIC = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11"
    private val SPEAKER = mapOf(
        "campplus" to "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx",
        "eres2netv2" to "3dspeaker_speech_eres2netv2_sv_zh-cn_16k-common.onnx",
        "resnet34" to "wespeaker_en_voxceleb_resnet34_LM.onnx",
    )

    fun suite(): List<String> = buildList {
        add("device")
        add("gen")
        for (steps in listOf(2, 5, 8)) for (t in listOf(2, 4)) add("tts/supertonic/$steps/$t")
        add("wake")
        for (m in listOf("kroko", "canary", "fastconf", "nemotron", "parakeet")) for (t in listOf(2, 4)) add("stt/$m/$t")
        SPEAKER.keys.forEach { add("spk/$it") }
        add("mem/kroko")
        add("mem/nemotron")
    }

    fun run(env: Env, job: String): JSONObject {
        val p = job.split("/")
        return when (p[0]) {
            "device" -> device(env)
            "gen" -> gen(env)
            "tts" -> tts(env, p[2].toInt(), p[3].toInt())
            "wake" -> wake(env)
            "stt" -> stt(env, p[1], p[2].toInt())
            "spk" -> speaker(env, p[1])
            "mem" -> memory(env, p[1])
            "soak" -> soak(env, p[1].toInt(), p[2])
            else -> error("unbekannter Job $job")
        }
    }

    // ---- Geraet ----

    private fun device(env: Env): JSONObject {
        val mi = ActivityManager.MemoryInfo().also { env.ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val cpu = File("/proc/cpuinfo").readLines()
        val feats = cpu.firstOrNull { it.startsWith("Features") || it.startsWith("flags") }?.substringAfter(":")?.trim().orEmpty()
        return JSONObject()
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}").put("device", Build.DEVICE)
            .put("android", Build.VERSION.RELEASE).put("display", Build.DISPLAY).put("abi", Build.SUPPORTED_ABIS[0])
            .put("ramMb", mi.totalMem / 1048576).put("freeMb", mi.availMem / 1048576)
            .put("cores", Runtime.getRuntime().availableProcessors())
            .put("asimddp", "asimddp" in feats.split(" ")).put("asimdhp", "asimdhp" in feats.split(" ")).put("features", feats)
            .put("crossWindowBlur", env.ctx.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled)
            .put("aec", AcousticEchoCanceler.isAvailable()).put("ns", NoiseSuppressor.isAvailable())
            .put("su", listOf("/system/bin/su", "/system/xbin/su", "/product/bin/su").any { File(it).exists() } || Root.available())
            .put("thermal", thermal(env.ctx))
    }

    // ---- TTS ----

    private fun need(env: Env, name: String): File = env.model(name) ?: throw Missing(name)

    private fun supertonic(env: Env, threads: Int): OfflineTts {
        val d = need(env, SUPERTONIC)
        fun f(n: String) = File(d, n).path
        return OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(
            supertonic = OfflineTtsSupertonicModelConfig(
                durationPredictor = f("duration_predictor.int8.onnx"), textEncoder = f("text_encoder.int8.onnx"),
                vectorEstimator = f("vector_estimator.int8.onnx"), vocoder = f("vocoder.int8.onnx"),
                ttsJson = f("tts.json"), unicodeIndexer = f("unicode_indexer.bin"), voiceStyle = f("voice.bin")),
            numThreads = threads)))
    }

    private fun genCfg(sid: Int, steps: Int, lang: String = "de") =
        GenerationConfig(sid = sid, numSteps = steps, extra = mapOf("lang" to lang))

    /** Synthetic reference speech: comparable across devices. Real recordings come from the live tests. */
    private fun gen(env: Env): JSONObject {
        val tts = supertonic(env, 4)
        val voices = tts.numSpeakers()
        var n = 0
        fun save(name: String, text: String, sid: Int, lang: String) {
            val a = tts.generateWithConfig(text, genCfg(sid, 8, lang))
            writeWav(File(env.audio, "$name.wav"), resample(a.samples, a.sampleRate, RATE)); n++
        }
        SENTENCES.forEachIndexed { i, s -> for (v in 0 until minOf(3, voices)) save("de_${i}_$v", s, v, "de") }
        for (v in 0 until minOf(10, voices)) { save("wake_en_$v", "Hey Hermes!", v, "en"); save("wake_de_$v", "Hey Hermes!", v, "de") }
        listOf("Hey Thomas, kommst du?", "Das ist ein ganz normaler Satz.", "Hermine liest ein Buch.", "Alexa, mach das Licht an.")
            .forEachIndexed { i, s -> for (v in 0 until minOf(5, voices)) save("neg_${i}_$v", s, v, "de") }
        tts.release()
        return JSONObject().put("files", n).put("voices", voices).put("sampleRate", "16k")
    }

    private fun tts(env: Env, steps: Int, threads: Int): JSONObject {
        val before = pssMb()
        val (tts, load) = timed { supertonic(env, threads) }
        tts.generateWithConfig("Hallo.", genCfg(0, steps)) // warm-up
        val rows = JSONArray(); var audio = 0.0; var comp = 0.0; var first = 0.0
        val texts = SENTENCES.take(4)
        for (s in texts) {
            val t0 = SystemClock.elapsedRealtimeNanos(); var tFirst = 0.0
            val (a, dt) = timed {
                // Must be a real class: sherpa-onnx looks up invoke([F)Ljava/lang/Integer; which Kotlin lambdas lack.
                tts.generateWithConfigAndCallback(s, genCfg(0, steps), object : (FloatArray) -> Int {
                    override fun invoke(samples: FloatArray): Int {
                        if (tFirst == 0.0) tFirst = (SystemClock.elapsedRealtimeNanos() - t0) / 1e9
                        return 1
                    }
                })
            }
            val dur = a.samples.size.toDouble() / a.sampleRate
            audio += dur; comp += dt; first += tFirst
            rows.put(JSONObject().put("audioS", round3(dur)).put("computeS", round3(dt)).put("firstS", round3(tFirst)))
        }
        // Short acknowledgement: what the user hears first in practice.
        val (_, ack) = timed { tts.generateWithConfig("Alles klar, ich kümmere mich darum.", genCfg(0, steps)) }
        val r = JSONObject().put("loadS", round3(load)).put("rtf", round3(comp / audio)).put("firstAudioS", round3(first / texts.size))
            .put("shortReplyS", round3(ack)).put("pssMb", pssMb() - before).put("rows", rows).put("thermal", thermal(env.ctx))
        tts.release()
        return r
    }

    // ---- STT ----

    private fun onlineRec(env: Env, name: String, threads: Int): OnlineRecognizer {
        val d = need(env, if (name == "kroko") KROKO else NEMOTRON)
        val int8 = File(d, "encoder.int8.onnx").exists()
        fun f(n: String) = File(d, if (int8) "$n.int8.onnx" else "$n.onnx").path
        return OnlineRecognizer(config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(RATE, 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(f("encoder"), f("decoder"), f("joiner")),
                tokens = File(d, "tokens.txt").path, numThreads = threads),
            enableEndpoint = false))
    }

    private fun offlineRec(env: Env, name: String, threads: Int): OfflineRecognizer {
        val d = need(env, when (name) { "canary" -> CANARY; "fastconf" -> FASTCONF; else -> PARAKEET })
        fun f(n: String) = File(d, "$n.int8.onnx").takeIf { it.exists() }?.path ?: File(d, "$n.onnx").path
        val m = OfflineModelConfig(tokens = File(d, "tokens.txt").path, numThreads = threads)
        if (name == "canary") m.canary = OfflineCanaryModelConfig(f("encoder"), f("decoder"), "de", "de", true)
        else { m.transducer = OfflineTransducerModelConfig(f("encoder"), f("decoder"), f("joiner")); m.modelType = "nemo_transducer" }
        return OfflineRecognizer(config = OfflineRecognizerConfig(featConfig = FeatureConfig(RATE, 80), modelConfig = m))
    }

    /** `tail` is the compute time after the last sample (perceived latency). */
    class Hyp(val text: String, val compute: Double, val tail: Double, val worstChunk: Double)

    fun online(rec: OnlineRecognizer, x: FloatArray, onText: ((String) -> Unit)? = null): Hyp {
        val s = rec.createStream()
        s.setOption("language", "de")
        var compute = 0.0; var worst = 0.0
        val step = RATE / 10
        var p = 0
        while (p < x.size) {
            val (_, dt) = timed {
                s.acceptWaveform(x.copyOfRange(p, minOf(p + step, x.size)), RATE)
                while (rec.isReady(s)) rec.decode(s)
            }
            compute += dt; worst = maxOf(worst, dt); p += step
            onText?.invoke(rec.getResult(s).text)
        }
        val (_, tail) = timed {
            s.acceptWaveform(FloatArray(RATE * 6 / 10), RATE); s.inputFinished()
            while (rec.isReady(s)) rec.decode(s)
        }
        val text = rec.getResult(s).text
        s.release()
        return Hyp(text, compute + tail, tail, worst)
    }

    fun offline(rec: OfflineRecognizer, x: FloatArray): Hyp {
        val s = rec.createStream()
        val (_, dt) = timed { s.acceptWaveform(x, RATE); rec.decode(s) }
        val t = rec.getResult(s).text
        s.release()
        return Hyp(t, dt, dt, dt)
    }

    fun recognizer(env: Env, name: String, threads: Int): Pair<(FloatArray) -> Hyp, () -> Unit> =
        if (name == "kroko" || name == "nemotron") {
            val r = onlineRec(env, name, threads); Pair({ x: FloatArray -> online(r, x) }, { r.release() })
        } else {
            val r = offlineRec(env, name, threads); Pair({ x: FloatArray -> offline(r, x) }, { r.release() })
        }

    private fun clips(env: Env): List<Pair<String, File>> {
        val l = SENTENCES.indices.flatMap { i -> (0..2).map { v -> SENTENCES[i] to File(env.audio, "de_${i}_$v.wav") } }.filter { it.second.exists() }
        if (l.isEmpty()) throw Missing("Testaudio (Job gen)")
        return l
    }

    private fun stt(env: Env, name: String, threads: Int): JSONObject {
        val before = pssMb()
        val (pair, load) = timed { recognizer(env, name, threads) }
        val (rec, free) = pair
        val cl = clips(env)
        rec(readWav(cl[0].second)) // warm-up
        var audio = 0.0; var comp = 0.0; var tail = 0.0; var worst = 0.0; var err = 0; var len = 0
        val samples = JSONArray()
        for ((ref, f) in cl) {
            val x = readWav(f); val h = rec(x)
            audio += x.size.toDouble() / RATE; comp += h.compute; tail += h.tail; worst = maxOf(worst, h.worstChunk)
            val (e, n) = wordErrors(ref, h.text); err += e; len += n
            if (samples.length() < 4) samples.put(JSONObject().put("ref", ref).put("hyp", h.text))
        }
        val r = JSONObject().put("loadS", round3(load)).put("rtf", round3(comp / audio)).put("tailS", round3(tail / cl.size))
            .put("worstChunkS", round3(worst)).put("werSynthetic", round3(err.toDouble() / len)).put("clips", cl.size)
            .put("pssMb", pssMb() - before).put("samples", samples).put("thermal", thermal(env.ctx))
        free()
        return r
    }

    // ---- Sprecher ----

    fun extractor(env: Env, name: String) =
        SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(need(env, SPEAKER.getValue(name)).path, 2, false, "cpu"))

    fun embed(ex: SpeakerEmbeddingExtractor, x: FloatArray): FloatArray {
        val s = ex.createStream(); s.acceptWaveform(x, RATE); s.inputFinished()
        val v = ex.compute(s); s.release()
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(v.size) { v[it] / n }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

    private fun speaker(env: Env, name: String): JSONObject {
        val before = pssMb()
        val (ex, load) = timed { extractor(env, name) }
        val cl = clips(env)
        val embs = cl.map { (_, f) -> f.nameWithoutExtension.substringAfterLast('_').toInt() to embed(ex, readWav(f).let { it.copyOf(minOf(it.size, RATE * 5 / 2)) }) }
        val x3 = readWav(cl[0].second).copyOf(RATE * 3)
        val (_, dt) = timed { repeat(5) { embed(ex, x3) } }
        val same = ArrayList<Float>(); val diff = ArrayList<Float>()
        for (i in embs.indices) for (j in 0 until i) (if (embs[i].first == embs[j].first) same else diff).add(cosine(embs[i].second, embs[j].second))
        // Equal error rate on synthetic voices only proves the pipeline; real voices come from the live test.
        val th = (same + diff).sorted()
        val eer = th.minOf { t -> maxOf(same.count { it < t }.toDouble() / same.size, diff.count { it >= t }.toDouble() / diff.size) }
        val r = JSONObject().put("loadS", round3(load)).put("embed3sS", round3(dt / 5)).put("sameMean", round3(same.average()))
            .put("diffMean", round3(diff.average())).put("eerSynthetic", round3(eer)).put("pssMb", pssMb() - before)
        ex.release()
        return r
    }

    // ---- Wake-Word ----

    private fun wake(env: Env): JSONObject {
        listOf("melspectrogram.tflite", "embedding_model.tflite", "hey_hermes.tflite").forEach { need(env, it) }
        fun peak(f: File): Float { val w = WakeWord(env.models); return WakeWord.peak(w, readWav(f)).also { w.close() } }
        fun group(prefix: String) = env.audio.listFiles()!!.filter { it.name.startsWith(prefix) }.sortedBy { it.name }.map { peak(it) }
        val w = WakeWord(env.models)
        val (_, dt) = timed { repeat(200) { w.feed(ShortArray(WakeWord.FRAME)) } }
        w.close()
        val en = group("wake_en"); val de = group("wake_de"); val neg = group("neg")
        fun j(l: List<Float>) = JSONArray(l.map { round3(it.toDouble()) })
        return JSONObject().put("msPerFrame", round3(dt / 200 * 1000)).put("cpuShareOneCore", round3(dt / 200 / 0.08))
            .put("hitEn", en.count { it > 0.5 }).put("ofEn", en.size).put("hitDe", de.count { it > 0.5 }).put("ofDe", de.size)
            .put("falseNeg", neg.count { it > 0.5 }).put("ofNeg", neg.size).put("scoresEn", j(en)).put("scoresDe", j(de)).put("scoresNeg", j(neg))
    }

    // ---- Alles gleichzeitig ----

    private fun memory(env: Env, stt: String): JSONObject {
        val before = pssMb()
        val t = supertonic(env, 4); val (rec, free) = recognizer(env, stt, 4); val ex = extractor(env, "campplus"); val w = WakeWord(env.models)
        val x = readWav(clips(env)[0].second)
        t.generateWithConfig("Hallo.", genCfg(0, 5)); rec(x); embed(ex, x); w.feed(ShortArray(WakeWord.FRAME))
        val r = JSONObject().put("pssMb", pssMb() - before).put("totalPssMb", pssMb())
        t.release(); free(); ex.release(); w.close()
        return r
    }

    private fun soak(env: Env, minutes: Int, stt: String): JSONObject {
        val t = supertonic(env, 4); val (rec, free) = recognizer(env, stt, 4)
        val x = readWav(clips(env)[0].second)
        val rows = JSONArray(); val end = SystemClock.elapsedRealtime() + minutes * 60_000L
        var next = 0L
        while (SystemClock.elapsedRealtime() < end) {
            val (a, dt) = timed { t.generateWithConfig(SENTENCES[0], genCfg(0, 5)) }
            val h = rec(x)
            if (SystemClock.elapsedRealtime() >= next) {
                rows.put(thermal(env.ctx).put("ttsRtf", round3(dt / (a.samples.size.toDouble() / a.sampleRate))).put("sttRtf", round3(h.compute / (x.size.toDouble() / RATE))))
                next = SystemClock.elapsedRealtime() + 30_000
            }
        }
        t.release(); free()
        return JSONObject().put("minutes", minutes).put("rows", rows)
    }

    class Missing(what: String) : Exception("fehlt: $what")
}
