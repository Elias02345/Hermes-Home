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
    /** Voices of strangers (LibriSpeech, CC-BY-4.0): a voice is only certain when it is clearly closer to the person than to any of them. */
    private val strangers: Array<FloatArray> = runCatching {
        val b = java.nio.ByteBuffer.wrap(ctx.assets.open("voice/cohort.bin").use { it.readBytes() }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val n = b.int; val d = b.int
        Array(n) { FloatArray(d) { android.util.Half.toFloat(b.short) } }
    }.getOrDefault(emptyArray())

    /** [prints]: learned on purpose, kept. [auto]: from daily use, renewed. */
    data class Person(val id: String, val name: String, val color: Long, val prints: List<FloatArray>, val auto: List<FloatArray> = emptyList()) {
        val all get() = prints + auto
        /** How close this voice usually is to itself: the tenth weakest of a hundred. */
        val own: Float by lazy { closeness(all) }
    }

    private val file = File(ctx.filesDir, "people.bin")
    val list = MutableStateFlow(load())

    private fun load(): List<Person> = runCatching {
        val a = JSONArray(String(Vault.openBytes(file.readBytes())))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            fun list(k: String) = o.optJSONArray(k)?.let { p -> (0 until p.length()).map { i -> p.getJSONArray(i).let { v -> FloatArray(v.length()) { v.getDouble(it).toFloat() } } } } ?: emptyList()
            Person(idOf(o.getString("name")), o.getString("name"), o.getLong("color"), list("prints"), list("auto"))
        }
    }.getOrElse {
        // Never overwrite voices that could not be read; maybe the key store answers again later.
        if (file.exists()) { file.renameTo(File(file.path + ".unreadable-" + System.currentTimeMillis())); dev.hermeshome.app.core.Hub.note("Stimmen nicht lesbar, beiseitegelegt: $it") }
        emptyList()
    }

    private fun json(l: List<FloatArray>) = JSONArray(l.map { f -> JSONArray(f.map { Math.round(it * 1e5) / 1e5 }) })

    private fun save() {
        val a = JSONArray()
        list.value.forEach { p -> a.put(JSONObject().put("id", p.id).put("name", p.name).put("color", p.color).put("prints", json(p.prints)).put("auto", json(p.auto))) }
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(Vault.sealBytes(a.toString().toByteArray()))
        tmp.renameTo(file)
    }

    @Synchronized fun enroll(name: String, prints: List<FloatArray>) {
        val old = list.value.firstOrNull { it.name.equals(name, true) }
        // More of the same voice adds up; a voice that is quite different replaces the old one.
        val same = old != null && old.prints.isNotEmpty() && old.prints[0].size == prints[0].size && prints.map { e -> score(old, e) }.average() > 0.35
        val keep = if (same) spread(old!!.prints + prints, MOST) else spread(prints, MOST)
        val p = Person(idOf(name), name, old?.color ?: COLORS[list.value.size % COLORS.size], keep, if (same) old!!.auto else emptyList())
        list.value = list.value.filter { it.id != p.id } + p
        save()
    }

    private var day = 0L
    private var today = 0

    /** Daily use: a very certain sample that adds something new. At most twelve a day, so nobody else creeps in. */
    @Synchronized fun adapt(id: String, e: FloatArray, sure: Float) {
        val p = list.value.firstOrNull { it.id == id } ?: return
        if (p.prints.isEmpty() || p.prints[0].size != e.size) return
        val d = System.currentTimeMillis() / 86_400_000L
        if (d != day) { day = d; today = 0 }
        val others = list.value.filter { it.id != id }.maxOfOrNull { score(it, e) } ?: 0f
        // It also has to fit what was learned on purpose, not only what came later.
        val anchor = p.prints.map { cosine(it, e) }.sortedDescending().take(3).average().toFloat()
        if (today >= 12 || sure < need(p, Prefs.speakerStrict) + 0.05f || sure - others < 0.15f || anchor < 0.4f) return
        if (p.all.maxOf { cosine(it, e) } > 0.94f) return
        today++
        val n = p.copy(auto = spread(p.auto + e, MOST_AUTO))
        list.value = list.value.map { if (it.id == id) n else it }
        save()
    }

    @Synchronized fun remove(id: String) { list.value = list.value.filter { it.id != id }; save() }

    fun identify(e: FloatArray, seconds: Float): Speaker {
        val r = rank(list.value, e)
        val best = r.firstOrNull() ?: return Speaker.GUEST
        var level = decide(best.second, r.getOrNull(1)?.second ?: 0f, seconds, need(best.first, Prefs.speakerStrict))
        if (level == "sure" && best.second - strangerScore(strangers, e) < STRANGER_MARGIN) level = "likely"
        return if (level == "unknown") Speaker.GUEST.copy(score = best.second)
        else Speaker(best.first.id, best.first.name, level, best.second, best.first.color)
    }

    companion object {
        val COLORS = listOf(0xFF5AC8FA, 0xFFFF7AA8, 0xFF8BE28B, 0xFFFFB547, 0xFFAF7BFF, 0xFFFF6B5E, 0xFF4DD6C1, 0xFFE4E36A)

        /** The same name is the same person on every display in the house. */
        fun idOf(name: String): String = name.trim().lowercase().replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss").replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).ifEmpty { "person" }

        fun cosine(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

        fun rank(people: List<Person>, e: FloatArray): List<Pair<Person, Float>> = people.filter { it.prints.isNotEmpty() && it.prints[0].size == e.size }
            .map { it to score(it, e) }.sortedByDescending { it.second }

        const val MOST = 60
        /** Measured with 40 real speakers: with it no stranger was taken for somebody, without it one in two hundred. */
        const val STRANGER_MARGIN = 0.05f

        fun strangerScore(strangers: Array<FloatArray>, e: FloatArray): Float {
            if (strangers.isEmpty() || strangers[0].size != e.size) return -1f
            val top = FloatArray(3) { -1f }
            for (s in strangers) { val c = cosine(s, e); if (c > top[2]) { top[2] = c; top.sort(); top.reverse() } }
            return top.average().toFloat()
        }
        const val MOST_AUTO = 60

        /** With many samples the closest few count, so different moods and distances may each have their own. */
        fun score(p: Person, e: FloatArray): Float {
            val l = p.all
            if (l.isEmpty()) return 0f
            return l.map { cosine(it, e) }.sortedDescending().take(if (l.size >= 24) 5 else 3).average().toFloat()
        }

        fun closeness(l: List<FloatArray>): Float {
            if (l.size < 12) return 0f
            val s = l.mapIndexed { i, a -> l.filterIndexed { j, _ -> j != i }.map { cosine(it, a) }.sortedDescending().take(5).average().toFloat() }.sorted()
            return s[s.size / 10]
        }

        /** A voice that is always close to itself may be judged more strictly, a changing one a little less. */
        fun need(p: Person, strict: Float): Float = if (p.own <= 0f) strict else (p.own - 0.08f).coerceIn(strict - 0.06f, strict + 0.08f)

        /** The most different ones stay when there are too many. */
        fun spread(l: List<FloatArray>, most: Int): List<FloatArray> {
            val out = l.toMutableList()
            while (out.size > most) {
                var worst = 0; var top = -1f
                for (i in out.indices) for (j in i + 1 until out.size) { val c = cosine(out[i], out[j]); if (c > top) { top = c; worst = i } }
                out.removeAt(worst)
            }
            return out
        }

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
