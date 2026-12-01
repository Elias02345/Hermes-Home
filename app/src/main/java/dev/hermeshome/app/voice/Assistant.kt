package dev.hermeshome.app.voice

import android.content.Context
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Link
import dev.hermeshome.app.core.Phase
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Screen
import dev.hermeshome.app.core.Speaker
import dev.hermeshome.app.device.Actions
import dev.hermeshome.app.device.DisplayControl
import dev.hermeshome.app.device.Timers
import dev.hermeshome.app.net.HermesClient
import dev.hermeshome.app.net.HomeAssistant
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Conversation logic: local commands first, then Home Assistant, then Hermes. */
class Assistant(private val ctx: Context, private val engine: () -> VoiceEngine?, private val speech: Speech, private val actions: Actions, private val people: People) :
    VoiceEngine.Callback, HermesClient.Listener {

    @Volatile private var speaker = Speaker.GUEST
    @Volatile private var turnActive = false
    @Volatile private var muted = false // user said stop: ignore the rest of this turn
    @Volatile private var askedByVoice = false
    private var spokenTurn = ""
    private var spokenChars = 0
    private var fullTurns = HashMap<String, String>()
    private var turnText = StringBuilder()
    private var watchdog: Job? = null
    private val lock = Any()

    // ---- engine callbacks ----

    override fun onWake(how: String) {
        Hub.poke()
        actions.pauseAgent(true)
        speech.stop()
        engine()?.ownVoice = false
        speech.duck(true)
        if (how != "follow") speech.chime(660, 990)
        if (Timers.ringing.value != null) Timers.stopRinging()
    }

    override fun onPartial(text: String, speaker: Speaker?) {
        Hub.poke()
        Hub.voice { it.copy(heard = text, speaker = speaker?.takeIf { s -> s.level != "unknown" } ?: it.speaker) }
    }

    override fun onNothing(followUp: Boolean) {
        actions.pauseAgent(false)
        speech.duck(false)
        Hub.voice { it.copy(phase = if (turnActive && !muted) Phase.THINKING else Phase.IDLE, heard = if (followUp) it.heard else "") }
        if (!followUp) speech.chime(520, 390)
    }

    override fun onUtterance(text: String, speaker: Speaker, followUp: Boolean) {
        Hub.poke()
        // A short answer inside a running conversation cannot be recognized on its own.
        val sp = if (followUp && speaker.level == "unknown" && this.speaker.level == "sure" && text.length < 14) this.speaker else speaker
        Hub.voice { it.copy(phase = Phase.THINKING, heard = text, heardFinal = true, speaker = sp, reply = "", step = "") }
        handle(text, sp)
    }

    /** Talking over the answer works by text as well, unless the answer itself contains the wake word. */
    private fun guardOwnVoice(text: String) {
        if (text.contains(Prefs.wakePhrase.trim().substringAfterLast(' '), true)) engine()?.ownVoice = true
    }

    /** Entry point for voice and for typed text. */
    fun handle(text: String, sp: Speaker) {
        speaker = sp
        askedByVoice = true
        val it = Intent.parse(text)
        if (it == Intent.Stop) return stopAll()
        if (!Prefs.allowGuests && sp.level != "sure" && people.list.value.isNotEmpty()) return answer("Ich habe deine Stimme nicht erkannt.")
        if (it != null) { val a = local(it); if (a != null) { if (a.isNotEmpty()) answer(a) else done(); return } }
        Hub.scope.launch {
            if (Prefs.haLocalFirst && Hub.ha.value == Link.ONLINE && text.split(' ').size <= 12) {
                val r = HomeAssistant.converse(text)
                if (r != null) { answer(r); return@launch }
            }
            toHermes(text, sp)
        }
    }

    private fun toHermes(text: String, sp: Speaker) {
        synchronized(lock) {
            turnActive = true; muted = false
            spokenTurn = ""; spokenChars = 0; turnText = StringBuilder(); fullTurns.clear()
        }
        actions.begin()
        Hub.voice { it.copy(phase = Phase.THINKING, reply = "") }
        if (!HermesClient.utter(text, sp)) {
            turnActive = false
            answer(when (Hub.link.value) {
                Link.NONE -> "Ich bin noch nicht mit Hermes verbunden."
                Link.DENIED -> "Hermes hat dieses Gerät abgelehnt."
                else -> "Hermes ist gerade nicht erreichbar."
            })
            return
        }
        watchdog?.cancel()
        watchdog = Hub.scope.launch {
            delay(12_000)
            if (turnActive && !muted && Hub.voice.value.reply.isEmpty()) { Hub.poke(); speech.say("Einen Moment, ich bin noch dran.") }
            delay(170_000)
            if (turnActive && Hub.voice.value.phase == Phase.THINKING) { turnActive = false; done() }
        }
    }

    private fun stopAll() {
        speech.stop()
        engine()?.ownVoice = false
        val running = turnActive
        muted = true
        if (running) HermesClient.stop(speaker)
        turnActive = false
        actions.abortAgent()
        Timers.stopRinging()
        Hub.card.value = null
        done()
    }

    /** Stop button, media key, notification. */
    fun userStop() { engine()?.cancel(); stopAll() }

    fun userTap() {
        val p = Hub.voice.value.phase
        if (p == Phase.LISTENING) engine()?.cancel()
        else { speech.stop(); engine()?.tap() }
    }

    private fun answer(text: String) {
        Hub.poke()
        Hub.voice { it.copy(phase = Phase.SPEAKING, reply = text) }
        guardOwnVoice(text)
        speech.say(text)
        if (!speech.busy()) { engine()?.ownVoice = false; done() }
    }

    private fun done() {
        watchdog?.cancel()
        actions.pauseAgent(false)
        speech.duck(false)
        Hub.poke()
        Hub.voice { it.copy(phase = Phase.IDLE, step = "") }
        DisplayControl.conversationEnded()
    }

    /** Called by Speech when everything queued was spoken. */
    fun onSpeechIdle() {
        engine()?.ownVoice = false
        if (turnActive && !muted) { Hub.voice { it.copy(phase = Phase.THINKING) }; return }
        if (Hub.voice.value.phase == Phase.LISTENING) return
        val ask = askedByVoice
        askedByVoice = false
        done()
        if (ask && !muted && Prefs.followUpSec > 0 && Prefs.micEnabled) engine()?.followUp()
    }

    // ---- Hermes stream ----

    override fun onDelta(turn: String, text: String) {
        if (muted) return
        synchronized(lock) {
            fullTurns[turn] = text
            if (turn != spokenTurn) { flushTurn(); spokenTurn = turn; spokenChars = 0 }
            emit(text, false)
        }
        show(text)
    }

    override fun onFinal(text: String) {
        if (muted && !turnActive) return
        synchronized(lock) {
            val last = fullTurns[spokenTurn]
            if (last != null && spokenTurn.isNotEmpty() && text.startsWith(last.take(minOf(last.length, spokenChars)).trimEnd())) {
                emit(text, true)
            } else {
                flushTurn()
                spokenTurn = "final-${System.nanoTime()}"; spokenChars = 0
                fullTurns[spokenTurn] = text
                emit(text, true)
            }
            spokenTurn = ""; spokenChars = 0
        }
        if (!turnActive) {
            // Nobody asked: an announcement from Hermes (reminder, cron, event).
            Hub.poke(); askedByVoice = false
            speech.chime(784, 1047)
        }
        show(text)
    }

    private fun flushTurn() { fullTurns[spokenTurn]?.let { if (spokenTurn.isNotEmpty()) emit(it, true) } }

    private fun emit(text: String, final: Boolean) {
        if (spokenChars > text.length) return
        val (list, used) = TextTools.sentences(text, spokenChars, final, spokenChars == 0)
        spokenChars = used
        for (s in list) { guardOwnVoice(s); speech.say(s) }
    }

    private fun show(text: String) {
        Hub.poke()
        Hub.voice { it.copy(phase = if (it.phase == Phase.LISTENING) it.phase else Phase.SPEAKING, reply = text) }
    }

    override fun onState(state: String, outcome: String) {
        when (state) {
            "thinking" -> { turnActive = true; if (Hub.voice.value.phase == Phase.IDLE) Hub.voice { it.copy(phase = Phase.THINKING) } }
            "idle" -> {
                turnActive = false
                Hub.approval.value = null
                watchdog?.cancel()
                synchronized(lock) { flushTurn(); spokenTurn = "" }
                Hub.agentBusy.value = null
                if (!speech.busy() && Hub.voice.value.phase != Phase.LISTENING) onSpeechIdle()
                if (muted) muted = false
                actions.agentTurnEnded()
            }
        }
    }

    override fun onStep(text: String) { if (!muted) { Hub.poke(); Hub.voice { it.copy(step = text) } } }
    private val silent = setOf("screen_off", "status", "settings_get", "settings_set", "notifications_list", "apps_list", "bluetooth_list", "timer_list", "volume_set", "dnd_set")
    override suspend fun onCall(action: String, args: JSONObject): JSONObject { if (action !in silent) Hub.poke(); return actions.run(action, args, speaker) }
    override fun actions(): List<String> = actions.names()

    // ---- local commands; null = not handled, "" = handled silently ----

    private fun local(i: Intent): String? = when (i) {
        Intent.Stop -> null
        Intent.Time -> "Es ist " + LocalTime.now().let { if (it.minute == 0) "${it.hour} Uhr." else "${it.hour} Uhr ${it.minute}." }
        Intent.Date -> "Heute ist " + LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, 'der' d. MMMM", Locale.GERMAN)) + "."
        is Intent.Timer -> { Timers.add(i.seconds, i.label); (if (i.label.isEmpty()) "Timer" else "${i.label}-Timer") + " auf ${spoken(i.seconds)} gestellt." }
        is Intent.CancelTimer -> { val n = Timers.cancel(i.label); if (n == 0) "Es läuft kein Timer." else if (n == 1) "Timer gelöscht." else "$n Timer gelöscht." }
        Intent.TimerLeft -> Timers.list.value.filter { it.kind == "timer" }.let { l ->
            if (l.isEmpty()) "Es läuft kein Timer." else l.joinToString(" ") { t -> (if (t.label.isEmpty()) "Noch " else "${t.label}: noch ") + spoken(maxOf(1, (t.at - System.currentTimeMillis()) / 1000)) + "." }
        }
        is Intent.Alarm -> { val at = Timers.alarm(i.hour, i.minute, i.tomorrow); "Wecker auf " + (if (i.minute == 0) "${i.hour} Uhr" else "${i.hour} Uhr ${i.minute}") + (if (Timers.isTomorrow(at)) " morgen" else "") + " gestellt." }
        is Intent.Volume -> actions.volume(i.percent, i.delta).let { "" }
        is Intent.Brightness -> actions.brightness(i.percent, i.delta).let { "" }
        is Intent.Media -> if (actions.media(i.action)) "" else if (i.action == "pause") "" else null
        Intent.ScreenOff -> { DisplayControl.force(Screen.BLACK); "" }
        Intent.Dashboard -> { actions.goHome(); "" }
        Intent.WhoAmI -> when (speaker.level) { "sure" -> "Du bist ${speaker.name}."; "likely" -> "Ich glaube, du bist ${speaker.name}, aber ich bin mir nicht sicher."; else -> "Ich erkenne deine Stimme nicht." }
        Intent.MicOff -> { Prefs.micEnabled = false; engine()?.applyAudioSettings(); "Das Mikrofon ist jetzt aus. Tippe auf das Mikrofon, um es wieder einzuschalten." }
    }

    private fun spoken(sec: Long): String {
        val h = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { if (it == 1L) "eine Stunde" else "$it Stunden" },
            m.takeIf { it > 0 }?.let { if (it == 1L) "eine Minute" else "$it Minuten" },
            s.takeIf { it > 0 && h == 0L }?.let { if (it == 1L) "eine Sekunde" else "$it Sekunden" },
        ).joinToString(" und ")
    }
}
