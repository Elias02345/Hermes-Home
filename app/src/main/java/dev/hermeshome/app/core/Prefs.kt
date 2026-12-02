package dev.hermeshome.app.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** All settings. `version` changes with every write, so Compose can observe it. */
object Prefs {
    private lateinit var sp: SharedPreferences
    val version = MutableStateFlow(0)

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        sp.registerOnSharedPreferenceChangeListener(listener)
        if (wakePhrase != "hey hermes") {
            wakeWords = (wakeWords.split(',') + wakePhrase.lowercase().removePrefix("hey ")).map { it.trim() }.filter { it.length >= 3 }.distinct().joinToString(",")
            wakePhrase = "hey hermes"
        }
    }

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> version.value++ }

    private class P<T>(val get: (String) -> T, val put: SharedPreferences.Editor.(String, T) -> Unit) : ReadWriteProperty<Prefs, T> {
        override fun getValue(thisRef: Prefs, property: KProperty<*>) = get(property.name)
        override fun setValue(thisRef: Prefs, property: KProperty<*>, value: T) = sp.edit().apply { put(property.name, value) }.apply()
    }

    private fun s(d: String = "") = P({ sp.getString(it, d)!! }) { k, v -> putString(k, v) }
    private fun i(d: Int) = P({ sp.getInt(it, d) }) { k, v -> putInt(k, v) }
    private fun f(d: Float) = P({ sp.getFloat(it, d) }) { k, v -> putFloat(k, v) }
    private fun b(d: Boolean) = P({ sp.getBoolean(it, d) }) { k, v -> putBoolean(k, v) }
    /** Encrypted at rest with a key that never leaves the Android Keystore. */
    private fun secret() = P({ k -> sp.getString(k, "")!!.let { if (it.isEmpty()) "" else Vault.open(it) } }) { k, v -> putString(k, if (v.isEmpty()) "" else Vault.seal(v)) }

    /**
     * Guards native code that could kill the process: after two starts that never came back from [name],
     * it is skipped, so the device cannot get stuck in a crash loop.
     */
    fun guarded(name: String, block: () -> Unit): Boolean {
        val k = "guard_$name"
        val n = sp.getInt(k, 0)
        if (n >= 2) return false
        sp.edit().putInt(k, n + 1).commit()
        block()
        sp.edit().putInt(k, 0).commit()
        return true
    }
    fun blockedLoads() = listOf("stt", "big", "tts").filter { sp.getInt("guard_$it", 0) >= 2 }
    fun resetGuards() = sp.edit().apply { listOf("stt", "big", "tts").forEach { remove("guard_$it") } }.apply()

    var setupDone by b(false)
    var language by s() // empty: like the phone
    var modelsSeen by b(false)

    // Hermes
    var hermesUrl by s()
    var deviceId by s()
    var deviceName by s()
    var room by s()

    // Home Assistant
    var haUrl by s()
    var haToken by secret()
    var haLocalFirst by b(true)
    var haFavorites by s()
    var haWeather by s()
    var weatherPlace by s()

    // Voice
    var micEnabled by b(true)
    var wakeThreshold by f(0.5f)
    var textWake by b(true)
    private var wakePhrase by s("hey hermes") // before 0.4: one phrase
    var musicApp by s() // e.g. "amazon music"; empty = the agent decides
    var hints by b(true) // the agent may show hints and small pleasures by itself
    var wakeWords by s("hermes")
    var wakeBare by b(true) // the name alone is enough at the start of a sentence
    var wakeLearn by b(true) // learns from daily use
    var voiceLearn by b(true)
    var bigStt by b(true)
    var voiceServer by b(true)
    // Who does what: auto, device or server
    var placeStt by s("auto")
    var placeTts by s("auto")
    var placeSpeaker by s("auto")
    var voiceSeen by b(false) // the server answered before; do not load the big models here
    var followUpSec by i(8)
    var endSilenceMs by i(800)
    var chimes by b(true)
    var ttsVoice by i(1)
    var ttsSteps by i(0)
    var ttsSpeed by f(1.05f)
    var ttsVolume by i(70)
    var micSource by i(6) // MediaRecorder.AudioSource.VOICE_RECOGNITION
    var echoCancel by b(true)
    var allowGuests by b(true)
    var speakerStrict by f(0.55f)

    // Display
    var ambientAfterSec by i(60)
    var nightAfterSec by i(20)
    var blackAfterMin by i(30)
    var panelOffMin by i(120)
    var darkLux by f(4f)
    var nightClock by b(false)
    var glass by i(2) // 0 plain, 1 blur, 2 liquid
    var glassClear by f(0.45f)
    var brightness by f(-1f) // -1 = system/auto
    var landscapeLock by i(0) // 0 free, 1 portrait, 2 landscape

    // Device
    var chargeLimit by b(false)
    var chargeMin by i(45)
    var chargeMax by i(60)
    var agentControl by b(true)
    var panelOffByRoot by b(true)
    var rootOk by b(false)
    var controlWanted by b(false)
    var blockedApps by s("com.topjohnwu.magisk")
    var timersJson by s("[]")
}
