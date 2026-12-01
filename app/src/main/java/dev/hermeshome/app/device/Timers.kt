package dev.hermeshome.app.device

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.ui.MainActivity
import dev.hermeshome.app.voice.VoiceService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** Timers and alarms run on the device, without network and without Hermes. */
object Timers {
    data class Item(val id: String, val kind: String, val label: String, val at: Long, val total: Long)

    val list = MutableStateFlow<List<Item>>(emptyList())
    val ringing = MutableStateFlow<Item?>(null)
    private lateinit var ctx: Context
    private var player: MediaPlayer? = null
    private var ringJob: Job? = null

    fun start(c: Context) {
        ctx = c.applicationContext
        val a = runCatching { JSONArray(Prefs.timersJson) }.getOrDefault(JSONArray())
        list.value = (0 until a.length()).map { a.getJSONObject(it) }
            .map { Item(it.getString("id"), it.getString("kind"), it.getString("label"), it.getLong("at"), it.getLong("total")) }
            .filter { it.at > System.currentTimeMillis() - 600_000 }
        list.value.forEach { schedule(it) }
    }

    private fun save() {
        Prefs.timersJson = JSONArray(list.value.map { JSONObject().put("id", it.id).put("kind", it.kind).put("label", it.label).put("at", it.at).put("total", it.total) }).toString()
    }

    private fun pending(i: Item) = PendingIntent.getBroadcast(ctx, i.id.hashCode(), Intent(ctx, AlarmReceiver::class.java).putExtra("id", i.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun schedule(i: Item) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching { am.setAlarmClock(AlarmManager.AlarmClockInfo(i.at, show), pending(i)) }
            .onFailure { am.set(AlarmManager.RTC_WAKEUP, i.at, pending(i)) }
    }

    @Synchronized private fun put(i: Item): Item {
        list.value = (list.value + i).sortedBy { it.at }
        save(); schedule(i); Hub.poke()
        return i
    }

    fun add(seconds: Long, label: String) = put(Item(UUID.randomUUID().toString().take(8), "timer", label.trim(), System.currentTimeMillis() + seconds * 1000, seconds))

    fun alarm(hour: Int, minute: Int, tomorrow: Boolean, label: String = ""): Long {
        var t = LocalDateTime.now().withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (tomorrow || !t.isAfter(LocalDateTime.now())) t = t.plusDays(1)
        val at = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        put(Item(UUID.randomUUID().toString().take(8), "alarm", label, at, 0))
        return at
    }

    fun isTomorrow(at: Long) = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), ZoneId.systemDefault()).toLocalDate() != java.time.LocalDate.now()

    @Synchronized fun cancel(label: String): Int {
        val hit = list.value.filter { it.kind == "timer" && (label.isEmpty() || it.label.contains(label, true)) }
        hit.forEach { remove(it.id) }
        return hit.size
    }

    @Synchronized fun remove(id: String) {
        val i = list.value.firstOrNull { it.id == id } ?: return
        ctx.getSystemService(AlarmManager::class.java).cancel(pending(i))
        list.value = list.value - i
        save()
    }

    fun fire(id: String) {
        val i = list.value.firstOrNull { it.id == id } ?: return
        remove(id)
        ringing.value = i
        Hub.poke()
        DisplayControl.wakePanel()
        ringJob?.cancel()
        player?.release()
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                isLooping = true; setVolume(0.6f, 0.6f); prepare(); start()
            }
        }.onFailure { Hub.note("Klingelton: $it") }.getOrNull()
        ringJob = Hub.scope.launch {
            val end = System.currentTimeMillis() + 5 * 60_000
            while (ringing.value?.id == id && System.currentTimeMillis() < end) {
                Hub.poke()
                // "Stopp" works without the wake word while it rings.
                VoiceService.instance?.engine?.followUp()
                delay(9_000)
            }
            if (ringing.value?.id == id) stopRinging()
        }
    }

    fun stopRinging() {
        ringing.value = null
        ringJob?.cancel(); ringJob = null
        runCatching { player?.stop() }; player?.release(); player = null
    }

    fun snooze(minutes: Int = 9) {
        val i = ringing.value ?: return
        stopRinging()
        put(Item(UUID.randomUUID().toString().take(8), i.kind, i.label, System.currentTimeMillis() + minutes * 60_000L, minutes * 60L))
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (VoiceService.instance == null) Timers.start(c)
        Timers.fire(i.getStringExtra("id") ?: return)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // A new version deserves a fresh try at loading the models.
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) Prefs.resetGuards()
        if (Prefs.setupDone) runCatching { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
