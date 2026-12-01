package dev.hermeshome.app.voice

import android.content.Context
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Speaker
import dev.hermeshome.app.core.Vault
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Enrolled voices. Only embeddings are kept, encrypted on the device; recordings are never stored. */
class People(ctx: Context) {
    data class Person(val id: String, val name: String, val color: Long, val prints: List<FloatArray>)

    private val file = File(ctx.filesDir, "people.bin")
    val list = MutableStateFlow(load())

    private fun load(): List<Person> = runCatching {
        val a = JSONArray(String(Vault.openBytes(file.readBytes())))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val p = o.getJSONArray("prints")
            Person(idOf(o.getString("name")), o.getString("name"), o.getLong("color"), (0 until p.length()).map { i -> p.getJSONArray(i).let { v -> FloatArray(v.length()) { v.getDouble(it).toFloat() } } })
        }
    }.getOrDefault(emptyList())

    private fun save() {
        val a = JSONArray()
        list.value.forEach { p -> a.put(JSONObject().put("id", p.id).put("name", p.name).put("color", p.color).put("prints", JSONArray(p.prints.map { f -> JSONArray(f.map { it.toDouble() }) }))) }
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(Vault.sealBytes(a.toString().toByteArray()))
        tmp.renameTo(file)
    }

    @Synchronized fun enroll(name: String, prints: List<FloatArray>) {
        val old = list.value.firstOrNull { it.name.equals(name, true) }
        val p = Person(idOf(name), name, old?.color ?: COLORS[list.value.size % COLORS.size], prints)
        list.value = list.value.filter { it.id != p.id } + p
        save()
    }

    @Synchronized fun remove(id: String) { list.value = list.value.filter { it.id != id }; save() }

    fun identify(e: FloatArray, seconds: Float): Speaker {
        val r = rank(list.value, e)
        val best = r.firstOrNull() ?: return Speaker.GUEST
        val level = decide(best.second, r.getOrNull(1)?.second ?: 0f, seconds, Prefs.speakerStrict)
        return if (level == "unknown") Speaker.GUEST.copy(score = best.second)
        else Speaker(best.first.id, best.first.name, level, best.second, best.first.color)
    }

    companion object {
        val COLORS = listOf(0xFF5AC8FA, 0xFFFF7AA8, 0xFF8BE28B, 0xFFFFB547, 0xFFAF7BFF, 0xFFFF6B5E, 0xFF4DD6C1, 0xFFE4E36A)

        /** The same name is the same person on every display in the house. */
        fun idOf(name: String): String = name.trim().lowercase().replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss").replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).ifEmpty { "person" }

        fun cosine(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

        fun rank(people: List<Person>, e: FloatArray): List<Pair<Person, Float>> = people.filter { it.prints.isNotEmpty() && it.prints[0].size == e.size }
            .map { p -> p to p.prints.map { cosine(it, e) }.sortedDescending().take(3).average().toFloat() }.sortedByDescending { it.second }

        /** Short clips and close seconds must never count as certain. */
        fun decide(best: Float, second: Float, seconds: Float, strict: Float): String {
            val need = strict + if (seconds < 1.2f) 0.1f else 0f
            return when {
                best >= need && best - second >= 0.06f && seconds >= 0.7f -> "sure"
                best >= strict - 0.13f && seconds >= 0.5f -> "likely"
                else -> "unknown"
            }
        }
    }
}
