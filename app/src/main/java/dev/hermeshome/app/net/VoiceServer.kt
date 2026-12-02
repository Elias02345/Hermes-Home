package dev.hermeshome.app.net

import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Lang
import dev.hermeshome.app.core.Link
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Optional voice server in the house: recognition, voice fingerprints and speech on a bigger machine.
 * Hermes hands out address and ticket. Everything falls back to the models on this device.
 */
object VoiceServer {
    val state = MutableStateFlow(Link.NONE)
    @Volatile var info = ""; private set
    @Volatile private var socket: WebSocket? = null
    @Volatile private var generation = 0
    @Volatile private var url = ""
    @Volatile private var ticket = ""
    private var attempt = 0
    private val ids = AtomicInteger(1)
    private val open = ConcurrentHashMap<Int, Call>()

    private class Call(val onPartial: ((String) -> Unit)? = null) {
        val done = CountDownLatch(1)
        val pcm = ByteArrayOutputStream()
        @Volatile var result: JSONObject? = null
    }

    fun online() = Prefs.voiceServer && state.value == Link.ONLINE
    /** Seconds of work per second of speech on the server. */
    @Volatile var speed = 1.0; private set

    /** Recognition: the server hears better. Speech: whoever is faster. Who speaks: the device, if it can. */
    fun doesStt() = online() && Prefs.placeStt != "device" && !Lang.smallFirst
    fun doesTts(local: Double?) = online() && when (Prefs.placeTts) { "device" -> local == null; "server" -> true; else -> local == null || local > 0.25 || speed < local }
    fun doesSpeaker(local: Boolean) = online() && when (Prefs.placeSpeaker) { "device" -> !local; "server" -> true; else -> !local }

    /** From Hermes after every login. An address without a host means: same host as Hermes. */
    fun offer(address: String, newTicket: String) {
        val base = HermesClient.base() ?: return
        val full = if (address.isEmpty()) base else if (address.startsWith(":")) "ws://${URI(base).host}$address" else address
        val changed = full != url
        url = full; ticket = newTicket
        if (changed || state.value != Link.ONLINE) connect()
    }

    @Synchronized fun connect() {
        val gen = ++generation
        socket?.cancel(); socket = null
        failAll()
        if (!Prefs.voiceServer || url.isEmpty() || ticket.isEmpty()) { state.value = Link.NONE; return }
        state.value = Link.CONNECTING
        Hub.scope.launch(Dispatchers.IO) {
            if (!Net.allowed(url)) { state.value = Link.DENIED; info = "unverschlüsselt außerhalb des Heimnetzes"; return@launch }
            if (gen == generation) socket = Net.ws.newWebSocket(Request.Builder().url(url).build(), Handler(gen))
        }
    }

    private fun retry(gen: Int, refresh: Boolean) {
        if (gen != generation) return
        failAll()
        val wait = minOf(60_000L, 2000L shl minOf(attempt++, 5))
        Hub.scope.launch {
            delay(wait)
            if (gen != generation) return@launch
            if (refresh) ticket = ""
            // A fresh ticket triggers the connection; without Hermes try again with the old one.
            if (!HermesClient.askTicket() && ticket.isNotEmpty()) connect() else if (!refresh) connect()
        }
    }

    private fun failAll() { open.values.forEach { it.done.countDown() }; open.clear() }

    private fun send(o: JSONObject) = socket?.send(o.toString()) ?: false

    private fun audio(id: Int, x: FloatArray) {
        val b = ByteArray(5 + x.size * 2)
        b[0] = 1
        for (i in 0..3) b[1 + i] = (id ushr (24 - 8 * i)).toByte()
        for (i in x.indices) {
            val v = (x[i].coerceIn(-1f, 1f) * 32767).toInt()
            b[5 + 2 * i] = v.toByte(); b[6 + 2 * i] = (v shr 8).toByte()
        }
        socket?.send(b.toByteString())
    }

    private fun await(id: Int, c: Call, ms: Long): JSONObject? {
        val ok = c.done.await(ms, TimeUnit.MILLISECONDS)
        open.remove(id)
        if (!ok) { send(JSONObject().put("type", "cancel").put("id", id)); Hub.note("Sprachserver: keine Antwort in ${ms / 1000} s") }
        return c.result?.takeIf { ok && it.optString("type") != "failed" }
    }

    /** Streams while the user speaks, so the server has everything when the sentence ends. */
    class Stt(private val id: Int) {
        @Volatile var partial = ""; internal set
        private var ended = false
        fun feed(x: FloatArray) = audio(id, x)
        fun cancel() { if (!ended) { ended = true; open.remove(id); send(JSONObject().put("type", "cancel").put("id", id)) } }
        /** Null when the server failed; an empty string means nothing was understood. */
        fun finish(ms: Long): String? {
            val c = open[id] ?: return null
            ended = true
            val t = System.nanoTime()
            if (!send(JSONObject().put("type", "end").put("id", id))) { open.remove(id); return null }
            val r = await(id, c, ms) ?: return null
            Hub.note("Sprachserver: ${(System.nanoTime() - t) / 1_000_000} ms, davon Rechnen ${r.optInt("ms")} ms")
            return r.optString("text")
        }
    }

    fun stt(): Stt? {
        if (!doesStt()) return null
        val id = ids.getAndIncrement()
        val s = Stt(id)
        open[id] = Call { s.partial = it }
        if (send(JSONObject().put("type", "stt").put("id", id).put("partials", true))) return s
        open.remove(id); return null
    }

    fun embed(x: FloatArray): FloatArray? {
        if (!online()) return null
        val id = ids.getAndIncrement(); val c = Call()
        open[id] = c
        if (!send(JSONObject().put("type", "embed").put("id", id))) { open.remove(id); return null }
        var p = 0
        while (p < x.size) { audio(id, x.copyOfRange(p, minOf(x.size, p + 16000))); p += 16000 }
        send(JSONObject().put("type", "end").put("id", id))
        val v = await(id, c, 4000)?.optJSONArray("vector") ?: return null
        return FloatArray(v.length()) { v.getDouble(it).toFloat() }.takeIf { it.size > 32 }
    }

    /** Samples and sample rate; null falls back to the voice on this device. */
    fun tts(text: String, voice: Int, speed: Float, steps: Int, lang: String = dev.hermeshome.app.core.Lang.code): Pair<FloatArray, Int>? {
        if (!online()) return null
        val id = ids.getAndIncrement(); val c = Call()
        open[id] = c
        if (!send(JSONObject().put("type", "tts").put("id", id).put("text", text).put("voice", voice).put("speed", speed.toDouble()).put("steps", steps).put("lang", lang))) { open.remove(id); return null }
        val r = await(id, c, 20_000) ?: return null
        val b = c.pcm.toByteArray()
        val out = FloatArray(b.size / 2) { ((b[2 * it + 1].toInt() shl 8) or (b[2 * it].toInt() and 0xFF)) / 32768f }
        return if (out.isEmpty()) null else out to r.optInt("rate", 44100)
    }

    private class Handler(val gen: Int) : WebSocketListener() {
        private var denied = false
        private fun stale() = gen != generation

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (stale()) return
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (m.optString("type")) {
                "challenge" -> webSocket.send(JSONObject().put("ticket", ticket).put("sig", Vault.sign("voice|" + m.getString("nonce"))).toString())
                "ready" -> {
                    attempt = 0; info = ""
                    Prefs.voiceSeen = true
                    speed = m.optDouble("speed", 1.0)
                    state.value = Link.ONLINE
                    Hub.note("Sprachserver verbunden (Stimme ${m.optDouble("speed")} s je Sekunde Ton)")
                }
                "denied" -> { denied = true; info = "Zugang abgelehnt"; state.value = Link.DENIED; Hub.note("Sprachserver: $info") }
                "partial" -> open[m.optInt("id")]?.onPartial?.invoke(m.optString("text"))
                "text", "embedding", "done", "failed" -> open[m.optInt("id")]?.let { it.result = m; it.done.countDown() }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (stale() || bytes.size < 5 || bytes[0].toInt() != 2) return
            var id = 0
            for (i in 1..4) id = (id shl 8) or (bytes[i].toInt() and 0xFF)
            open[id]?.pcm?.write(bytes.toByteArray(), 5, bytes.size - 5)
        }

        private fun lost(why: String) {
            if (stale()) return
            if (!denied) { if (state.value == Link.ONLINE) Hub.note("Sprachserver getrennt: $why"); info = why; state.value = Link.OFFLINE }
            retry(gen, denied)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(if (response?.code == 503) "startet noch" else t.message ?: t.javaClass.simpleName)
        override fun onClosed(webSocket: WebSocket, c: Int, reason: String) = lost("geschlossen")
        override fun onClosing(webSocket: WebSocket, c: Int, reason: String) { webSocket.close(1000, null) }
    }
}
