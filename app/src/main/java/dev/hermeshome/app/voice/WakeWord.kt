package dev.hermeshome.app.voice

import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streaming openWakeWord pipeline: PCM -> mel frames -> speech embeddings -> wake word score.
 * Feed 80 ms frames (1280 samples, raw 16-bit range). Not thread-safe.
 */
class WakeWord(models: File, word: String = "hey_hermes") {
    private val opts = Interpreter.Options().setNumThreads(1)
    private val mel = Interpreter(File(models, "melspectrogram.tflite"), opts)
    private val emb = Interpreter(File(models, "embedding_model.tflite"), opts)
    private val cls = Interpreter(File(models, "$word.tflite"), opts)

    private val window = cls.getInputTensor(0).shape()[1]
    private val melFrames = ArrayDeque<FloatArray>()
    private val embeddings = ArrayDeque<FloatArray>()
    private val tail = FloatArray(MEL_CONTEXT)
    private val history = ArrayDeque<FloatArray>()

    init {
        mel.resizeInput(0, intArrayOf(1, FRAME + MEL_CONTEXT))
        mel.allocateTensors()
        // openWakeWord starts from a buffer of ones, so the first scores are defined.
        repeat(MEL_WINDOW) { melFrames.add(FloatArray(MEL_BINS) { 1f }) }
    }

    /** Returns the score once enough context exists, else 0. */
    fun feed(frame: ShortArray): Float {
        require(frame.size == FRAME)
        val x = floats(FRAME + MEL_CONTEXT)
        tail.forEach { x.putFloat(it) }
        frame.forEach { x.putFloat(it.toFloat()) }
        for (i in tail.indices) tail[i] = frame[FRAME - MEL_CONTEXT + i].toFloat()

        val melOut = run(mel, x)
        for (f in 0 until melOut.size / MEL_BINS) {
            melFrames.addLast(FloatArray(MEL_BINS) { melOut[f * MEL_BINS + it] / 10f + 2f })
        }
        while (melFrames.size > MEL_WINDOW) melFrames.removeFirst()

        val e = floats(MEL_WINDOW * MEL_BINS)
        melFrames.forEach { row -> row.forEach { e.putFloat(it) } }
        embeddings.addLast(run(emb, e))
        history.addLast(embeddings.last()); while (history.size > 48) history.removeFirst() // 3.8 s
        while (embeddings.size > window) embeddings.removeFirst()
        if (embeddings.size < window) return 0f

        val c = floats(window * EMB)
        embeddings.forEach { row -> row.forEach { c.putFloat(it) } }
        return run(cls, c)[0]
    }

    /** Features of the newest 80 ms. */
    fun last(): FloatArray = embeddings.last()
    fun recent(): List<FloatArray> = history.toList()

    /** Forgets everything heard. */
    fun reset() {
        melFrames.clear(); repeat(MEL_WINDOW) { melFrames.add(FloatArray(MEL_BINS) { 1f }) }
        embeddings.clear(); history.clear(); tail.fill(0f)
    }

    fun close() { mel.close(); emb.close(); cls.close() }

    private fun floats(n: Int) = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())

    private fun run(i: Interpreter, input: ByteBuffer): FloatArray {
        input.rewind()
        val n = i.getOutputTensor(0).numElements()
        val out = floats(n)
        i.run(input, out)
        out.rewind()
        return FloatArray(n) { out.float }
    }

    companion object {
        const val FRAME = 1280
        private const val MEL_CONTEXT = 480
        private const val MEL_WINDOW = 76
        private const val MEL_BINS = 32
        private const val EMB = 96

    }
}
