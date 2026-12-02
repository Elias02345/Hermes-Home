package dev.hermeshome.app

import dev.hermeshome.app.voice.People
import dev.hermeshome.app.voice.WakeLearn
import dev.hermeshome.app.voice.WakeNet
import dev.hermeshome.app.voice.WakeTrainer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

class LearnTest {
    private class Rows(val l: List<FloatArray>) : WakeLearn.Rows { override val count = l.size; override fun row(i: Int, into: FloatArray) { l[i].copyInto(into) } }

    @Test fun learnsAPattern() {
        val r = Random(3)
        val key = FloatArray(WakeNet.SIZE) { if (it % 7 == 0) 6f else 0f }
        fun noise(a: Float) = FloatArray(WakeNet.SIZE) { r.nextGaussian().toFloat() * 8 + key[it] * a }
        val net = WakeLearn.fit(Rows(List(300) { noise(1f) }), Rows(List(2500) { noise(0f) }), hidden = 8)!!
        assertTrue(List(100) { net.score(noise(1f)) }.count { it > 0.5f } >= 95)
        assertTrue(List(400) { net.score(noise(0f)) }.count { it > 0.5f } <= 8)
        assertNull(WakeLearn.fit(Rows(List(10) { noise(1f) }), Rows(List(50) { noise(0f) }), stop = { true }))
    }

    /** With exported features (development only): LEARN_DATA=folder. */
    @Test fun realFeatures() {
        val dir = System.getenv("LEARN_DATA")?.let(::File); assumeTrue(dir != null)
        fun rows(f: String) = File(dir, f).readBytes().let { b -> object : WakeLearn.Rows {
            override val count = b.size / WakeNet.SIZE
            override fun row(i: Int, into: FloatArray) { for (k in 0 until WakeNet.SIZE) into[k] = b[i * WakeNet.SIZE + k] / WakeTrainer.SCALE }
        } }
        val neg = File("src/main/assets/wake/negatives.bin").readBytes()
        val bb = ByteBuffer.wrap(neg).order(ByteOrder.LITTLE_ENDIAN); val parts = bb.int; val lens = IntArray(parts) { bb.int }
        var at = 4 + 4 * parts; val st = ArrayList<Int>(); for (l in lens) { for (f in 0..l - 16) st.add(at + f * 96); at += l * 96 }
        val n = object : WakeLearn.Rows { override val count = st.size; override fun row(i: Int, into: FloatArray) { for (k in 0 until WakeNet.SIZE) into[k] = neg[st[i] + k] / WakeTrainer.SCALE } }
        val t = System.nanoTime(); val net = WakeLearn.fit(rows("x_pos.bin"), n)!!
        println("TRAIN ${(System.nanoTime() - t) / 1e9} s on ${st.size} negatives")
        val buf = FloatArray(WakeNet.SIZE)
        val nte = rows("x_nte.bin"); val hours = nte.count * 0.08 / 3600
        val sc = FloatArray(nte.count) { nte.row(it, buf); net.score(buf) }
        val tb = ByteBuffer.wrap(File(dir, "x_test.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val tests = List(tb.int) { val k = tb.int; val c = tb.int; k to List(c) { val x = ByteArray(WakeNet.SIZE); tb.get(x); WakeTrainer.unpack(x, buf); net.score(buf) } }
        for (th in listOf(0.4f, 0.6f, 0.8f, 0.9f)) {
            var fa = 0; var on = false; for (s in sc) { if (s > th) { if (!on) fa++; on = true } else on = false }
            println("TH $th false ${"%.1f".format(fa / hours)}/h " + (0..4).joinToString(" ") { k -> listOf("near", "far", "quiet", "noisy", "running")[k] + " " + tests.filter { it.first == k }.let { l -> 100 * l.count { it.second.windowed(2).any { w -> w.all { s -> s > th } } } / l.size } })
        }
    }

    @Test fun voicesWithManySamples() {
        val r = Random(5)
        fun unit(v: FloatArray) = v.map { it / Math.sqrt(v.sumOf { x -> (x * x).toDouble() }).toFloat() }.toFloatArray()
        fun voice(seed: Long) = Random(seed).let { q -> unit(FloatArray(64) { q.nextGaussian().toFloat() }) }
        fun sample(v: FloatArray, n: Float) = unit(FloatArray(64) { v[it] + r.nextGaussian().toFloat() * n })
        val a = voice(1); val b = voice(2)
        val pa = People.Person("a", "A", 0, List(30) { sample(a, 0.08f) }); val pb = People.Person("b", "B", 0, List(30) { sample(b, 0.08f) })
        repeat(50) { val e = sample(a, 0.1f); assertTrue(People.score(pa, e) > People.score(pb, e) + 0.2f) }
        assertTrue(pa.own > 0.4f)
        assertTrue(People.need(pa, 0.55f) in 0.49f..0.63f)
        assertEquals(0.55f, People.need(People.Person("c", "C", 0, List(4) { sample(a, 0.1f) }), 0.55f), 1e-6f)
        val many = People.spread(pa.prints + pa.prints, 30)
        assertEquals(30, many.size)
    }

    @Test fun cutsAWordOut() {
        val x = FloatArray(32000) { 0.001f }
        for (i in 12000 until 22000) x[i] = if (i / 40 % 2 == 0) 0.3f else -0.3f
        val w = WakeTrainer.trim(x)!!
        assertTrue(w.size in 10000..12500)
        assertNull(WakeTrainer.trim(FloatArray(32000) { 0.001f }))
        assertNull(WakeTrainer.trim(FloatArray(64000) { if (it / 40 % 2 == 0) 0.3f else -0.3f }))
    }
}
