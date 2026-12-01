package dev.hermeshome.app.voice

import com.k2fsa.sherpa.onnx.*
import dev.hermeshome.app.core.Hub
import java.io.File
import kotlin.math.sqrt

/** Thin wrappers around sherpa-onnx. Each instance is used by one thread at a time. */
class LiveStt(models: Models) {
    private val rec: OnlineRecognizer

    init {
        val d = models.folder(models.wake())
        fun f(n: String) = File(d, n).path
        rec = OnlineRecognizer(config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(RATE, 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(f("encoder.onnx"), f("decoder.onnx"), f("joiner.onnx")),
                tokens = f("tokens.txt"), numThreads = 2),
            enableEndpoint = false))
    }

    inner class Session {
        private val s = rec.createStream()
        fun feed(x: FloatArray): String {
            s.acceptWaveform(x, RATE)
            while (rec.isReady(s)) rec.decode(s)
            return rec.getResult(s).text.trim()
        }
        fun finish(): String {
            s.acceptWaveform(FloatArray(RATE * 6 / 10), RATE); s.inputFinished()
            while (rec.isReady(s)) rec.decode(s)
            return rec.getResult(s).text.trim()
        }
        fun release() = s.release()
    }

    fun session() = Session()
}

class BigStt(models: Models) {
    private val rec: OfflineRecognizer

    init {
        val d = models.folder("parakeet")
        fun f(n: String) = File(d, n).path
        rec = OfflineRecognizer(config = OfflineRecognizerConfig(featConfig = FeatureConfig(RATE, 80), modelConfig = OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(f("encoder.int8.onnx"), f("decoder.int8.onnx"), f("joiner.int8.onnx")),
            tokens = f("tokens.txt"), numThreads = 4, modelType = "nemo_transducer")))
    }

    fun transcribe(x: FloatArray): String {
        val s = rec.createStream()
        s.acceptWaveform(x, RATE); rec.decode(s)
        return rec.getResult(s).text.trim().also { s.release() }
    }

    fun release() = rec.release()
}

class Synth(models: Models) {
    private val tts: OfflineTts
    val rate: Int
    val voices: Int
    /** Measured once; fewer steps on slow devices so speech never stalls. */
    var autoSteps = 5; private set
    var rtf = 0.0; private set
    private var first = 0.0 // seconds per second of audio at 5 steps

    init {
        val d = models.folder("supertonic")
        fun f(n: String) = File(d, n).path
        tts = OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(
            supertonic = OfflineTtsSupertonicModelConfig(
                durationPredictor = f("duration_predictor.int8.onnx"), textEncoder = f("text_encoder.int8.onnx"),
                vectorEstimator = f("vector_estimator.int8.onnx"), vocoder = f("vocoder.int8.onnx"),
                ttsJson = f("tts.json"), unicodeIndexer = f("unicode_indexer.bin"), voiceStyle = f("voice.bin")),
            numThreads = 4)))
        rate = tts.sampleRate(); voices = tts.numSpeakers()
        run("Hallo.", 0, 2, 1f)
        val t = System.nanoTime()
        val a = run("Schön, dass du da bist. Ich bin gleich bereit.", 0, 5, 1f)
        rtf = (System.nanoTime() - t) / 1e9 / (a.size.toDouble() / rate)
        first = rtf
        autoSteps = when { rtf < 0.45 -> 5; rtf < 0.7 -> 3; else -> 2 }
        Hub.note("TTS: Tempo ${"%.2f".format(rtf)} bei 5 Schritten → $autoSteps Schritte")
    }

    /** Follows what the device really achieves while everything else runs. */
    fun adapt(measured: Double) {
        rtf = rtf * 0.6 + measured * 0.4
        autoSteps = when { rtf > 0.85 -> maxOf(2, autoSteps - 1); rtf < 0.4 -> minOf(6, autoSteps + 1); else -> autoSteps }
    }

    /** Seconds of work per second of audio at good quality. */
    val perSecond: Double get() = first

    /** More steps than this device can do in real time would make the voice stutter. */
    fun limit(steps: Int): Int = if (first <= 0) steps else steps.coerceAtMost(maxOf(2, (5 * 0.9 / first).toInt()))

    fun run(text: String, voice: Int, steps: Int, speed: Float, lang: String = dev.hermeshome.app.core.Lang.code): FloatArray =
        tts.generateWithConfig(text, GenerationConfig(sid = voice.coerceIn(0, maxOf(0, voices - 1)), numSteps = steps, speed = speed, extra = mapOf("lang" to lang))).samples
}

class SpeakerModel(models: Models) {
    private val ex = SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(models.folder("speaker").path, 2, false, "cpu"))

    @Synchronized fun embed(x: FloatArray): FloatArray {
        val s = ex.createStream(); s.acceptWaveform(x, RATE); s.inputFinished()
        val v = ex.compute(s); s.release()
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat().coerceAtLeast(1e-6f)
        return FloatArray(v.size) { v[it] / n }
    }
}

/** Speech probability per 80 ms frame. */
class SpeechGate(wakeDir: File) {
    private val vad = Vad(config = VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = File(wakeDir, "silero_vad.onnx").path), sampleRate = RATE, numThreads = 1))
    private var rest = FloatArray(0)

    fun feed(x: FloatArray): Float {
        val all = rest + x
        var p = 0; var best = 0f
        while (p + WINDOW <= all.size) { best = maxOf(best, vad.compute(all.copyOfRange(p, p + WINDOW))); p += WINDOW }
        rest = all.copyOfRange(p, all.size)
        return best
    }

    private companion object { const val WINDOW = 512 }
}

/** Lifts quiet voices from across the room to a level the models were made for. Fast down, slow up, and never a whole lot. */
class Gain(private val target: Float = 0.25f, private val most: Float = 12f) {
    private var peak = target
    private val factor get() = (target / maxOf(peak, 1e-4f)).coerceIn(1f, most)

    fun apply(x: FloatArray): FloatArray {
        var p = 0f
        for (v in x) p = maxOf(p, kotlin.math.abs(v))
        peak = maxOf(p, peak * 0.97f)
        return same(x)
    }

    /** With the present gain, for sound from just before. */
    fun same(x: FloatArray): FloatArray { val f = factor; return if (f <= 1f) x else FloatArray(x.size) { (x[it] * f).coerceIn(-1f, 1f) } }
}
