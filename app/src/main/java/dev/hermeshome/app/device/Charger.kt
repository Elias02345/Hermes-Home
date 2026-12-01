package dev.hermeshome.app.device

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Keeps the battery between two levels while the device stays plugged in. Needs root. */
object Charger {
    data class Battery(val level: Int = -1, val temp: Float = 0f, val plugged: Boolean = false, val charging: Boolean = false, val millivolt: Int = 0)

    private class Switch(val node: String, val off: String, val on: String)

    private val switches = listOf(
        Switch("/sys/class/power_supply/battery/batt_slate_mode", "1", "0"),
        Switch("/sys/class/power_supply/battery/input_suspend", "1", "0"),
        Switch("/sys/class/power_supply/battery/charging_enabled", "0", "1"),
        Switch("/sys/class/power_supply/battery/charge_disable", "1", "0"),
    )

    @Volatile var state = Battery(); private set
    @Volatile var info = ""; private set
    private var job: Job? = null
    private var active: Switch? = null
    /** Null after a start: the switch may still be off from the last run. */
    private var stopped: Boolean? = null
    private var low = 0
    private var refill = false
    private var refillSince = 0L

    fun read(ctx: Context): Battery {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return state
        val status = b.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
        state = Battery(
            b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / maxOf(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)),
            b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f,
            b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0).let { if (it in 1..10) it * 1000 else it })
        return state
    }

    fun start(ctx: Context) {
        job?.cancel()
        job = Hub.scope.launch(Dispatchers.IO) {
            var warned = false
            while (isActive) {
                val b = read(ctx)
                if (Prefs.chargeLimit && Prefs.rootOk) regulate(b) else if (stopped == true) set(false)
                if (b.temp >= 45f && !warned) { warned = true; Hub.note("Akku heiß: ${b.temp} °C") }
                if (b.temp < 42f) warned = false
                delay(if (stopped == true) 10_000 else 30_000)
            }
        }
    }

    private fun regulate(b: Battery) {
        val max = Prefs.chargeMax.coerceIn(30, 90)
        val min = Prefs.chargeMin.coerceIn(20, max - 5)
        // Old batteries report "100 %" while they are nearly empty (measured on the S9+: 3.46 V), so the voltage has the last word.
        low = if (b.millivolt in 1..3750) low + 1 else 0
        if (b.millivolt in 1..3600 || low >= 2) {
            if (!refill && b.level > 40) Hub.note("Akkuanzeige unzuverlässig: ${b.level} % bei ${b.millivolt} mV. Ladelimit pausiert für mindestens eine Stunde.")
            refill = true; refillSince = System.currentTimeMillis()
        }
        // Right after plugging in the voltage jumps up; only an hour of real charging counts.
        if (refill && b.millivolt >= 4100 && System.currentTimeMillis() - refillSince > 3_600_000) refill = false
        when {
            b.temp >= 48f && b.millivolt > 3600 -> set(true)
            // Never hold charging back when the battery is nearly empty.
            refill || b.level <= 15 -> if (stopped != false) set(false)
            b.temp >= 45f || b.level >= max && b.millivolt >= 3900 -> if (stopped != true || b.charging && b.plugged) set(true)
            b.level <= min -> if (stopped != false) set(false)
        }
    }

    private fun set(stop: Boolean) {
        val s = active ?: switches.firstOrNull { Root.sh("[ -w ${it.node} ] && echo y") == "y" }.also { active = it }
        if (s == null) { info = "Kein Ladeschalter gefunden"; return }
        val ok = Root.sh("echo ${if (stop) s.off else s.on} > ${s.node}") != null
        if (ok && stop != (stopped == true)) Hub.note(if (stop) "Laden angehalten" else "Laden erlaubt")
        if (ok) stopped = stop
        info = s.node.substringAfterLast('/') + if (ok) "" else " (Fehler)"
    }

    /** Always hand charging back to the system. */
    fun stop() {
        job?.cancel()
        if (stopped != false) kotlin.concurrent.thread { set(false) }
    }
}
