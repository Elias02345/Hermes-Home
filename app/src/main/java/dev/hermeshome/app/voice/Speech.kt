package dev.hermeshome.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.net.VoiceServer
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Speaks queued sentences: one thread synthesizes ahead while another plays. */
class Speech(ctx: Context, private val onIdle: () -> Unit) {
    private class Piece(val gen: Int, val text: String)
    private class Sound(val gen: Int, val pcm: FloatArray, val rate: Int)

    private val am = ctx.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
    private val texts = LinkedBlockingDeque<Piece>()
    private val sounds = LinkedBlockingDeque<Sound>(3)
    private val pending = AtomicInteger(0)
    @Volatile private var generation = 0
    @Volatile var synth: Synth? = null
    @Volatile var speaking = false; private set
    @Volatile private var track: AudioTrack? = null
    @Volatile private var alive = true
    @Volatile private var ducked = false

    init {
        thread(name = "tts-synth") {
            while (alive) {
                val p = runCatching { texts.take() }.getOrNull() ?: continue
                val s = synth
                if (p.gen != generation) { finishOne(p.gen); continue }
                val t = System.nanoTime()
                val far = if (VoiceServer.doesTts(s?.perSecond)) VoiceServer.tts(p.text, Prefs.ttsVoice, Prefs.ttsSpeed, Prefs.ttsSteps) else null
                if (p.gen != generation) { finishOne(p.gen); continue }
                if (far != null) {
                    Hub.note("TTS Server ${"%.1f".format((System.nanoTime() - t) / 1e9)} s für ${"%.1f".format(far.first.size.toDouble() / far.second)} s Ton")
                    sounds.put(Sound(p.gen, far.first, far.second))
                    continue
                }
                if (s == null) { finishOne(p.gen); continue }
                val pcm = runCatching { s.run(p.text, Prefs.ttsVoice, Prefs.ttsSteps.takeIf { it > 0 }?.let { s.limit(it) } ?: s.autoSteps, Prefs.ttsSpeed) }
                    .onFailure { Hub.note("TTS-Fehler: $it") }.getOrNull()
                if (pcm == null || pcm.isEmpty()) { finishOne(p.gen); continue }
                val took = (System.nanoTime() - t) / 1e9; val dur = pcm.size.toDouble() / s.rate
                if (Prefs.ttsSteps == 0 && dur > 1.5) s.adapt(took / dur)
                Hub.note("TTS ${"%.1f".format(took)} s für ${"%.1f".format(dur)} s Ton")
                sounds.put(Sound(p.gen, pcm, s.rate))
            }
        }
        thread(name = "tts-play") {
            while (alive) {
                val x = runCatching { sounds.take() }.getOrNull() ?: continue
                if (x.gen == generation) runCatching { play(x) }.onFailure { Hub.note("Wiedergabe: $it") }
                finishOne(x.gen)
            }
        }
    }

    fun say(text: String) {
        val clean = TextTools.speakable(text)
        if (clean.none { it.isLetterOrDigit() }) return
        pending.incrementAndGet()
        speaking = true
        texts.put(Piece(generation, clean))
    }

    fun busy() = pending.get() > 0

    private fun finishOne(gen: Int) {
        if (gen != generation) return
        if (pending.decrementAndGet() <= 0) {
            pending.set(0); speaking = false; Hub.level.value = 0f
            onIdle()
        }
    }

    private fun play(x: Sound) {
        val rate = x.rate
        duck(true)
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder().setAudioAttributes(attrs)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, rate / 5 * 4)).setTransferMode(AudioTrack.MODE_STREAM).build()
        track = t
        t.setVolume(Prefs.ttsVolume / 100f)
        t.play()
        try {
            val step = rate / 20
            var p = 0
            while (p < x.pcm.size && x.gen == generation) {
                val n = minOf(step, x.pcm.size - p)
                var peak = 0f
                for (i in p until p + n) peak = maxOf(peak, abs(x.pcm[i]))
                Hub.level.value = peak
                val w = t.write(x.pcm, p, n, AudioTrack.WRITE_BLOCKING)
                if (w <= 0) break
                p += w
            }
            if (x.gen == generation) {
                t.stop()
                val end = System.currentTimeMillis() + 1500
                while (x.gen == generation && t.playbackHeadPosition < x.pcm.size - 64 && System.currentTimeMillis() < end) Thread.sleep(10)
            }
        } finally { track = null; runCatching { t.pause(); t.flush() }; t.release() }
    }

    fun stop() {
        generation++
        texts.clear(); sounds.clear(); pending.set(0); speaking = false
        runCatching { track?.pause(); track?.flush() }
        Hub.level.value = 0f
    }

    /** Lowers other audio while listening or speaking. */
    fun duck(on: Boolean) {
        if (on == ducked) return
        ducked = on
        if (on) am.requestAudioFocus(focus) else am.abandonAudioFocusRequest(focus)
    }

    /** Short sine chime; no sample files needed. */
    fun chime(vararg notes: Int) {
        if (!Prefs.chimes) return
        thread(name = "chime") {
            runCatching {
                val rate = 44100; val len = rate * 90 / 1000
                val pcm = FloatArray(len * notes.size + rate / 10)
                notes.forEachIndexed { k, hz ->
                    for (i in 0 until len * 2) {
                        val idx = k * len + i
                        if (idx >= pcm.size) break
                        val env = (1f - i.toFloat() / (len * 2)).let { it * it } * minOf(1f, i / 200f)
                        pcm[idx] += (sin(2 * PI * hz * i / rate) * 0.22 * env).toFloat()
                    }
                }
                val t = AudioTrack.Builder().setAudioAttributes(attrs)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(pcm.size * 4).setTransferMode(AudioTrack.MODE_STATIC).build()
                t.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                t.setVolume(Prefs.ttsVolume / 100f); t.play()
                Thread.sleep(pcm.size * 1000L / rate + 60); t.release()
            }
        }
    }

    fun release() { alive = false; stop(); duck(false); texts.put(Piece(-1, "")); sounds.offer(Sound(-1, FloatArray(0), 0)) }
}
