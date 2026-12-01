package dev.hermeshome.app.device

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Phase
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Screen
import dev.hermeshome.app.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.ln

/** Decides between active, ambient, night and black, and brings the dashboard back. */
object DisplayControl : SensorEventListener {
    private var ctx: Context? = null
    private var job: Job? = null
    private var smooth = -1f
    private var dark = false
    @Volatile private var forced: Screen? = null
    @Volatile private var forcedAt = 0L
    private var blackSince = 0L
    private var homeAt = 0L
    private var panelOff = false

    fun start(c: Context) {
        ctx = c.applicationContext
        val sm = c.getSystemService(SensorManager::class.java)
        sm.unregisterListener(this)
        sm.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        job?.cancel()
        job = Hub.scope.launch {
            launch { Hub.pokes.collectLatest { if (System.currentTimeMillis() - forcedAt < 2500) return@collectLatest; forced = null; evaluate(); if (panelOff || !interactive()) wakePanel() } }
            while (isActive) { evaluate(); delay(1000) }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values[0]
        Hub.lux.value = v
        // Roughly ten seconds of smoothing in log space, plus hysteresis: no flicker, and our own light does not count.
        smooth = if (smooth < 0) v else Math.exp(ln(smooth + 1.0) * 0.96 + ln(v + 1.0) * 0.04).toFloat() - 1f
        dark = if (dark) smooth < Prefs.darkLux * 2f else smooth < Prefs.darkLux
    }

    private fun interactive() = ctx?.getSystemService(PowerManager::class.java)?.isInteractive ?: true

    fun decide(now: Long, last: Long, isDark: Boolean, busy: Boolean): Screen {
        val idle = (now - last) / 1000
        return when {
            busy -> Screen.ACTIVE
            isDark && idle >= Prefs.nightAfterSec -> Screen.NIGHT
            idle >= Prefs.blackAfterMin * 60L -> Screen.BLACK
            idle >= Prefs.ambientAfterSec -> Screen.AMBIENT
            else -> Screen.ACTIVE
        }
    }

    private fun evaluate() {
        val now = System.currentTimeMillis()
        val phase = Hub.voice.value.phase
        val busy = phase == Phase.LISTENING || phase == Phase.THINKING || phase == Phase.SPEAKING || Timers.ringing.value != null || Hub.agentBusy.value != null || Hub.card.value != null || Hub.drawing.value != null || Hub.approval.value != null
        val s = forced?.takeUnless { phase == Phase.LISTENING } ?: decide(now, Hub.lastActivity, dark, busy)
        if (Hub.screen.value != s) Hub.screen.value = s
        Hub.gentle?.let { (d, until) ->
            if (now > until) Hub.gentle = null
            // Somebody is here and nothing else is going on.
            else if (s == Screen.ACTIVE && !busy && Hub.appInFront.value && now - Hub.lastActivity in 1200..20_000) { Hub.gentle = null; Hub.drawing.value = d }
        }

        // Another app is in front: come back once nobody uses it.
        if (!Hub.appInFront.value && !busy) {
            val due = homeAt in 1..now || now - Hub.lastActivity > maxOf(Prefs.ambientAfterSec, 30) * 1000L
            if (due && !watchingMedia()) { homeAt = 0; home() }
        } else if (Hub.appInFront.value) homeAt = 0

        val isBlack = s == Screen.BLACK || s == Screen.NIGHT && !Prefs.nightClock
        if (!isBlack) blackSince = 0L else if (blackSince == 0L) blackSince = now
        if (isBlack && Prefs.panelOffByRoot && Prefs.rootOk && Prefs.panelOffMin > 0 && !panelOff && now - blackSince > Prefs.panelOffMin * 60_000L) {
            panelOff = true
            Hub.scope.launch(Dispatchers.IO) { Root.sh("input keyevent 223") }
        }
    }

    private fun watchingMedia(): Boolean {
        val np = Hub.nowPlaying.value ?: return false
        return np.playing && np.app == ControlService.instance?.frontPackage
    }

    /** The voice turn is over; leave other apps after a short look at the result. */
    fun conversationEnded() { if (!Hub.appInFront.value) homeAt = System.currentTimeMillis() + 8000 }
    fun stayInApp() { homeAt = 0 }

    /** "Bildschirm aus": stays until somebody speaks, touches or the agent shows something. */
    fun force(s: Screen) { forcedAt = System.currentTimeMillis(); forced = s; evaluate() }

    @Suppress("DEPRECATION")
    fun wakePanel() {
        val c = ctx ?: return
        panelOff = false
        val pm = c.getSystemService(PowerManager::class.java)
        if (pm.isInteractive) return
        runCatching { pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "hermeshome:screen").acquire(5000) }
        Hub.scope.launch(Dispatchers.IO) { delay(250); if (!pm.isInteractive && Prefs.rootOk) Root.sh("input keyevent 224") }
    }

    fun home() {
        val c = ctx ?: return
        runCatching { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
    }
}
