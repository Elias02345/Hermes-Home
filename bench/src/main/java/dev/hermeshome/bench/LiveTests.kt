package dev.hermeshome.bench

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.AudioManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Microphone tests with real people in the real room. Every method blocks; call off the main thread. */
class LiveTests(private val env: Env, private val log: (String) -> Unit) {
    @Volatile private var running = true
    fun stop() { running = false }

    private fun beep() = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70).startTone(ToneGenerator.TONE_PROP_BEEP, 120) }

    @SuppressLint("MissingPermission")
    private fun mic(source: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION, frame: Int = WakeWord.FRAME, onFrame: (ShortArray) -> Boolean) {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE))
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "Mikrofon nicht verfügbar" }
        try {
            rec.startRecording()
            val buf = ShortArray(frame)
            while (running) {
                var n = 0
                while (n < frame && running) {
                    val r = rec.read(buf, n, frame - n)
                    check(r >= 0) { "Mikrofonfehler $r" }
                    n += r
                }
                if (n == frame && !onFrame(buf)) break
            }
        } finally { rec.stop(); rec.release() }
    }

    private fun record(seconds: Double): FloatArray {
        val out = FloatArray((seconds * RATE).toInt()); var p = 0
        mic(frame = 1600) { f -> for (s in f) if (p < out.size) out[p++] = s / 32768f; p < out.size }
        return out.copyOf(p)
    }

    /** 20 prompts per microphone source; run once quiet and once with music. */
    fun wakeTrials() {
        val sources = mapOf("VOICE_RECOGNITION" to MediaRecorder.AudioSource.VOICE_RECOGNITION, "VOICE_COMMUNICATION" to MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        val res = JSONObject()
        for ((name, src) in sources) {
            if (!running) break
            log("Quelle $name: 20-mal nach jedem Ton aus 3 m „Hey Hermes“ sagen.")
            var hits = 0; var n = 0; val scores = JSONArray()
            repeat(20) {
                if (!running) return@repeat
                Thread.sleep(800); beep(); Thread.sleep(250)
                val w = WakeWord(env.models); var best = 0f; var frames = 0
                mic(src) { f -> best = maxOf(best, w.feed(f)); ++frames < 50 }
                w.close(); n++
                if (best > 0.5f) hits++
                scores.put(round3(best.toDouble()))
                log("  $n: ${"%.2f".format(best)} ${if (best > 0.5f) "✓" else "✗"}")
            }
            res.put(name, JSONObject().put("hits", hits).put("of", n).put("scores", scores))
            log("$name: $hits von $n")
        }
        env.append("live/wake", "ok", res)
    }

    /** Leave it running with TV or conversation; every trigger is a false one. */
    fun wakeSoak() {
        log("Läuft bis „Stopp“. Nicht „Hey Hermes“ sagen.")
        val w = WakeWord(env.models); val start = SystemClock.elapsedRealtime(); var last = 0L; val hits = JSONArray()
        mic { f ->
            val s = w.feed(f); val now = SystemClock.elapsedRealtime()
            if (s > 0.5f && now - last > 2000) { last = now; hits.put(round3(s.toDouble())); log("Auslöser nach ${(now - start) / 60000} min: ${"%.2f".format(s)}") }
            true
        }
        w.close()
        val h = (SystemClock.elapsedRealtime() - start) / 3.6e6
        env.append("live/false", "ok", JSONObject().put("hours", round3(h)).put("triggers", hits.length()).put("scores", hits))
        log("${hits.length()} Auslöser in ${"%.2f".format(h)} h")
    }

    /** The user reads the sentences from 3 m; the same recordings are scored by every installed model. */
    fun readSentences() {
        val clips = ArrayList<Pair<String, FloatArray>>()
        for ((i, s) in SENTENCES.withIndex()) {
            if (!running) break
            log("\n${i + 1}/${SENTENCES.size} Nach dem Ton vorlesen:\n  $s")
            Thread.sleep(1500); beep(); Thread.sleep(200)
            val x = record(7.0); clips.add(s to x)
            writeWav(File(env.audio, "live_$i.wav"), x)
        }
        val res = JSONObject()
        for (m in listOf("kroko", "canary", "fastconf", "nemotron", "parakeet")) {
            if (!running) break
            val (rec, free) = try { Jobs.recognizer(env, m, 4) } catch (e: Jobs.Missing) { continue }
            var err = 0; var len = 0; var tail = 0.0
            for ((ref, x) in clips) { val h = rec(x); val (e, n) = wordErrors(ref, h.text); err += e; len += n; tail += h.tail }
            free()
            res.put(m, JSONObject().put("wer", round3(err.toDouble() / len)).put("tailS", round3(tail / clips.size)))
            log("$m: WER ${"%.1f".format(100.0 * err / len)} %")
        }
        env.append("live/stt", "ok", res)
    }

    private fun profileFile(model: String, name: String) =
        File(env.root, "voices/$model").apply { mkdirs() }.resolve(name.replace(Regex("[^\\p{L}\\p{N}]"), "_"))

    private val models get() = listOf("campplus", "eres2netv2", "resnet34")

    /** 45 s of free speech while walking around; stored as several 3 s embeddings per model. Audio is not kept. */
    fun enroll(name: String) {
        log("$name: 45 s frei sprechen und dabei durch den Raum gehen. Start nach dem Ton.")
        Thread.sleep(1500); beep(); Thread.sleep(200)
        val x = record(45.0)
        val parts = (0..x.size - RATE * 3 step RATE * 3).map { x.copyOfRange(it, it + RATE * 3) }.filter { voiced(it) }
        if (parts.size < 5) return log("Zu wenig Sprache erkannt (${parts.size} Abschnitte). Bitte wiederholen.")
        for (m in models) {
            val ex = try { Jobs.extractor(env, m) } catch (e: Jobs.Missing) { continue }
            profileFile(m, name).writeText(parts.joinToString("\n") { Jobs.embed(ex, it).joinToString(",") })
            ex.release()
        }
        log("$name eingelernt (${parts.size} Abschnitte).")
    }

    private fun voiced(x: FloatArray) = kotlin.math.sqrt(x.sumOf { (it * it).toDouble() } / x.size) > 0.004

    /** 10 short commands by a known person (or any other name for a guest); prints who each model hears. */
    fun identify(truth: String) {
        val exs = models.mapNotNull { m -> try { m to Jobs.extractor(env, m) } catch (e: Jobs.Missing) { null } }
        val stats = exs.associate { it.first to JSONArray() }
        repeat(10) { i ->
            if (!running) return@repeat
            log("${i + 1}/10 Nach dem Ton einen kurzen Befehl sagen (2–3 s).")
            Thread.sleep(900); beep(); Thread.sleep(200)
            val x = record(3.0)
            for ((m, ex) in exs) {
                val e = Jobs.embed(ex, x)
                val ranked = File(env.root, "voices/$m").listFiles().orEmpty().map { f ->
                    val sims = f.readLines().map { l -> Jobs.cosine(e, l.split(",").map { it.toFloat() }.toFloatArray()) }.sortedDescending()
                    f.name to sims.take(3).average()
                }.sortedByDescending { it.second }
                val best = ranked.firstOrNull() ?: ("–" to 0.0)
                stats.getValue(m).put(JSONObject().put("best", best.first).put("score", round3(best.second)).put("second", round3(ranked.getOrNull(1)?.second ?: 0.0)))
                log("  $m: ${best.first} ${"%.2f".format(best.second)}")
            }
        }
        exs.forEach { it.second.release() }
        env.append("live/speaker", "ok", JSONObject().put("truth", truth).put("models", JSONObject(stats as Map<*, *>)))
    }
}
