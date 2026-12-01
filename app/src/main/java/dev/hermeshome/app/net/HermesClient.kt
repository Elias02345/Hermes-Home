package dev.hermeshome.app.net

import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Link
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Speaker
import dev.hermeshome.app.core.Vault
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit

object Net {
    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    val ws: OkHttpClient = http.newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()

    /** Without TLS only inside the home network. Call off the main thread (resolves names). */
    fun allowed(url: String): Boolean = runCatching {
        val u = URI(url)
        if (u.scheme == "https" || u.scheme == "wss") return true
        val a = InetAddress.getByName(u.host)
        a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
            (a.address[0].toInt() and 0xFF) == 100 && (a.address[1].toInt() and 0xC0) == 64 || // CGNAT range, e.g. Tailscale
            a.address.size == 16 && (a.address[0].toInt() and 0xFE) == 0xFC
    }.getOrDefault(false)

    fun wsUrl(input: String): String {
        var s = input.trim().trimEnd('/')
        s = when {
            s.startsWith("https://") -> "wss://" + s.removePrefix("https://")
            s.startsWith("http://") -> "ws://" + s.removePrefix("http://")
            s.startsWith("ws://") || s.startsWith("wss://") -> s
            else -> "ws://$s"
        }
        val u = URI(s)
        return if (u.port == -1 && u.scheme == "ws") s.replaceFirst(u.host, u.host + ":8657") else s
    }
}

/** One outgoing WebSocket to the home-display plugin; reconnects forever. */
object HermesClient {
    interface Listener {
        fun onDelta(turn: String, text: String)
        fun onFinal(text: String)
        fun onState(state: String, outcome: String)
        suspend fun onCall(action: String, args: JSONObject): JSONObject
        fun actions(): List<String>
        fun onStep(text: String)
    }

    @Volatile var listener: Listener? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var generation = 0
    private var attempt = 0

    /** The server (or, for older setups, the plugin) without a path. */
    fun base(): String? = runCatching { Net.wsUrl(Prefs.hermesUrl).let { s -> val u = URI(s); s.substringBefore(u.rawPath.ifEmpty { "\u0000" } .takeIf { it.length > 1 } ?: "\u0000").trimEnd('/') } }.getOrNull()
    fun httpBase(): String? = base()?.replaceFirst("ws", "http")

    /** Starts pairing if a code is given, otherwise logs in with the device key. */
    @Synchronized fun connect(code: String? = null, onPaired: ((String?) -> Unit)? = null) {
        val gen = ++generation
        socket?.cancel()
        socket = null
        if (Prefs.hermesUrl.isEmpty() || (code == null && Prefs.deviceId.isEmpty())) { Hub.link.value = Link.NONE; return }
        Hub.link.value = Link.CONNECTING
        Hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val url = base()?.let { "$it/display" }
            if (url == null || !Net.allowed(url)) {
                Hub.link.value = Link.DENIED
                Hub.linkInfo.value = "Adresse ungültig oder unverschlüsselt außerhalb des Heimnetzes"
                onPaired?.invoke(Hub.linkInfo.value)
                return@launch
            }
            if (gen != generation) return@launch
            socket = Net.ws.newWebSocket(Request.Builder().url(url).build(), Handler(gen, code, onPaired))
        }
    }

    @Synchronized fun close() { generation++; socket?.close(1000, null); socket = null; Hub.link.value = Link.NONE }

    private fun retry(gen: Int) {
        if (gen != generation) return
        val wait = minOf(30_000L, 1000L shl minOf(attempt++, 5))
        Hub.scope.launch { delay(wait); if (gen == generation) connect() }
    }

    private fun send(o: JSONObject): Boolean = socket?.send(o.toString()) ?: false

    fun online() = Hub.link.value == Link.ONLINE

    /** Introduces this device; repeated when its abilities change. */
    fun hello() {
        if (online()) runCatching { send(JSONObject().put("type", "hello").put("actions", JSONArray(listener?.actions() ?: emptyList<String>()))
            .put("caps", dev.hermeshome.app.device.Caps.json()).put("people", dev.hermeshome.app.device.Caps.people())) }
    }

    fun utter(text: String, speaker: Speaker): Boolean =
        online() && send(JSONObject().put("type", "utterance").put("id", UUID.randomUUID().toString()).put("text", text).put("lang", dev.hermeshome.app.core.Lang.code).put("speaker", speaker.json()))

    /** Asks for a fresh voice server ticket; the answer arrives as "voice". */
    fun askTicket(): Boolean = online() && send(JSONObject().put("type", "ticket"))

    /** A touched control of a drawing; the plugin knows what it may do. */
    fun control(id: Int, name: String, value: Any?): Boolean = online() && send(JSONObject().put("type", "control").put("id", id).put("name", name).put("value", value ?: JSONObject.NULL))
    fun drawingClosed() { if (online()) send(JSONObject().put("type", "drawing_closed")) }

    fun stop(speaker: Speaker) = send(JSONObject().put("type", "stop").put("speaker", speaker.json()))

    fun approve(yes: Boolean) {
        Hub.approval.value = null
        send(JSONObject().put("type", "approval").put("choice", if (yes) "once" else "deny"))
    }

    private class Handler(val gen: Int, val code: String?, val onPaired: ((String?) -> Unit)?) : WebSocketListener() {
        private var reported = false
        private var welcome = false
        private fun report(err: String?) { if (!reported) { reported = true; onPaired?.invoke(err) } }
        private fun stale() = gen != generation

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (stale()) return
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (m.optString("type")) {
                "challenge" -> {
                    val nonce = m.getString("nonce")
                    val o = JSONObject().put("sig", Vault.sign(nonce))
                    if (code != null) o.put("type", "pair").put("key", Vault.publicKey()).put("code", code).put("name", Prefs.deviceName).put("room", Prefs.room)
                    else o.put("type", "auth").put("device", Prefs.deviceId)
                    webSocket.send(o.toString())
                }
                "welcome" -> {
                    attempt = 0
                    welcome = true
                    Prefs.deviceId = m.getString("device")
                    Hub.link.value = Link.ONLINE
                    Hub.linkInfo.value = ""
                    Hub.note("Hermes verbunden")
                    hello()
                    report(null)
                }
                "denied" -> {
                    val why = when (m.optString("reason")) {
                        "bad code" -> "Code falsch oder abgelaufen"
                        "bad signature" -> "Signatur abgelehnt"
                        else -> "Gerät ist nicht gekoppelt"
                    }
                    Hub.link.value = Link.DENIED
                    Hub.linkInfo.value = why
                    Hub.note("Hermes: $why")
                    report(why)
                }
                "delta" -> listener?.onDelta(m.getString("turn"), m.getString("text"))
                "final" -> listener?.onFinal(m.getString("text"))
                "state" -> listener?.onState(m.getString("state"), m.optString("outcome"))
                "renamed" -> { Prefs.deviceName = m.optString("name"); Prefs.room = m.optString("room") }
                "voice" -> VoiceServer.offer(m.optString("url"), m.optString("ticket"))
                "control_result" -> dev.hermeshome.app.ui.Canvas.answer(m.optInt("id"), m.optJSONObject("result") ?: JSONObject())
                "values" -> dev.hermeshome.app.ui.Canvas.values(m.optJSONObject("values") ?: JSONObject())
                "step" -> listener?.onStep(m.optString("text"))
                "notice" -> Hub.note("Hermes: " + m.optString("text").take(160).lines().joinToString(" "))
                "approval" -> {
                    Hub.note("Freigabe angefragt")
                    Hub.approval.value = dev.hermeshome.app.core.Approval(m.optString("text"), m.optString("command"))
                    Hub.poke()
                    if (!Hub.appInFront.value) dev.hermeshome.app.device.DisplayControl.home()
                }
                "call" -> Hub.scope.launch {
                    val id = m.getString("id")
                    val res = try {
                        listener?.onCall(m.getString("action"), m.optJSONObject("args") ?: JSONObject()) ?: JSONObject().put("error", "not ready")
                    } catch (e: Throwable) {
                        JSONObject().put("error", "${e.javaClass.simpleName}: ${e.message}")
                    }
                    webSocket.send(JSONObject().put("type", "result").put("id", id).put("result", res).toString())
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (stale()) return
            Hub.link.value = Link.OFFLINE
            Hub.linkInfo.value = if (response?.code == 503) "Server da, aber Hermes ist nicht verbunden" else t.message ?: t.javaClass.simpleName
            report("Nicht erreichbar: ${Hub.linkInfo.value}")
            // A failed pairing is the user's to repeat; once paired this is a connection like any other.
            if (code == null || welcome) retry(gen)
        }

        override fun onClosed(webSocket: WebSocket, c: Int, reason: String) {
            if (stale()) return
            if (Hub.link.value == Link.DENIED) return
            if (c == 4003) { Hub.link.value = Link.DENIED; Hub.linkInfo.value = "Gerät ist nicht mehr gekoppelt"; Hub.note(Hub.linkInfo.value); return }
            Hub.link.value = Link.OFFLINE
            report("Verbindung geschlossen")
            retry(gen)
        }

        override fun onClosing(webSocket: WebSocket, c: Int, reason: String) { webSocket.close(1000, null) }
    }
}
