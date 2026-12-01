package dev.hermeshome.bench

import android.content.Context
import android.os.BatteryManager
import android.content.Intent
import android.content.IntentFilter
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.WaveReader
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val RATE = 16000

/** Models are pushed to the app's external files dir, so no storage permission is needed. */
class Env(val ctx: Context) {
    val root: File = ctx.getExternalFilesDir(null)!!
    val models = File(root, "models").apply { mkdirs() }
    val audio = File(root, "audio").apply { mkdirs() }
    private val results = File(root, "results.jsonl")

    fun model(name: String): File? = File(models, name).takeIf { it.exists() }

    fun append(job: String, status: String, data: JSONObject) {
        val line = JSONObject().put("job", job).put("status", status).put("time", System.currentTimeMillis()).put("data", data)
        results.appendText(line.toString() + "\n")
    }

    fun clear() { results.delete(); File(root, "started").deleteRecursively() }
    fun allResults(): List<JSONObject> =
        if (results.exists()) results.readLines().mapNotNull { runCatching { JSONObject(it) }.getOrNull() } else emptyList()
    fun started(job: String): File = File(root, "started").apply { mkdirs() }.resolve(job.replace('/', '_'))
}

inline fun <T> timed(block: () -> T): Pair<T, Double> {
    val t = SystemClock.elapsedRealtimeNanos()
    val r = block()
    return r to (SystemClock.elapsedRealtimeNanos() - t) / 1e9
}

fun pssMb(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss / 1024

fun thermal(ctx: Context): JSONObject {
    val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    return JSONObject()
        .put("batteryC", (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0)
        .put("level", b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
        .put("status", ctx.getSystemService(PowerManager::class.java).currentThermalStatus)
}

fun round3(v: Double) = Math.round(v * 1000) / 1000.0

/** Linear resampling is enough for speech that only feeds a recognizer benchmark. */
fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
    if (from == to) return x
    val n = (x.size.toLong() * to / from).toInt()
    return FloatArray(n) { i ->
        val p = i.toDouble() * from / to
        val k = p.toInt().coerceAtMost(x.size - 1)
        val f = (p - k).toFloat()
        x[k] * (1 - f) + x[(k + 1).coerceAtMost(x.size - 1)] * f
    }
}

fun writeWav(f: File, x: FloatArray, rate: Int = RATE) {
    val data = ByteBuffer.allocate(x.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    x.forEach { data.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
    val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    h.put("RIFF".toByteArray()).putInt(36 + x.size * 2).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(x.size * 2)
    RandomAccessFile(f, "rw").use { it.setLength(0); it.write(h.array()); it.write(data.array()) }
}

fun readWav(f: File): FloatArray {
    val w = WaveReader.readWave(f.path)
    return resample(w.samples, w.sampleRate, RATE)
}

private fun words(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }

/** Word errors and reference length; summed over sentences they give WER. */
fun wordErrors(ref: String, hyp: String): Pair<Int, Int> {
    val a = words(ref); val b = words(hyp)
    var prev = IntArray(b.size + 1) { it }
    for (i in 1..a.size) {
        val cur = IntArray(b.size + 1); cur[0] = i
        for (j in 1..b.size) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        prev = cur
    }
    return prev[b.size] to a.size
}

val SENTENCES = listOf(
    "Schalte bitte das Licht im Wohnzimmer aus und mach die Heizung etwas wärmer.",
    "Wie wird das Wetter morgen früh in Hamburg?",
    "Stell einen Timer für die Nudeln und erinnere mich danach an die Wäsche.",
    "Spiel ruhige Klaviermusik in der Küche, aber nicht so laut.",
    "Erstelle eine Automation, die abends bei Sonnenuntergang die Rollläden schließt.",
    "Was steht heute auf meinem Kalender, und wann muss ich losfahren?",
    "Setz Milch, Brot und Waschmittel auf die Einkaufsliste.",
    "Nein, ich meinte die Stehlampe neben dem Sofa, nicht die Deckenlampe.",
)
