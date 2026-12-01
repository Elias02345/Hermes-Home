package dev.hermeshome.app.device

import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.net.VoiceServer
import dev.hermeshome.app.voice.VoiceService
import org.json.JSONObject

/** The settings the web UI may see and change. Nothing that weakens protection: no microphone on, no guests, no agent rights. */
object RemoteSettings {
    private class Item(val get: () -> Any, val set: (Any) -> Boolean)

    private fun num(v: Any, from: Double, to: Double) = (v as? Number)?.toDouble()?.takeIf { it in from..to }
    private fun int(from: Int, to: Int, get: () -> Int, set: (Int) -> Unit) = Item(get) { v -> num(v, from.toDouble(), to.toDouble())?.let { set(it.toInt()) } != null }
    private fun float(from: Double, to: Double, get: () -> Float, set: (Float) -> Unit) = Item({ Math.round(get() * 100) / 100.0 }) { v -> num(v, from, to)?.let { set(it.toFloat()) } != null }
    private fun bool(get: () -> Boolean, set: (Boolean) -> Unit) = Item(get) { v -> (v as? Boolean)?.let { set(it) } != null }

    private fun choice(options: Set<String>, get: () -> String, set: (String) -> Unit) = Item(get) { v -> (v as? String)?.takeIf { it in options }?.let { set(it) } != null }
    private val places = setOf("auto", "device", "server")

    private val items: Map<String, Item> = linkedMapOf(
        "language" to choice(dev.hermeshome.app.core.Lang.all.keys + "", { Prefs.language }) { Prefs.language = it; dev.hermeshome.app.core.Lang.load(Caps.app); VoiceService.instance?.modelsChanged() },
        "wakeWords" to Item({ Prefs.wakeWords }) { v -> (v as? String)?.takeIf { s -> s.length <= 120 && s.split(',').all { it.trim().length in 3..30 } }?.let { Prefs.wakeWords = it.lowercase() } != null },
        "wakeBare" to bool({ Prefs.wakeBare }) { Prefs.wakeBare = it },
        "placeStt" to choice(places, { Prefs.placeStt }) { Prefs.placeStt = it },
        "placeTts" to choice(places, { Prefs.placeTts }) { Prefs.placeTts = it },
        "placeSpeaker" to choice(places, { Prefs.placeSpeaker }) { Prefs.placeSpeaker = it },
        "ttsVoice" to int(0, 9, { Prefs.ttsVoice }) { Prefs.ttsVoice = it },
        "ttsSpeed" to float(0.8, 1.4, { Prefs.ttsSpeed }) { Prefs.ttsSpeed = it },
        "ttsVolume" to int(10, 100, { Prefs.ttsVolume }) { Prefs.ttsVolume = it },
        "musicApp" to Item({ Prefs.musicApp }) { v -> (v as? String)?.takeIf { it.length <= 60 }?.let { Prefs.musicApp = it.trim() } != null },
        "hints" to bool({ Prefs.hints }) { Prefs.hints = it; if (!it) dev.hermeshome.app.core.Hub.gentle = null },
        "chimes" to bool({ Prefs.chimes }) { Prefs.chimes = it },
        "wakeThreshold" to float(0.2, 0.9, { Prefs.wakeThreshold }) { Prefs.wakeThreshold = it },
        "textWake" to bool({ Prefs.textWake }) { Prefs.textWake = it },
        "followUpSec" to int(0, 15, { Prefs.followUpSec }) { Prefs.followUpSec = it },
        "endSilenceMs" to int(400, 1600, { Prefs.endSilenceMs }) { Prefs.endSilenceMs = it },
        "echoCancel" to bool({ Prefs.echoCancel }) { Prefs.echoCancel = it; VoiceService.instance?.engine?.applyAudioSettings() },
        "voiceServer" to bool({ Prefs.voiceServer }) { Prefs.voiceServer = it; VoiceServer.connect() },
        "ambientAfterSec" to int(15, 300, { Prefs.ambientAfterSec }) { Prefs.ambientAfterSec = it },
        "blackAfterMin" to int(1, 120, { Prefs.blackAfterMin }) { Prefs.blackAfterMin = it },
        "nightClock" to bool({ Prefs.nightClock }) { Prefs.nightClock = it },
        "glass" to int(0, 2, { Prefs.glass }) { Prefs.glass = it },
        "landscapeLock" to int(0, 2, { Prefs.landscapeLock }) { Prefs.landscapeLock = it },
        "chargeLimit" to bool({ Prefs.chargeLimit }) { Prefs.chargeLimit = it },
        "chargeMax" to int(40, 90, { Prefs.chargeMax }) { Prefs.chargeMax = it; Prefs.chargeMin = minOf(Prefs.chargeMin, it - 10) },
    )

    fun read() = JSONObject().apply { items.forEach { (k, v) -> put(k, v.get()) } }

    /** Returns an error or null. */
    fun write(a: JSONObject): String? {
        for (k in a.keys()) {
            val item = items[k] ?: return "Unbekannte Einstellung: $k"
            if (!item.set(a.get(k))) return "Ungültiger Wert für $k"
        }
        return null
    }
}
