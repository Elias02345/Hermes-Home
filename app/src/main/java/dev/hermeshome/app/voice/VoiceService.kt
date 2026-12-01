package dev.hermeshome.app.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent as AIntent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import dev.hermeshome.app.App
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Phase
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.device.Actions
import dev.hermeshome.app.device.Charger
import dev.hermeshome.app.device.DisplayControl
import dev.hermeshome.app.device.Timers
import dev.hermeshome.app.net.HermesClient
import dev.hermeshome.app.net.HomeAssistant
import dev.hermeshome.app.net.VoiceServer
import dev.hermeshome.app.ui.MainActivity
import dev.hermeshome.app.ui.OverlayWindow
import dev.hermeshome.app.core.Link
import dev.hermeshome.app.device.Root
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

/** Always on: microphone, conversation, connections. Survives the UI. */
class VoiceService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var overlay: OverlayWindow
    lateinit var speech: Speech; private set
    lateinit var assistant: Assistant; private set
    lateinit var actions: Actions; private set
    var engine: VoiceEngine? = null; private set
    private var watch: Job? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        startInForeground()
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hermeshome:voice").apply { acquire() }
        val app = application as App
        Hub.voice { it.copy(phase = Phase.LOADING, info = "") }
        speech = Speech(this) { assistant.onSpeechIdle() }
        actions = Actions(this)
        assistant = Assistant(this, { engine }, speech, actions, app.people)
        HermesClient.listener = assistant
        overlay = OverlayWindow(this)
        engine = VoiceEngine(this, app.models, app.people, assistant).also { it.start() }
        if (!(Prefs.voiceServer && Prefs.voiceSeen)) loadTts()
        // Without the server the voice on this device takes over; loaded only when needed.
        watch = Hub.scope.launch { VoiceServer.state.map { it == Link.ONLINE }.distinctUntilChanged().collectLatest { up -> if (!up) { delay(20_000); if (speech.synth == null) loadTts(); delay(40_000); if (Prefs.voiceSeen) engine?.serverGone() } } }
        // Tell Hermes again once it is known who does what.
        Hub.scope.launch { VoiceServer.state.collectLatest { delay(3000); HermesClient.hello() } }
        Hub.scope.launch { app.people.list.collectLatest { delay(2000); HermesClient.hello() } }
        Root.keepControl(this)
        Timers.start(this)
        DisplayControl.start(this)
        Charger.start(this)
        HermesClient.connect()
        HomeAssistant.connect()
    }

    fun loadTts() = thread(name = "tts-load") {
        val m = (application as App).models
        m.awaitStorage()
        // One after the other, so the speed measurement is not distorted.
        for (i in 0 until 90) { if (engine?.settled != false) break; Thread.sleep(500) }
        if (speech.synth == null && m.has("supertonic")) runCatching { if (Prefs.guarded("tts") { speech.synth = Synth(m) }) { Hub.note("Stimme geladen"); HermesClient.hello() } else Hub.note("Stimme übersprungen (Absturz beim Laden)") }.onFailure { Hub.note("TTS: $it") }
    }

    /** After a model download. */
    fun modelsChanged() { engine?.reload(); loadTts() }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("voice", "Sprachassistent", NotificationManager.IMPORTANCE_MIN))
        val pi = PendingIntent.getActivity(this, 0, AIntent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "voice").setSmallIcon(dev.hermeshome.app.R.drawable.ic_launcher)
            .setContentTitle("Hermes Home hört zu").setContentText("Wake-Word läuft auf diesem Gerät").setContentIntent(pi).setOngoing(true).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    override fun onStartCommand(intent: AIntent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: AIntent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        watch?.cancel()
        engine?.stop(); speech.release(); overlay.remove()
        HermesClient.close()
        Charger.stop()
        wakeLock?.release()
        Hub.voice { it.copy(phase = Phase.OFF) }
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: VoiceService? = null; private set

        /** Must run while an activity is visible: Android forbids starting a microphone service in the background. */
        fun start(ctx: Context) {
            if (instance != null) return
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            runCatching { ctx.startForegroundService(AIntent(ctx, VoiceService::class.java)) }.onFailure { Hub.note("Dienststart: $it") }
        }
    }
}
