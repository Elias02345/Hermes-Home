package dev.hermeshome.app.device

import android.app.ActivityManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import dev.hermeshome.app.App
import dev.hermeshome.app.BuildConfig
import dev.hermeshome.app.core.Lang
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.net.VoiceServer
import dev.hermeshome.app.voice.VoiceService
import dev.hermeshome.app.voice.Wake
import org.json.JSONArray
import org.json.JSONObject

/** What this device is and can do; the server shows it and Hermes plans with it. */
object Caps {
    lateinit var app: App

    fun json(): JSONObject {
        val mem = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val sensors = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val s = VoiceService.instance
        val synth = s?.speech?.synth
        return JSONObject().put("ram", mem.totalMem / 1_000_000).put("cores", Runtime.getRuntime().availableProcessors()).put("soc", if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}").put("android", Build.VERSION.RELEASE).put("app", BuildConfig.VERSION_NAME)
            .put("screen", screen()).put("learned", learned())
            .put("root", Prefs.rootOk).put("control", ControlService.instance != null).put("light", sensors.getDefaultSensor(Sensor.TYPE_LIGHT) != null)
            .put("lang", Lang.code).put("wake", Wake.words().joinToString(",")).put("models", JSONArray(listOf(app.models.wake(), "supertonic", "speaker", "parakeet").filter { app.models.has(it) }))
            .put("tts", synth?.perSecond ?: JSONObject.NULL).put("stt", s?.engine?.bigTime?.takeIf { it > 0 } ?: JSONObject.NULL)
            .put("does", JSONObject().put("stt", if (VoiceServer.doesStt()) "server" else "device").put("tts", if (VoiceServer.doesTts(synth?.perSecond)) "server" else "device")
                .put("speaker", if (VoiceServer.doesSpeaker(app.models.has("speaker"))) "server" else "device"))
    }

    /** In CSS pixels, as a page drawn by the agent sees them; "draw" is the room for its content. */
    private fun screen(): JSONObject {
        val m = app.resources.displayMetrics
        val w = (m.widthPixels / m.density).toInt(); val h = (m.heightPixels / m.density).toInt()
        // Margins, title bar, grip and the bar at the bottom of the dashboard.
        return JSONObject().put("width", w).put("height", h).put("ratio", (m.density * 100).toInt() / 100.0).put("draw_width", w - 40).put("draw_height", h - 96 - 66 - 30)
    }

    /** How far each wake word has learned here: own recordings, daily use, share heard in the check. */
    private fun learned(): JSONObject {
        val t = VoiceService.instance?.engine?.trainer ?: return JSONObject()
        return JSONObject().apply { Wake.words().forEach { w -> val x = t.word(w); if (x.net != null) put(w, JSONObject().put("own", x.count('u') / 40).put("daily", x.count('a') / 3).put("heard", (x.recall * 100).toInt())) } }
    }

    fun people() = JSONArray(app.people.list.value.map { JSONObject().put("id", it.id).put("name", it.name) })
}
