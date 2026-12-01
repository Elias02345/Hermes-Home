package dev.hermeshome.app.net

import dev.hermeshome.app.core.Entity
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Link
import dev.hermeshome.app.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

/** Live states over the Home Assistant WebSocket, commands over REST. */
object HomeAssistant {
    private val json = "application/json".toMediaType()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var generation = 0
    private var attempt = 0

    private fun base() = Prefs.haUrl.trim().trimEnd('/').let { if (it.isEmpty() || "://" in it) it else "http://$it" }
    fun configured() = Prefs.haUrl.isNotEmpty() && Prefs.haToken.isNotEmpty()

    @Synchronized fun connect() {
        val gen = ++generation
        socket?.cancel(); socket = null
        if (!configured()) { Hub.ha.value = Link.NONE; return }
        Hub.ha.value = Link.CONNECTING
        Hub.scope.launch(Dispatchers.IO) {
            if (!Net.allowed(base())) { Hub.ha.value = Link.DENIED; return@launch }
            if (gen != generation) return@launch
            val url = base().replaceFirst("http", "ws") + "/api/websocket"
            runCatching { socket = Net.ws.newWebSocket(Request.Builder().url(url).build(), Ws(gen)) }.onFailure { Hub.ha.value = Link.OFFLINE }
        }
    }

    private class Ws(val gen: Int) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (gen != generation) return
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (m.optString("type")) {
                "auth_required" -> webSocket.send(JSONObject().put("type", "auth").put("access_token", Prefs.haToken).toString())
                "auth_invalid" -> { Hub.ha.value = Link.DENIED; webSocket.close(1000, null) }
                "auth_ok" -> {
                    attempt = 0
                    Hub.ha.value = Link.ONLINE
                    Hub.note("Home Assistant verbunden")
                    webSocket.send(JSONObject().put("id", 1).put("type", "get_states").toString())
                    webSocket.send(JSONObject().put("id", 2).put("type", "subscribe_events").put("event_type", "state_changed").toString())
                }
                "result" -> if (m.optInt("id") == 1) {
                    val arr = m.optJSONArray("result") ?: JSONArray()
                    Hub.entities.value = (0 until arr.length()).map { parse(arr.getJSONObject(it)) }.associateBy { it.id }
                }
                "event" -> {
                    val d = m.getJSONObject("event").optJSONObject("data") ?: return
                    val id = d.optString("entity_id")
                    val ns = d.optJSONObject("new_state")
                    Hub.entities.value = if (ns == null) Hub.entities.value - id else Hub.entities.value + (id to parse(ns))
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = again()
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = again()
        private fun again() {
            if (gen != generation || Hub.ha.value == Link.DENIED) return
            Hub.ha.value = Link.OFFLINE
            val wait = minOf(60_000L, 2000L shl minOf(attempt++, 5))
            Hub.scope.launch { delay(wait); if (gen == generation) connect() }
        }
    }

    private fun parse(o: JSONObject): Entity {
        val id = o.getString("entity_id")
        val a = o.optJSONObject("attributes") ?: JSONObject()
        return Entity(id, a.optString("friendly_name", id), o.optString("state"), id.substringBefore('.'), a)
    }

    private suspend fun post(path: String, body: JSONObject): String? = withContext(Dispatchers.IO) {
        runCatching {
            Net.http.newCall(Request.Builder().url(base() + path).header("Authorization", "Bearer ${Prefs.haToken}").post(body.toString().toRequestBody(json)).build())
                .execute().use { r -> if (r.isSuccessful) r.body!!.string() else null }
        }.getOrNull()
    }

    suspend fun call(domain: String, service: String, data: JSONObject): Boolean = post("/api/services/$domain/$service", data) != null

    suspend fun toggle(e: Entity): Boolean = when (e.domain) {
        "scene", "script" -> call(e.domain, "turn_on", JSONObject().put("entity_id", e.id))
        "button", "input_button" -> call(e.domain, "press", JSONObject().put("entity_id", e.id))
        "cover" -> call("cover", "toggle", JSONObject().put("entity_id", e.id))
        // Locks need the second factor; a tap on a wall display must not open the door.
        "lock" -> call("lock", "lock", JSONObject().put("entity_id", e.id))
        else -> call("homeassistant", "toggle", JSONObject().put("entity_id", e.id))
    }

    /** Local intents only. Returns the spoken answer, or null when Home Assistant did not understand. */
    suspend fun converse(text: String): String? {
        if (Hub.ha.value != Link.ONLINE) return null
        val r = post("/api/conversation/process", JSONObject().put("text", text).put("language", "de").put("agent_id", "conversation.home_assistant")) ?: return null
        return runCatching {
            val resp = JSONObject(r).getJSONObject("response")
            if (resp.optString("response_type") == "error") null
            else resp.optJSONObject("speech")?.optJSONObject("plain")?.optString("speech").orEmpty().ifEmpty { "Erledigt." }
        }.getOrNull()
    }
}
