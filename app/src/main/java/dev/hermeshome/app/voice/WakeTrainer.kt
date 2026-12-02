package dev.hermeshome.app.voice

import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Lang
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Vault
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A small network on the sound features of the last 1.3 seconds: 16 frames of 96 numbers. */
class WakeNet(val w1: FloatArray, val b1: FloatArray, val w2: FloatArray, var b2: Float, val mean: FloatArray, val scale: FloatArray) {
    /** Feature i of the window comes from [x] (normal units). */
    fun score(x: FloatArray): Float {
        val h = b1.size
        var z = b2
        for (j in 0 until h) {
            var s = b1[j]
            val o = j * SIZE
            for (i in 0 until SIZE) s += (x[i] - mean[i]) * scale[i] * w1[o + i]
            if (s > 0) z += s * w2[j]
        }
        return sigmoid(z)
    }

    fun write(d: DataOutputStream) { d.writeInt(b1.size); for (a in listOf(w1, b1, w2, mean, scale)) a.forEach(d::writeFloat); d.writeFloat(b2) }

    companion object {
        const val SIZE = 1536
        fun sigmoid(z: Float) = 1f / (1f + exp(-z.coerceIn(-30f, 30f)))
        fun read(d: DataInputStream): WakeNet {
            val h = d.readInt()
            fun a(n: Int) = FloatArray(n) { d.readFloat() }
            return WakeNet(a(SIZE * h), a(h), a(h), 0f, a(SIZE), a(SIZE)).also { it.b2 = d.readFloat() }
        }
    }
}

/** Training: Adam, hard examples twice. Input rows are written by a callback, so nothing large lies in memory. */
object WakeLearn {
    interface Rows { val count: Int; fun row(i: Int, into: FloatArray) }

    fun fit(pos: Rows, neg: Rows, hidden: Int = 24, seed: Long = 1, stop: () -> Boolean = { false }, progress: (Float) -> Unit = {}): WakeNet? {
        val n = WakeNet.SIZE
        val r = Random(seed)
        // Normal units from a sample of everything.
        val mean = FloatArray(n); val scale = FloatArray(n); val buf = FloatArray(n)
        var m = 0
        val sq = FloatArray(n)
        val probe = min(4000, neg.count)
        for (k in 0 until probe) { neg.row(r.nextInt(neg.count), buf); m++; for (i in 0 until n) { mean[i] += buf[i]; sq[i] += buf[i] * buf[i] } }
        for (k in 0 until min(1500, pos.count)) { pos.row(r.nextInt(pos.count), buf); m++; for (i in 0 until n) { mean[i] += buf[i]; sq[i] += buf[i] * buf[i] } }
        for (i in 0 until n) { mean[i] /= m; scale[i] = 1f / (sqrt(max(0f, sq[i] / m - mean[i] * mean[i])) + 1e-3f) }

        var hard = IntArray(min(9000, neg.count)) { if (neg.count <= 9000) it else r.nextInt(neg.count) }
        var net: WakeNet? = null
        val rounds = 3
        for (round in 0 until rounds) {
            net = train(pos, neg, hard, mean, scale, hidden, 6 + 3 * round, Random(seed + round), stop) ?: return null
            progress((round + 0.7f) / rounds)
            if (round == rounds - 1) break
            val found = ArrayList<Int>()
            for (i in 0 until neg.count) { neg.row(i, buf); if (net.score(buf) > 0.05f) found.add(i); if (i % 2000 == 0 && stop()) return null }
            found.shuffle(r)
            val more = found.take(6000)
            hard += (more + more).toIntArray()
            progress((round + 1f) / rounds)
        }
        return net
    }

    private fun train(pos: Rows, neg: Rows, negIdx: IntArray, mean: FloatArray, scale: FloatArray, h: Int, epochs: Int, r: Random, stop: () -> Boolean): WakeNet? {
        val n = WakeNet.SIZE
        val w1 = FloatArray(n * h) { (r.nextGaussian() / sqrt(n.toDouble())).toFloat() }
        val b1 = FloatArray(h); val w2 = FloatArray(h) { (r.nextGaussian() / sqrt(h.toDouble())).toFloat() }
        val net = WakeNet(w1, b1, w2, -2f, mean, scale)
        val m1 = FloatArray(n * h); val v1 = FloatArray(n * h); val mb = FloatArray(h); val vb = FloatArray(h); val m2 = FloatArray(h); val v2 = FloatArray(h)
        var mo = 0f; var vo = 0f
        val g1 = FloatArray(n * h); val gb = FloatArray(h); val g2 = FloatArray(h)
        val total = pos.count + negIdx.size
        val order = IntArray(total) { it }
        val weight = negIdx.size.toFloat() / max(1, pos.count) * 0.2f
        val x = FloatArray(n); val a = FloatArray(h)
        var t = 0
        val batch = 64
        for (e in 0 until epochs) {
            for (i in total - 1 downTo 1) { val j = r.nextInt(i + 1); val s = order[i]; order[i] = order[j]; order[j] = s }
            var p = 0
            while (p < total) {
                if (stop()) return null
                val size = min(batch, total - p)
                g1.fill(0f); gb.fill(0f); g2.fill(0f); var go = 0f
                for (k in p until p + size) {
                    val id = order[k]
                    val y = if (id < pos.count) 1f else 0f
                    if (id < pos.count) pos.row(id, x) else neg.row(negIdx[id - pos.count], x)
                    for (i in 0 until n) x[i] = (x[i] - mean[i]) * scale[i]
                    var z = net.b2
                    for (j in 0 until h) { var s = b1[j]; val o = j * n; for (i in 0 until n) s += x[i] * w1[o + i]; a[j] = if (s > 0) s else 0f; z += a[j] * w2[j] }
                    val g = (WakeNet.sigmoid(z) - y) * (if (y > 0) weight else 1f) / size
                    if (g > -1e-7f && g < 1e-7f) continue
                    go += g
                    for (j in 0 until h) if (a[j] > 0) { g2[j] += g * a[j]; val d = g * w2[j]; gb[j] += d; val o = j * n; for (i in 0 until n) g1[o + i] += d * x[i] }
                }
                t++
                val lr = 1e-3f; val c1 = 1f - Math.pow(0.9, t.toDouble()).toFloat(); val c2 = 1f - Math.pow(0.999, t.toDouble()).toFloat()
                fun step(q: FloatArray, g: FloatArray, m: FloatArray, v: FloatArray, decay: Float) {
                    for (i in q.indices) {
                        val d = g[i] + decay * q[i]
                        m[i] = 0.9f * m[i] + 0.1f * d; v[i] = 0.999f * v[i] + 0.001f * d * d
                        q[i] -= lr * (m[i] / c1) / (sqrt(v[i] / c2) + 1e-8f)
                    }
                }
                step(w1, g1, m1, v1, 1e-4f); step(b1, gb, mb, vb, 0f); step(w2, g2, m2, v2, 0f)
                mo = 0.9f * mo + 0.1f * go; vo = 0.999f * vo + 0.001f * go * go
                net.b2 -= lr * (mo / c1) / (sqrt(vo / c2) + 1e-8f)
                p += size
            }
        }
        return net
    }
}

/**
 * Learns the wake words of this house on this device: from guided recordings, from synthetic voices, and from daily use.
 * Only sound features are kept, encrypted; recordings are thrown away at once.
 */
class WakeTrainer(private val dir: File, private val models: Models) {
    /** u = recorded by the user, a = heard in daily use, t = synthetic voice, n = wrong alarm */
    class Sample(val kind: Char, val x: ByteArray)

    /** Everything about one word. Change it only while holding the trainer's lock. */
    class Word(val name: String) {
        val samples = ArrayList<Sample>()
        /** How the recognizer spells the word when the people here say it. */
        val spellings = HashMap<String, Int>()
        var net: WakeNet? = null
        var threshold = 0.5f
        var recall = 0f
        var falsePerHour = 0f
        var trained = 0L
        /** Samples that came since the last training. */
        var fresh = 0
        /** Removed by the user; nothing is written back. */
        var gone = false
        /** Counts by kind, readable from any thread. */
        @Volatile var counts: Map<Char, Int> = emptyMap(); private set
        fun count(k: Char) = counts[k] ?: 0
        fun recount() { counts = samples.groupingBy { it.kind }.eachCount() }
    }

    /** What the microphone thread needs, without waiting for anybody. */
    class Ready(val net: WakeNet, val threshold: Float, val own: Int)

    data class State(val word: String = "", val step: String = "", val progress: Float = 0f)
    val state = MutableStateFlow(State())
    /** Changes whenever something was learned; the settings redraw. */
    val version = MutableStateFlow(0)

    private val words = HashMap<String, Word>()
    @Volatile private var ready: Map<String, Ready> = emptyMap()
    private val ambient = ArrayList<ByteArray>()
    private val rnd = Random()
    @Volatile private var lastSave = 0L
    private val dirty = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val negatives: ByteArray by lazy { runCatching { File(models.wakeDir, "negatives.bin").readBytes() }.getOrDefault(ByteArray(0)) }
    private val negStarts: IntArray by lazy { generic() }

    init { dir.mkdirs() }

    /** Loads on first use; call it off the main thread the first time. */
    @Synchronized fun word(name: String): Word = words.getOrPut(name) { load(name).also { publish(it) } }

    /** For the microphone thread: never blocks. */
    fun net(name: String): Ready? = ready[name]

    private fun publish(w: Word) {
        val n = w.net
        ready = if (n == null || w.gone) ready - w.name else ready + (w.name to Ready(n, w.threshold, w.count('u') + w.count('a') * 4))
    }

    // ---- features ----

    private fun pack(x: FloatArray) = ByteArray(x.size) { (x[it] * SCALE).toInt().coerceIn(-127, 127).toByte() }

    /** The window that ends at frame [end] (exclusive). */
    private fun window(e: List<FloatArray>, end: Int): ByteArray? {
        if (end < FRAMES || end > e.size) return null
        val x = FloatArray(WakeNet.SIZE)
        for (f in 0 until FRAMES) System.arraycopy(e[end - FRAMES + f], 0, x, f * EMB, EMB)
        return pack(x)
    }

    private fun features(sound: FloatArray, ww: WakeWord): List<FloatArray> {
        ww.reset()
        val out = ArrayList<FloatArray>()
        val frame = ShortArray(WakeWord.FRAME)
        var p = 0
        while (p + WakeWord.FRAME <= sound.size) {
            for (i in frame.indices) frame[i] = (sound[p + i].coerceIn(-1f, 1f) * 32767).toInt().toShort()
            ww.feed(frame)
            out.add(ww.last())
            p += WakeWord.FRAME
        }
        return out
    }

    /** One spoken word: cut out, put into several rooms, distances and noises, and all windows around its end. No lock needed. */
    private fun windows(sound: FloatArray, copies: Int, ww: WakeWord): List<ByteArray> {
        val cut = trim(sound) ?: return emptyList()
        val r = Random(rnd.nextLong())
        val out = ArrayList<ByteArray>()
        for (k in 0 until copies) {
            val lead = RATE * 3 / 2 + r.nextInt(RATE / 2)
            val y = FloatArray(lead + cut.size + RATE * 3 / 4)
            System.arraycopy(cut, 0, y, lead, cut.size)
            val end = (lead + cut.size) / WakeWord.FRAME
            val e = features(if (k == 0) y else Rooms.vary(y, lead, cut.size, k, r), ww)
            for (d in 0..4) window(e, end + 1 + d)?.let(out::add)
        }
        return out
    }

    /** Must hold the lock. */
    private fun add(w: Word, kind: Char, list: List<ByteArray>, weight: Int = 1) {
        for (x in list) { w.samples.add(Sample(kind, x)); w.fresh += weight }
        for ((k, most) in listOf('u' to 4000, 'a' to 1500, 't' to 2500, 'n' to 800)) {
            val own = w.samples.filter { it.kind == k }
            if (own.size > most) w.samples.removeAll(own.take(own.size - most).toSet())
        }
        w.recount()
    }

    // ---- sources ----

    /** A guided recording. Returns false when nothing was said. */
    fun record(name: String, sound: FloatArray, heard: String): Boolean {
        if (trim(sound) == null) return false
        val ww = WakeWord(models.wakeDir)
        val got = try { windows(sound, 8, ww) } finally { ww.close() }
        if (got.isEmpty()) return false
        val w = word(name)
        synchronized(this) { add(w, 'u', got); spell(w, heard) }
        save(w)
        version.value++
        return true
    }

    /** Learns how the recognizer writes the word here; anything that is an ordinary short word is left out. */
    private fun spell(w: Word, heard: String) {
        val last = w.name.substringAfterLast(' ')
        for (t in heard.lowercase().split(Regex("[^\\p{L}]+"))) {
            if (t.length < 4 || t in COMMON || t == last) continue
            if (TextTools.distance(t, last) <= max(2, last.length * 2 / 3)) w.spellings[t] = (w.spellings[t] ?: 0) + 1
        }
    }

    /** Daily use: the features of the last seconds when somebody woke the device and then really said something. */
    fun confirmed(name: String, recent: List<FloatArray>) {
        if (!Prefs.wakeLearn) return
        val n = net(name)?.net ?: return
        // Where exactly the word ended is what the present network says; it has to be reasonably sure.
        val best = (FRAMES..recent.size).map { it to n.score(unpackWindow(recent, it)) }.maxByOrNull { it.second } ?: return
        if (best.second < 0.35f) return
        val got = (-1..1).mapNotNull { window(recent, best.first + it) }
        val w = word(name)
        synchronized(this) { add(w, 'a', got) }
        saveSoon(w)
    }

    /** It woke up for nothing. */
    fun wrong(name: String, recent: List<FloatArray>) {
        if (!Prefs.wakeLearn) return
        val n = net(name)?.net ?: return
        val got = (FRAMES..recent.size).map { it to n.score(unpackWindow(recent, it)) }.filter { it.second > 0.3f }.sortedByDescending { it.second }.take(4)
            .mapNotNull { window(recent, it.first) }
        if (got.isEmpty()) return
        val w = word(name)
        synchronized(this) { add(w, 'n', got, 2) }
        saveSoon(w)
    }

    /** Now and then a window of the room in which nobody meant us. Quick: the microphone thread calls it. */
    fun room(recent: List<FloatArray>) {
        if (!Prefs.wakeLearn || recent.size < FRAMES) return
        val x = window(recent, recent.size) ?: return
        synchronized(ambient) { if (ambient.size < MOST_ROOM) ambient.add(x) else ambient[rnd.nextInt(ambient.size)] = x }
    }

    private fun unpackWindow(e: List<FloatArray>, end: Int): FloatArray {
        val x = FloatArray(WakeNet.SIZE)
        for (f in 0 until FRAMES) System.arraycopy(e[end - FRAMES + f], 0, x, f * EMB, EMB)
        return x
    }

    // ---- training ----

    /** [say] speaks a text with a voice (index, speed, language) and returns sound at 16 kHz, or null. */
    fun train(name: String, say: ((String, Int, Float, String) -> FloatArray?)?, stop: () -> Boolean = { false }): Boolean {
        val w = word(name)
        val t0 = System.currentTimeMillis()
        try {
            if (say != null && w.count('t') < 900) synthetic(w, say, stop)
            val all = synchronized(this) { w.samples.toList() }
            val pos = all.filter { it.kind != 'n' }
            if (pos.size < 60 || negStarts.isEmpty()) return false
            // Every fifth own recording is kept aside to measure, whole recordings only.
            val own = pos.filter { it.kind == 'u' || it.kind == 'a' }
            val test = own.filterIndexed { i, _ -> i / PER_RECORD % 5 == 4 }.ifEmpty { pos.filterIndexed { i, _ -> i / 15 % 6 == 5 } }
            val testSet = test.toHashSet()
            // The own voice counts more than synthetic ones.
            val train = ArrayList<ByteArray>()
            for (s in pos) if (s !in testSet) { train.add(s.x); if (s.kind != 't') { train.add(s.x); train.add(s.x) } }
            val wrong = all.filter { it.kind == 'n' }.map { it.x }
            val extra = synchronized(ambient) { ambient.toList() } + wrong + wrong + wrong
            val held = IntArray(negStarts.size / 6) { negStarts[negStarts.size - negStarts.size / 6 + it] }
            val rows = Negatives(negatives, negStarts.copyOf(negStarts.size - held.size), extra)
            state.value = State(name, "Lernt", 0f)
            val net = WakeLearn.fit(Packed(train), rows, stop = { stop() || w.gone }) { state.value = State(name, "Lernt", it) } ?: return false
            // The threshold that keeps strangers' speech quiet, and what then is still heard.
            val buf = FloatArray(WakeNet.SIZE)
            val heldRows = Negatives(negatives, held, emptyList())
            val scores = FloatArray(heldRows.count) { heldRows.row(it, buf); net.score(buf) }
            val hours = heldRows.count * 0.08f / 3600
            fun alarms(th: Float): Float { var c = 0; var on = false; for (s in scores) { if (s > th) { if (!on) c++; on = true } else on = false }; return c / max(0.01f, hours) }
            var th = 0.4f
            while (th < 0.95f && alarms(th) > 40f) th += 0.05f // candidates per hour of speech without a pause; the text has the last word
            val groups = test.chunked(5)
            val heard = groups.count { g -> g.any { s -> unpack(s.x, buf); net.score(buf) > th } }
            synchronized(this) {
                if (w.gone) return false
                w.net = net; w.threshold = th; w.falsePerHour = alarms(th); w.recall = heard.toFloat() / max(1, groups.size); w.trained = System.currentTimeMillis(); w.fresh = 0
                publish(w)
            }
            save(w)
            Hub.note("Aktivierungswort $name: ${pos.size} Proben, ${"%.0f".format(w.recall * 100)} % erkannt, ${"%.0f".format((System.currentTimeMillis() - t0) / 1000f)} s")
            return true
        } catch (e: Throwable) {
            Hub.note("Training $name: $e")
            return false
        } finally { state.value = State(); version.value++ }
    }

    private fun synthetic(w: Word, say: (String, Int, Float, String) -> FloatArray?, stop: () -> Boolean) {
        val shown = w.name.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
        val langs = listOf(Lang.code, if (Lang.code == "en") "de" else "en")
        val ww = WakeWord(models.wakeDir)
        state.value = State(w.name, "Übt mit künstlichen Stimmen", 0f)
        try {
            var done = 0
            val jobs = ArrayList<Triple<String, Int, String>>()
            for (v in 0..9) { jobs.add(Triple("$shown.", v, langs[0])); jobs.add(Triple("$shown!", v, langs[0])); jobs.add(Triple("Hey $shown.", v, langs[0])); if (v % 2 == 0) jobs.add(Triple("$shown.", v, langs[1])) }
            for ((text, v, lang) in jobs.shuffled(rnd)) {
                if (stop() || w.gone) return
                val speed = floatArrayOf(0.85f, 1f, 1.15f)[done % 3]
                say(text, v, speed, lang)?.let { s -> val got = windows(s, 4, ww); synchronized(this) { add(w, 't', got) } }
                done++
                state.value = State(w.name, "Übt mit künstlichen Stimmen", done.toFloat() / jobs.size)
            }
            save(w)
        } finally { ww.close() }
    }

    /** Ends a training of this word, too: it notices and keeps nothing. */
    @Synchronized fun forget(name: String) {
        words.remove(name)?.gone = true
        ready = ready - name
        file(name).delete()
        version.value++
    }

    // ---- negatives ----

    /** Asset: windows may start anywhere inside one recording. First its lengths, then the frames. */
    private fun generic(): IntArray {
        if (negatives.size < 8) return IntArray(0)
        val b = ByteBuffer.wrap(negatives).order(ByteOrder.LITTLE_ENDIAN)
        val parts = b.int
        val lens = IntArray(parts) { b.int }
        var at = 4 + 4 * parts
        val out = ArrayList<Int>()
        for (l in lens) { for (f in 0..l - FRAMES) out.add(at + f * EMB); at += l * EMB }
        return out.toIntArray()
    }

    private class Negatives(val all: ByteArray, val starts: IntArray, val extra: List<ByteArray>) : WakeLearn.Rows {
        override val count = starts.size + extra.size
        override fun row(i: Int, into: FloatArray) {
            if (i < starts.size) { val o = starts[i]; for (k in 0 until WakeNet.SIZE) into[k] = all[o + k] / SCALE }
            else unpack(extra[i - starts.size], into)
        }
    }

    private class Packed(val list: List<ByteArray>) : WakeLearn.Rows {
        override val count = list.size
        override fun row(i: Int, into: FloatArray) = unpack(list[i], into)
    }

    // ---- storage ----

    private fun file(name: String) = File(dir, name.replace(Regex("[^a-z0-9äöüß]+"), "-") + ".bin")

    /** Daily use writes at most once a minute; what came in between follows later. */
    private fun saveSoon(w: Word) {
        if (System.currentTimeMillis() - lastSave > 60_000) { save(w); return }
        if (dirty.add(w.name)) Hub.scope.launch(kotlinx.coroutines.Dispatchers.IO) { delay(60_000); if (dirty.remove(w.name)) save(w) }
    }

    /** Copies under the lock, writes outside of it. */
    private fun save(w: Word) {
        lastSave = System.currentTimeMillis()
        runCatching {
            val bytes = ByteArrayOutputStream()
            synchronized(this) {
                if (w.gone) return
                DataOutputStream(bytes).use { d ->
                    d.writeInt(1); d.writeUTF(w.name); d.writeFloat(w.threshold); d.writeFloat(w.recall); d.writeFloat(w.falsePerHour); d.writeLong(w.trained); d.writeInt(w.fresh)
                    d.writeInt(w.spellings.size); w.spellings.forEach { (k, v) -> d.writeUTF(k); d.writeInt(v) }
                    d.writeBoolean(w.net != null); w.net?.write(d)
                    d.writeInt(w.samples.size); w.samples.forEach { d.writeByte(it.kind.code); d.write(it.x) }
                }
            }
            val sealed = Vault.sealBytes(bytes.toByteArray())
            synchronized(file(w.name).path.intern()) {
                if (w.gone) return
                val f = file(w.name); val tmp = File(f.path + ".tmp")
                tmp.writeBytes(sealed); tmp.renameTo(f)
            }
        }.onFailure { Hub.note("Training speichern: $it") }
    }

    private fun load(name: String): Word {
        val w = Word(name)
        val f = file(name)
        if (f.exists()) runCatching {
            DataInputStream(ByteArrayInputStream(Vault.openBytes(f.readBytes()))).use { d ->
                require(d.readInt() == 1 && d.readUTF() == name)
                w.threshold = d.readFloat(); w.recall = d.readFloat(); w.falsePerHour = d.readFloat(); w.trained = d.readLong(); w.fresh = d.readInt()
                repeat(d.readInt()) { w.spellings[d.readUTF()] = d.readInt() }
                if (d.readBoolean()) w.net = WakeNet.read(d)
                repeat(d.readInt()) { val k = d.readByte().toInt().toChar(); w.samples.add(Sample(k, ByteArray(WakeNet.SIZE).also { x -> d.readFully(x) })) }
            }
        }.onFailure {
            // Never overwrite what could not be read; it may be readable again later (key store, memory).
            val aside = File(f.path + ".unreadable-" + System.currentTimeMillis())
            f.renameTo(aside)
            Hub.note("Training $name nicht lesbar, beiseitegelegt: $it")
            return Word(name).also { x -> x.recount() }
        }
        w.recount()
        return w
    }

    companion object {
        const val FRAMES = 16
        const val EMB = 96
        /** Windows of one recording: 8 rooms, 5 positions. */
        private const val PER_RECORD = 40
        private const val MOST_ROOM = 3000
        const val SCALE = 127f / 58f
        private val COMMON = setOf("jetzt", "bitte", "dann", "also", "aber", "oder", "nicht", "noch", "mach", "heute", "immer", "hallo", "kann", "dass", "eine", "einen", "mein", "dein", "this", "that", "what", "please", "with", "then", "your")

        fun unpack(b: ByteArray, into: FloatArray) { for (i in b.indices) into[i] = b[i] / SCALE }

        /** Cuts silence off; null when nothing was said or it was far too long for a word. */
        fun trim(x: FloatArray): FloatArray? {
            val w = RATE / 100
            val peak = (0 until x.size / w).map { i -> var m = 0f; for (k in i * w until (i + 1) * w) m = max(m, kotlin.math.abs(x[k])); m }
            val top = peak.maxOrNull() ?: return null
            if (top < 0.008f) return null
            val floor = peak.sorted()[peak.size / 5]
            val th = max(top * 0.08f, min(top * 0.5f, floor * 2.5f))
            val a = peak.indexOfFirst { it > th }; val b = peak.indexOfLast { it > th }
            val len = (b - a + 1) * w
            if (len < RATE / 5 || len > RATE * 2) return null
            val from = max(0, a * w - RATE / 25); val to = min(x.size, (b + 1) * w + RATE / 25)
            val g = 0.5f / top
            return FloatArray(to - from) { x[from + it] * g }
        }
    }
}

/** Rooms, distances and noises, computed. */
object Rooms {
    fun vary(y: FloatArray, at: Int, len: Int, k: Int, r: Random): FloatArray {
        var out = y
        if (k % 4 != 1) out = echo(y, 0.15f + r.nextFloat() * 0.35f, 0.35f + r.nextFloat() * 0.9f, r)
        var power = 0f
        for (i in at until min(out.size, at + len)) power += out[i] * out[i]
        val rms = sqrt(power / max(1, len))
        val noise = rms * Math.pow(10.0, -(floatArrayOf(26f, 18f, 12f, 8f)[k % 4] + r.nextFloat() * 4) / 20.0).toFloat()
        // Pink-ish noise, as of fans and streets.
        var b0 = 0f; var b1 = 0f
        val o = FloatArray(out.size)
        var top = 1e-6f
        for (i in out.indices) {
            val w = r.nextGaussian().toFloat()
            b0 = 0.98f * b0 + 0.2f * w; b1 = 0.8f * b1 + 0.5f * w
            o[i] = out[i] + noise * 0.75f * (b0 * 0.7f + b1 * 0.5f + w * 0.3f)
            top = max(top, kotlin.math.abs(o[i]))
        }
        val g = Math.pow(10.0, -0.15 - r.nextFloat() * 1.8).toFloat() / top
        for (i in o.indices) o[i] *= g
        return o
    }

    /** Early reflections and a fading tail; sparse, so it is quick. */
    private fun echo(x: FloatArray, seconds: Float, wet: Float, r: Random): FloatArray {
        val n = (seconds * RATE).toInt()
        val taps = IntArray(90) { 80 + (n * Math.pow(r.nextDouble(), 1.5)).toInt() }
        val gains = FloatArray(90) { wet * 0.28f * exp(-5f * taps[it] / n) * (if (r.nextBoolean()) 1 else -1) }
        val out = x.copyOf()
        for (t in taps.indices) { val d = taps[t]; val g = gains[t]; for (i in d until x.size) out[i] += g * x[i - d] }
        return out
    }
}

/** Not used for decisions, only to show how sure a number of samples makes us. */
fun quality(samples: Int): Float = (ln(1f + samples / 40f) / ln(1f + 60f)).coerceIn(0f, 1f)
