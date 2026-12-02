package dev.hermeshome.app.core

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

enum class Phase { OFF, LOADING, IDLE, LISTENING, THINKING, SPEAKING }

/** Who is talking. Only `sure` voices get a personal identity on the Hermes side. */
data class Speaker(val id: String?, val name: String, val level: String, val score: Float = 0f, val color: Long = 0xFF8E8E93) {
    fun json(): JSONObject = JSONObject().put("level", level).put("score", Math.round(score * 100) / 100.0).apply { if (id != null) put("id", id).put("name", name) }

    companion object { val GUEST = Speaker(null, "Gast", "unknown") }
}

data class Voice(
    val phase: Phase = Phase.OFF,
    val heard: String = "",
    val heardFinal: Boolean = false,
    val reply: String = "",
    val step: String = "",
    val speaker: Speaker? = null,
    val info: String = "",
)

/** Something the agent wants to show. `kind`: text, list, image, web. */
data class Card(val kind: String, val title: String, val body: String = "", val items: List<String> = emptyList(), val url: String = "", val until: Long = 0)

/** Drawn by the agent. Sizes up to 100 are percent of the drawing area, above that pixels (dp). [placed] keeps box and place across redraws. */
class Drawing(val title: String, val html: String, val width: Int, val height: Int, val seconds: Int, val placed: Any, val interactive: Boolean = false)

data class Notice(val key: String, val app: String, val title: String, val text: String, val time: Long)
data class NowPlaying(val app: String, val title: String, val artist: String, val playing: Boolean, val art: android.graphics.Bitmap?)
data class Entity(val id: String, val name: String, val state: String, val domain: String, val attrs: JSONObject)

/** Hermes asks before a risky step; only a touch on this device can answer. */
data class Approval(val text: String, val command: String)

enum class Link { NONE, CONNECTING, ONLINE, DENIED, OFFLINE }
enum class Screen { ACTIVE, AMBIENT, NIGHT, BLACK }

/** Shared state between services and UI. */
object Hub {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val voice = MutableStateFlow(Voice())
    val level = MutableStateFlow(0f)
    val link = MutableStateFlow(Link.NONE)
    val linkInfo = MutableStateFlow("")
    val ha = MutableStateFlow(Link.NONE)
    val entities = MutableStateFlow<Map<String, Entity>>(emptyMap())
    val approval = MutableStateFlow<Approval?>(null)
    val card = MutableStateFlow<Card?>(null)
    val drawing = MutableStateFlow<Drawing?>(null)
    /** Something nice that waits until somebody looks. */
    @Volatile var gentle: Pair<Drawing, Long>? = null
    val notices = MutableStateFlow<List<Notice>>(emptyList())
    val nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val screen = MutableStateFlow(Screen.ACTIVE)
    val lux = MutableStateFlow(-1f)
    val appInFront = MutableStateFlow(true)
    val agentBusy = MutableStateFlow<String?>(null)
    val log = MutableStateFlow<List<String>>(emptyList())

    /** Any reason to light up the screen; DisplayController reads it. */
    @Volatile var lastActivity = System.currentTimeMillis()
    val pokes = MutableStateFlow(0L)

    fun poke() {
        lastActivity = System.currentTimeMillis()
        pokes.value = lastActivity
    }

    fun voice(f: (Voice) -> Voice) = voice.update(f)

    fun note(msg: String) {
        Log.i("HermesHome", msg)
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.GERMANY).format(java.util.Date())
        log.update { (it + "$t  $msg").takeLast(300) }
    }
}
