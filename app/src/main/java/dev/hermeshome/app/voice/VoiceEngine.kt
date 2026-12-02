package dev.hermeshome.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Phase
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Speaker
import dev.hermeshome.app.net.VoiceServer
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One audio thread: wake word -> capture with live transcript -> end of speech.
 * Heavier work (second pass, speaker) runs on a worker so the microphone never stalls.
 */
class VoiceEngine(private val ctx: Context, private val models: Models, private val people: People, private val cb: Callback) {
    interface Callback {
        /** The user started to talk to us; stop speaking and light up. */
        fun onWake(how: String)
        fun onPartial(text: String, speaker: Speaker?)
        fun onUtterance(text: String, speaker: Speaker, followUp: Boolean)
        /** Nothing usable was said. */
        fun onNothing(followUp: Boolean)
    }

    private enum class Mode { WAIT, CAPTURE, HOLD, RECORD }
    private enum class Kind { WAKE, TAP, FOLLOW }

    @Volatile private var alive = false
    @Volatile private var restartMic = false
    private var thread: Thread? = null
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "stt-worker") }

    val trainer = WakeTrainer(java.io.File(ctx.filesDir, "wake-train"), models)
    private var wake: WakeWord? = null
    private val speech = ArrayDeque<Float>() // voice activity of the last frames
    private var wokeBy = ""
    private var wokeWith: List<FloatArray> = emptyList()
    private var gate: SpeechGate? = null
    @Volatile private var live: LiveStt? = null
    private var liveLang = ""
    @Volatile private var big: BigStt? = null
    @Volatile private var speakerModel: SpeakerModel? = null
    @Volatile var ready = false; private set
    /** All loading and measuring is over. */
    @Volatile var settled = false; private set

    private val inject = LinkedBlockingQueue<FloatArray>()
    private val ring = ArrayDeque<FloatArray>()

    @Volatile private var request: Kind? = null
    @Volatile private var mode = Mode.WAIT
    /** Set while the assistant talks, so its own voice is not transcribed as a wake phrase. */
    /** The device says a wake word itself. The end of its own sentence must not count either. */
    @Volatile var ownVoice = false
        set(v) { if (field && !v) cooldown = maxOf(cooldown, 8); field = v }

    fun start() {
        if (alive) return
        alive = true
        thread(name = "voice-load") { load() }
        thread = thread(name = "voice-audio", priority = Thread.MAX_PRIORITY) { loop() }
    }

    fun stop() { alive = false; thread?.interrupt(); worker.shutdownNow() }

    private fun load() {
        settled = false
        try {
            // Normal priority on purpose: native worker threads inherit it and must not end up on the small cores.
            Thread.sleep(800) // let the first frame through
            models.unpackBundled()
            models.awaitStorage()
            val ok = Prefs.guarded("stt") {
                if (wake == null) wake = WakeWord(models.wakeDir)
                if (gate == null) gate = SpeechGate(models.wakeDir)
                if (models.has(models.wake()) && (live == null || liveLang != models.wake())) { live = LiveStt(models); liveLang = models.wake() }
                if (speakerModel == null && models.has("speaker")) speakerModel = SpeakerModel(models)
            }
            if (!ok) {
                Hub.note("Spracherkennung übersprungen: zweimal beim Laden abgestürzt")
                Hub.voice { it.copy(phase = Phase.OFF, info = "Spracherkennung nach Abstürzen ausgeschaltet. In den Einstellungen unter Modelle neu versuchen.") }
                return
            }
            ready = live != null
            teach()
            Hub.note(if (ready) "Spracherkennung geladen" else "Sprachmodelle fehlen noch")
            if (!Prefs.guarded("big") { loadBig() }) Hub.note("Zweiter Durchgang übersprungen (Absturz beim Laden)")
        } catch (e: Throwable) {
            Hub.note("Modelle laden: $e")
            Hub.voice { it.copy(info = "Sprachmodelle konnten nicht geladen werden: ${e.message}") }
        } finally { settled = true }
    }

    @Volatile private var alone = false

    /** The voice server stays away: from now on this device needs its own second pass. */
    fun serverGone() { if (!alone) { alone = true; thread(name = "voice-big") { runCatching { Prefs.guarded("big") { loadBig() } } } } }

    /** The second pass is only kept when the device is fast enough for it. */
    @Synchronized private fun loadBig() {
        if (!Prefs.bigStt || !models.has("parakeet") || big != null) return
        if (dev.hermeshome.app.core.Lang.smallFirst) return
        if (!alone && Prefs.voiceServer && Prefs.voiceSeen && Prefs.placeStt != "device") { Hub.note("Genauer zweiter Durchgang läuft auf dem Sprachserver"); return }
        val mi = android.app.ActivityManager.MemoryInfo().also { ctx.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }
        if (mi.totalMem < 5_000_000_000L) { Hub.note("Genauer zweiter Durchgang aus: zu wenig RAM"); return }
        val b = BigStt(models)
        b.transcribe(FloatArray(RATE))
        val t = System.nanoTime(); b.transcribe(FloatArray(RATE * 3) { (it % 160 - 80) / 8000f }); val s = (System.nanoTime() - t) / 1e9
        bigTime = s
        if (s < 1.4) { big = b; Hub.note("Zweiter Durchgang: ${"%.2f".format(s)} s für 3 s Sprache") }
        else { b.release(); Hub.note("Zweiter Durchgang aus: ${"%.1f".format(s)} s sind zu langsam") }
    }

    fun reload() { thread(name = "voice-load") { load() } }
    fun applyAudioSettings() { restartMic = true }

    fun tap() { request = Kind.TAP }
    fun followUp() { request = Kind.FOLLOW }
    fun cancel() { cancelled = true }
    @Volatile private var cancelled = false

    /** Debug builds and tests: feeds audio as if it came from the microphone. */
    fun inject(x: FloatArray) { var p = 0; while (p < x.size) { inject.put(FloatArray(WakeWord.FRAME) { i -> x.getOrElse(p + i) { 0f } }); p += WakeWord.FRAME } }

    // ---- microphone ----

    @SuppressLint("MissingPermission")
    private fun loop() {
        val pcm = ShortArray(WakeWord.FRAME)
        while (alive) {
            var rec: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                if (Prefs.micEnabled) {
                    val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    rec = AudioRecord(Prefs.micSource, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 2))
                    if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Mikrofon nicht verfügbar")
                    if (Prefs.echoCancel) {
                        if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                        if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                    }
                    rec.startRecording()
                }
                restartMic = false
                setIdle()
                while (alive && !restartMic) {
                    val injected = inject.poll()
                    if (injected != null) {
                        handle(injected)
                        if (rec != null) rec.read(pcm, 0, pcm.size, AudioRecord.READ_NON_BLOCKING)
                        Thread.sleep(8)
                        continue
                    }
                    if (rec == null) {
                        val f = inject.poll(400, TimeUnit.MILLISECONDS)
                        if (f != null) handle(f) else if (request != null) handle(FloatArray(WakeWord.FRAME))
                        continue
                    }
                    var n = 0
                    while (n < pcm.size && alive && !restartMic) {
                        val r = rec.read(pcm, n, pcm.size - n)
                        if (r < 0) throw IllegalStateException("Mikrofonfehler $r")
                        n += r
                    }
                    if (n == pcm.size) handle(FloatArray(n) { pcm[it] / 32768f })
                }
            } catch (e: InterruptedException) {
                // stop() was called
            } catch (e: Throwable) {
                Hub.note("Mikrofon: ${e.message}")
                Hub.voice { it.copy(phase = Phase.OFF, info = e.message ?: "Mikrofonfehler") }
                runCatching { Thread.sleep(3000) }
            } finally {
                aec?.release(); ns?.release()
                runCatching { rec?.stop() }; rec?.release()
            }
        }
    }

    private fun setIdle() {
        if (Hub.voice.value.phase.let { it == Phase.OFF || it == Phase.LOADING || it == Phase.IDLE })
            Hub.voice { it.copy(phase = if (!Prefs.micEnabled || "stt" in Prefs.blockedLoads()) Phase.OFF else if (ready) Phase.IDLE else Phase.LOADING, info = if ("stt" in Prefs.blockedLoads()) it.info else if (Prefs.micEnabled) "" else "Mikrofon aus") }
    }

    // ---- state machine, audio thread only ----

    private var session: LiveStt.Session? = null
    private var remote: VoiceServer.Stt? = null
    private var remoteShown = ""
    private var wakeSession: LiveStt.Session? = null
    private var wakeFresh = true
    private var wakeMid = false
    private val gain = Gain()
    private var wakeSilence = 0
    private val wakeClip = ArrayList<FloatArray>()
    private var fromText = false
    private var kind = Kind.WAKE
    private val clip = ArrayList<FloatArray>()
    private var preroll: FloatArray = FloatArray(0)
    private var spoke = false
    private var silence = 0f
    private var elapsed = 0f
    private var partial = ""
    @Volatile private var earlySpeaker: Speaker? = null
    private var earlyDone = false
    @Volatile private var cooldown = 0

    private fun handle(x: FloatArray) {
        if (wantRecord) {
            wantRecord = false
            if (mode == Mode.CAPTURE) { val f = kind == Kind.FOLLOW; end(); cb.onNothing(f) }
            wakeSession?.release(); wakeSession = null; maybe = null
            mode = Mode.RECORD
        }
        if (mode != Mode.RECORD) {
            ring.addLast(x); while (ring.size > 38) ring.removeFirst() // 3 s
        }
        when (mode) {
            Mode.WAIT, Mode.HOLD -> waiting(x)
            Mode.CAPTURE -> capturing(x)
            Mode.RECORD -> recorder?.invoke(x)
        }
    }

    private fun waiting(x: FloatArray) {
        if (Hub.voice.value.phase.let { it == Phase.LOADING || it == Phase.OFF } && ready) setIdle()
        cancelled = false
        request?.let { k ->
            request = null
            if (ready) { begin(k); return }
        }
        val y = gain.apply(x)
        // The sound models get the sound as it is: they learned all levels, and lifted noise fools the old one.
        if (cooldown > 0) { cooldown--; wake?.feed(short(x)); return }
        val w = wake ?: return
        val score = w.feed(short(x))
        if (score >= Prefs.wakeThreshold && ready && "hermes" in wakeNames()) {
            // Television and music fool the sound model now and then (seen on the S9+), so the words have the last say.
            if (score >= SURE || heardName()) { Hub.note("Wake-Word ${"%.2f".format(score)}"); begin(Kind.WAKE); return }
            Hub.note("Wake-Word ${"%.2f".format(score)} verworfen"); cooldown = 12
            return
        }

        val now = gate?.feed(y) ?: 0f
        speech.addLast(now); while (speech.size > 48) speech.removeFirst()

        // What this device learned about its wake words. The sound proposes, pause and text decide.
        if (ready && !ownVoice && personal(w)) return
        if (ownVoice) maybe = null

        // Second path: recognized text. Catches German pronunciation and custom phrases.
        val l = live
        if (ownVoice) { wakeSession?.release(); wakeSession = null }
        if (Prefs.textWake && !ownVoice && l != null) {
            val p = now
            if (p > 0.5f) wakeSilence = 0 else wakeSilence++
            if (p > 0.5f && wakeSession == null) {
                wakeSession = l.session()
                wakeClip.clear()
                ring.toList().takeLast(5).dropLast(1).forEach { wakeSession!!.feed(gain.same(it)); wakeClip.add(it) }
            }
            wakeSession?.let { s ->
                val text = s.feed(y)
                wakeClip.add(x)
                val rest = Wake.after(text, wakeFresh)
                if (rest != null) {
                    Hub.note("Wake-Word im Text: $text")
                    wokeBy = Wake.which(text)
                    // Keep this session: the command may already have started. What was said before it is not for us.
                    wakeMid = Wake.strip(text).length > rest.length
                    if (wakeMid) while (wakeClip.size > 32) wakeClip.removeAt(0)
                    wakeFresh = true
                    begin(Kind.WAKE, s)
                    spoke = rest.isNotEmpty()
                } else if (wakeSilence > 8 || text.length > 160) { wakeFresh = wakeSilence > 8; s.release(); wakeSession = null }
            }
        }
    }

    /** Spellings learned in training, for the text path. */
    fun teach() { Wake.learned = Wake.words().associate { n -> n.substringAfterLast(' ') to trainer.word(n).spellings.filter { it.value >= 2 }.keys.map { Wake.norm(it) }.toSet() } }

    /** What the small recognizer writes for a recording. */
    fun hear(sound: FloatArray): String {
        val s = live?.session() ?: return ""
        val g = Gain()
        return try { var p = 0; while (p < sound.size) { s.feed(g.apply(sound.copyOfRange(p, minOf(sound.size, p + WakeWord.FRAME)))); p += WakeWord.FRAME }; s.finish() } finally { s.release() }
    }

    /** A rejected call: whoever repeats it at once meant it; otherwise talk and television teach what is none. */
    private class Refused(val name: String, val e: List<FloatArray>, val at: Long, val clear: Boolean)
    private var refused: Refused? = null

    private fun settle(woke: String) {
        val r = refused ?: return
        val age = System.currentTimeMillis() - r.at
        if (woke == r.name && age < 8000) { refused = null; worker.execute { runCatching { trainer.confirmed(r.name, r.e) } } }
        else if (age > 10_000) { refused = null; if (r.clear) worker.execute { runCatching { trainer.wrong(r.name, r.e) } } }
    }

    private var loudest = 0f
    @Volatile private var captures = 0
    private var lastLoud = 0f
    private var above = ""
    private var aboveFrames = 0
    private var roomCount = 0

    /** A name that was probably heard; looked at a moment later, when the recognizer has the whole word. */
    private class Maybe(val name: String, val score: Float, val since: Int)
    private var maybe: Maybe? = null

    private fun personal(w: WakeWord): Boolean {
        val e = w.recent()
        if (e.size < WakeTrainer.FRAMES) return false
        settle("")
        if (++roomCount % 400 == 0) trainer.room(e) // every half minute
        var x: FloatArray? = null
        for (name in wakeNames()) {
            val t = trainer.net(name) ?: continue
            val v = x ?: FloatArray(WakeNet.SIZE).also { a -> for (f in 0 until WakeTrainer.FRAMES) System.arraycopy(e[e.size - WakeTrainer.FRAMES + f], 0, a, f * WakeTrainer.EMB, WakeTrainer.EMB) }.also { x = it }
            val s = t.net.score(v)
            if (s < t.threshold) { if (above == name) aboveFrames = 0; continue }
            if (above != name) { above = name; aboveFrames = 0 }
            aboveFrames++
            val m = maybe
            if (m == null && aboveFrames == 2) maybe = Maybe(name, s, 0)
            else if (m != null && m.name == name && s > m.score) maybe = Maybe(name, s, m.since)
        }
        val m = maybe ?: return false
        // The sound knows the word before it is over; the text needs its end.
        if (m.since < 8) { maybe = Maybe(m.name, m.score, m.since + 1); return false }
        maybe = null
        val own0 = trainer.net(m.name)?.own ?: 0
        val pause = calmBefore(m.since + 2)
        val text = secondLook()
        val said = text.split(' ').any { Wake.sounds(it, m.name.substringAfterLast(' ')) }
        // A name in the middle of a sentence is talked about, not called: before it there has to be a pause, a full stop or a greeting.
        val called = Wake.after(text, listOf(m.name), Prefs.wakeBare, pause) != null
        // The text does not know every way to say a word; then something similar, or silence of the recognizer, is enough for a sure sound.
        val own = pause && (m.score > 0.9f && Wake.resembles(text, m.name) || m.score > 0.97f && text.isBlank() && own0 >= 200)
        val ok = called || (Prefs.wakeBare || ' ' in m.name) && (said && pause || own)
        if (ok) {
            Hub.note("Wake-Word gelernt: ${m.name} ${"%.2f".format(m.score)}")
            wokeBy = m.name
            // The command may already have started: keep the word and all that came after it.
            val l = live ?: return false
            val run = l.session()
            wakeSession?.release(); wakeSession = null
            wakeClip.clear()
            ring.takeLast(m.since + 13).forEach { run.feed(gain.same(it)); wakeClip.add(it) }
            wakeMid = true; wakeFresh = true
            begin(Kind.WAKE, run)
            spoke = said && !Wake.behind(text).isNullOrEmpty()
            return true
        }
        Hub.note("Wake-Word ${m.name} ${"%.2f".format(m.score)} verworfen" + if (dev.hermeshome.app.BuildConfig.DEBUG) " (pause $pause, text: $text)" else "")
        refused = Refused(m.name, e, System.currentTimeMillis(), text.split(' ').size >= 3 && !said)
        // No pause for the text path: what follows may be the real call.
        return false
    }

    /** Was it quiet just before the word, or clearly quieter than the word itself (television further away)? */
    private fun calmBefore(since: Int): Boolean {
        val n = ring.size
        val level = FloatArray(n) { i -> var q = 0f; for (v in ring[i]) q += v * v; sqrt(q / WakeWord.FRAME) }
        val end = n - since
        if (end < 4) return true
        var word = 0f
        for (i in maxOf(0, end - 9) until end) word = maxOf(word, level[i])
        val from = maxOf(0, end - 17); val to = maxOf(0, end - 6)
        for (i in from..to - 3) if ((i until i + 3).all { level[it] < 0.3f * word }) return true
        val p = speech.toList().dropLast(since + 6).takeLast(10)
        return p.size < 3 || p.windowed(3).any { it.all { v -> v < 0.35f } }
    }

    private fun secondLook(): String {
        val s = live?.session() ?: return ""
        return try { ring.forEach { s.feed(gain.same(it)) }; s.finish() } finally { s.release() }
    }

    /** Reads the last three seconds again and looks for the name. */
    private fun heardName(): Boolean {
        val s = live?.session() ?: return true
        return try {
            ring.forEach { s.feed(gain.same(it)) }
            s.finish().split(' ').any { w -> Wake.sounds(w, "hermes") }
        } finally { s.release() }
    }

    private fun short(x: FloatArray) = ShortArray(x.size) { (x[it].coerceIn(-1f, 1f) * 32767).toInt().toShort() }

    private fun begin(k: Kind, running: LiveStt.Session? = null) {
        val l = live ?: return
        if (running == null) wakeSession?.release()
        wakeSession = null
        kind = k
        fromText = running != null
        if (!fromText) wakeMid = false
        session = running ?: l.session()
        remote?.cancel(); remote = VoiceServer.stt(); remoteShown = ""
        captures++
        loudest = 0f; clip.clear(); spoke = false; silence = 0f; elapsed = 0f; partial = ""; earlySpeaker = null; earlyDone = false; cancelled = false
        // The wake word itself helps to recognize the voice; the command may start right after it.
        preroll = if (k == Kind.WAKE && !fromText) ring.takeLast(16).flatMap { it.asIterable() }.toFloatArray() else FloatArray(0)
        if (fromText) clip.addAll(wakeClip)
        else ring.toList().takeLast(if (k == Kind.FOLLOW) 4 else 3).forEach { clip.add(it); session!!.feed(gain.same(it)) }
        remote?.let { r -> clip.forEach { r.feed(it) } }
        mode = Mode.CAPTURE
        maybe = null; above = ""; aboveFrames = 0
        if (k == Kind.WAKE) settle(wokeBy)
        wokeWith = if (k == Kind.WAKE) wake?.recent().orEmpty() else emptyList()
        if (k != Kind.WAKE) wokeBy = ""
        if (k != Kind.FOLLOW) cb.onWake(k.name.lowercase())
        Hub.voice { it.copy(phase = Phase.LISTENING, heard = "", heardFinal = false, reply = if (k == Kind.FOLLOW) it.reply else "", speaker = if (k == Kind.FOLLOW) it.speaker else null, step = "", info = "") }
    }

    private fun capturing(x: FloatArray) {
        val s = session ?: return
        val sec = x.size.toFloat() / RATE
        elapsed += sec
        clip.add(x)
        var peak = 0f; for (v in x) peak = maxOf(peak, abs(v))
        Hub.level.value = minOf(1f, peak * 2.5f)
        val y = gain.apply(x)
        var q = 0f; for (v in x) q += v * v
        val loud = sqrt(q / x.size)
        loudest = maxOf(loudest * 0.995f, loud)
        // Television and people further away are speech, too, but much quieter than whoever talks to us.
        val near = if (kind == Kind.FOLLOW && !spoke) loud > 0.3f * lastLoud else loud > 0.16f * loudest
        val p = (gate?.feed(y) ?: 0f).let { if (near) it else minOf(it, 0.3f) }
        val text = s.feed(y)
        val r = remote
        r?.feed(x)
        if (r != null && r.partial != remoteShown && spoke) {
            remoteShown = r.partial
            command(remoteShown).let { if (it.isNotEmpty()) cb.onPartial(it, earlySpeaker) }
        }
        if (text != partial) {
            partial = text
            val shown = command(text)
            if (shown.isNotEmpty() && kind == Kind.FOLLOW && !spoke) cb.onWake("follow")
            // The server hears better; once it has spoken up its text stays on screen.
            if (remoteShown.isEmpty()) cb.onPartial(shown, earlySpeaker)
        }
        // At the start the end of the wake word still counts as speech; require recognized words as well.
        if (p > 0.5f && (elapsed > 0.5f || kind != Kind.WAKE)) { silence = 0f; if (elapsed > 0.5f) spoke = spoke || p > 0.6f } else silence += sec
        if (spoke && !earlyDone && elapsed > 1.4f && canEmbed()) {
            earlyDone = true
            val a = preroll + clip.flatMap { it.asIterable() }.toFloatArray()
            val token = ++captures
            worker.execute { runCatching { val sp = identify(a); if (token == captures && mode == Mode.CAPTURE) { earlySpeaker = sp; cb.onPartial(command(remoteShown.ifEmpty { partial }), sp) } } }
        }
        val idleLimit = if (kind == Kind.FOLLOW) Prefs.followUpSec.toFloat() else 5f
        val endLimit = Prefs.endSilenceMs / 1000f
        when {
            cancelled -> { wokeWrong(); end(); cb.onNothing(true) }
            !spoke && kind != Kind.FOLLOW && silence > 1.6f && command(partial).length > 2 -> finish()
            !spoke && elapsed > idleLimit -> { wokeWrong(); val f = kind == Kind.FOLLOW; end(); cb.onNothing(f) }
            spoke && silence > endLimit -> finish()
            elapsed > 25f -> finish()
        }
    }

    /** Daily use teaches: a command after the word was a real call, silence or a tap on stop was not. */
    private fun wokeWrong() {
        val name = wokeBy; val e = wokeWith
        wokeBy = ""; wokeWith = emptyList()
        if (name.isEmpty() || e.isEmpty() || kind != Kind.WAKE) return
        worker.execute { runCatching { trainer.wrong(name, e) } }
    }

    private fun end() {
        session?.release(); session = null
        remote?.cancel(); remote = null
        mode = Mode.WAIT
        cooldown = 6
        Hub.level.value = 0f
    }

    private fun finish() {
        val s = session ?: return
        val liveText = s.finish()
        val audio = clip.flatMap { it.asIterable() }.toFloatArray()
        val voice = preroll + audio
        val follow = kind == Kind.FOLLOW
        lastLoud = if (follow) maxOf(lastLoud * 0.7f, minOf(loudest, lastLoud)) else loudest
        val server = remote; remote = null
        val called = wokeBy; val calledWith = if (kind == Kind.WAKE) wokeWith else emptyList()
        wokeBy = ""; wokeWith = emptyList()
        end()
        Hub.voice { it.copy(phase = Phase.THINKING) }
        worker.execute {
            val t = System.nanoTime()
            val heard = server?.finish(2500L + audio.size / 32)
            val first = liveText.takeIf { dev.hermeshome.app.core.Lang.smallFirst && it.any(Char::isLetterOrDigit) }
            val text = first ?: heard?.takeIf { it.isNotBlank() } ?: big?.let { b -> runCatching { b.transcribe(audio) }.getOrNull() }?.takeIf { it.isNotBlank() } ?: liveText
            val sp = runCatching { identify(voice) }.getOrDefault(Speaker.GUEST)
            val clean = command(if (first != null) first else pick(text, liveText))
            Hub.note("Verstanden (${if (heard.isNullOrBlank()) "Gerät" else "Server"}, ${"%.2f".format((System.nanoTime() - t) / 1e9)} s, ${sp.name} ${"%.2f".format(sp.score)}): $clean")
            if (clean.none { it.isLetterOrDigit() }) cb.onNothing(follow) else { if (real(clean) && called.isNotEmpty() && calledWith.isNotEmpty()) runCatching { trainer.confirmed(called, calledWith) }; cb.onUtterance(clean, sp, follow) }
            if (sp.level == "sure" && !follow) runCatching { adaptVoice(sp, voice) }
        }
    }

    /** Two words and more are a command; "stop" alone may mean that nobody called. */
    private fun real(text: String) = text.trim().split(' ').size >= 2

    private fun adaptVoice(sp: Speaker, a: FloatArray) {
        if (!Prefs.voiceLearn) return
        val v = voicedOnly(a)
        if (v.size >= RATE * 3 / 2) embed(v)?.let { people.adapt(sp.id ?: return, it, sp.score) }
    }

    /** The big model guesses the language; on one or two words it likes to hear English ("Hallo" became "Hello"). */
    private fun pick(best: String, german: String) = TextTools.pick(best, german)

    private fun command(text: String) = (if (fromText) Wake.after(text) ?: (if (wakeMid) Wake.behind(text) else null) else null) ?: Wake.strip(text)

    private var namesAt = 0L; private var names = emptyList<String>()
    private fun wakeNames(): List<String> { val now = System.nanoTime(); if (now - namesAt > 2_000_000_000L) { namesAt = now; names = Wake.words() }; return names }

    fun identify(a: FloatArray): Speaker {
        if (people.list.value.isEmpty()) return Speaker.GUEST
        val voiced = voicedOnly(a)
        if (voiced.size < RATE / 2) return Speaker.GUEST
        return people.identify(embed(voiced) ?: return Speaker.GUEST, voiced.size.toFloat() / RATE)
    }

    fun canEmbed() = speakerModel != null || VoiceServer.online()

    /** Same model on both sides, so fingerprints match. They are compared and stored on this device only. */
    fun embed(x: FloatArray): FloatArray? = if (VoiceServer.doesSpeaker(speakerModel != null)) VoiceServer.embed(x) ?: speakerModel?.embed(x) else speakerModel?.embed(x) ?: VoiceServer.embed(x)

    /** Seconds for three seconds of speech on this device; 0 = not measured. */
    @Volatile var bigTime = 0.0; private set

    // ---- recording for enrollment ----

    @Volatile private var recorder: ((FloatArray) -> Unit)? = null

    @Volatile private var wantRecord = false
    fun record(onFrame: (FloatArray) -> Unit) { recorder = onFrame; wantRecord = true; request = null }
    fun stopRecord() { wantRecord = false; recorder = null; mode = Mode.WAIT; cooldown = 12 }

    companion object {
        /** Above this the sound model alone is trusted. */
        const val SURE = 0.93f

        /** Drops pauses by energy; good enough for embeddings. */
        fun voicedOnly(a: FloatArray): FloatArray {
            val win = RATE / 50
            val rms = (0 until a.size / win).map { w -> var s = 0.0; for (i in w * win until (w + 1) * win) s += a[i] * a[i]; sqrt(s / win).toFloat() }
            if (rms.isEmpty()) return a
            val floor = rms.sorted()[rms.size / 10]
            val loud = rms.sorted()[rms.size * 9 / 10]
            val th = maxOf(0.0015f, floor + (loud - floor) * 0.12f)
            val out = FloatArray(a.size); var n = 0
            for (w in rms.indices) {
                val keep = rms[w] > th || rms.getOrElse(w - 1) { 0f } > th || rms.getOrElse(w + 1) { 0f } > th
                if (keep) { System.arraycopy(a, w * win, out, n, win); n += win }
            }
            return out.copyOf(n)
        }
    }
}
