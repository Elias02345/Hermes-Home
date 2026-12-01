package dev.hermeshome.app.voice

import android.content.Context
import android.os.Environment
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.net.Net
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest

const val RATE = 16000

/** Model files: small ones ship with the APK, large ones are downloaded once and checked by SHA-256. */
class Models(private val ctx: Context) {
    data class Item(val group: String, val url: String, val path: String, val size: Long, val sha256: String)
    data class Progress(val done: Long = 0, val total: Long = 0, val file: String = "", val error: String? = null, val running: Boolean = false)

    /** Asked every time: right after boot the shared storage is not mounted yet. */
    val dir: File get() = (ctx.getExternalFilesDir("models") ?: File(ctx.filesDir, "models")).apply { mkdirs() }

    /** Blocks until the storage is there and models that were present before are visible again. */
    fun awaitStorage() {
        for (i in 0 until 180) {
            val mounted = Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED
            if (mounted && (!Prefs.modelsSeen || ready())) break
            if (mounted && i > 90) break
            Thread.sleep(1000)
        }
        if (ready()) Prefs.modelsSeen = true
    }

    val wakeDir: File = File(ctx.filesDir, "wake")
    val progress = MutableStateFlow(Progress())

    val items: List<Item> by lazy {
        val a = JSONArray(ctx.assets.open("models.json").reader().readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { Item(it.getString("group"), it.getString("url"), it.getString("path"), it.getLong("size"), it.getString("sha256")) }
    }

    fun group(name: String) = items.filter { it.group == name }
    fun has(name: String) = group(name).all { File(dir, it.path).length() == it.size }
    fun folder(name: String): File = File(dir, group(name).first().path).let { if ('/' in group(name).first().path) it.parentFile!! else it }
    /** With a voice server this device only needs the small model that hears the wake word. */
    fun required(): List<String> = if (dev.hermeshome.app.net.VoiceServer.online()) listOf(wake()) else listOf(wake(), "supertonic", "speaker")
    /** The small model that hears the wake word, in the language of the device. */
    fun wake(): String = if (dev.hermeshome.app.core.Lang.code == "de") "kroko" else "kroko-" + dev.hermeshome.app.core.Lang.code
    fun ready() = required().all { has(it) }
    fun megabytes(groups: List<String>) = items.filter { it.group in groups }.sumOf { it.size } / 1_000_000

    fun unpackBundled() {
        wakeDir.mkdirs()
        for (n in ctx.assets.list("wake").orEmpty()) {
            val f = File(wakeDir, n)
            val size = ctx.assets.open("wake/$n").use { it.available().toLong() }
            if (f.length() != size) ctx.assets.open("wake/$n").use { i -> f.outputStream().use { i.copyTo(it) } }
        }
    }

    suspend fun download(groups: List<String>): Boolean = withContext(Dispatchers.IO) {
        if (progress.value.running) return@withContext false
        val todo = items.filter { it.group in groups }
        val total = todo.sumOf { it.size }
        var done = 0L
        progress.value = Progress(0, total, running = true)
        try {
            for (item in todo) {
                val target = File(dir, item.path)
                if (target.length() != item.size) fetch(item, target) { n -> progress.value = Progress(done + n, total, target.name, running = true) }
                done += item.size
                progress.value = Progress(done, total, target.name, running = true)
            }
            progress.value = Progress(total, total)
            if (ready()) Prefs.modelsSeen = true
            true
        } catch (e: Exception) {
            Hub.note("Download: $e")
            progress.value = Progress(done, total, error = e.message ?: e.toString())
            false
        }
    }

    private fun fetch(item: Item, target: File, onBytes: (Long) -> Unit) {
        target.parentFile!!.mkdirs()
        val part = File(target.path + ".part")
        var tries = 0
        while (true) {
            try {
                var have = part.length()
                if (have < item.size) {
                    val req = Request.Builder().url(item.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
                    Net.http.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        if (r.code != 206) { part.delete(); have = 0 }
                        java.io.FileOutputStream(part, have > 0).use { out ->
                            val buf = ByteArray(1 shl 16); val input = r.body!!.byteStream()
                            while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); have += n; onBytes(have) }
                        }
                    }
                }
                if (sha(part) != item.sha256) { part.delete(); throw IOException("Prüfsumme falsch: ${target.name}") }
                if (!part.renameTo(target)) throw IOException("Speichern fehlgeschlagen: ${target.name}")
                return
            } catch (e: IOException) {
                if (++tries >= 4) throw e
                Thread.sleep(2000L * tries)
            }
        }
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
