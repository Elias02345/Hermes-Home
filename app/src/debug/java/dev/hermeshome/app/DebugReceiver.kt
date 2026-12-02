package dev.hermeshome.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.k2fsa.sherpa.onnx.WaveReader
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Speaker
import dev.hermeshome.app.net.HermesClient
import dev.hermeshome.app.net.HomeAssistant
import dev.hermeshome.app.voice.RATE
import dev.hermeshome.app.voice.Speech
import dev.hermeshome.app.voice.VoiceService
import java.io.File
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

/** Debug builds only. adb shell am broadcast -n dev.hermeshome.app.debug/dev.hermeshome.app.DebugReceiver --es say "..." */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext as App
        val vs = VoiceService.instance
        i.getStringExtra("pair")?.let { code ->
            Prefs.hermesUrl = i.getStringExtra("url")!!; Prefs.deviceName = "Emulator"; Prefs.room = "Testraum"
            HermesClient.connect(code) { Hub.note("Kopplung: ${it ?: "ok"}") }
        }
        i.getStringExtra("ha")?.let { Prefs.haUrl = it; Prefs.haToken = i.getStringExtra("token") ?: "x"; HomeAssistant.connect() }
        if (i.hasExtra("setup")) Prefs.setupDone = i.getBooleanExtra("setup", true)
        if (i.hasExtra("ambient")) { Prefs.ambientAfterSec = i.getIntExtra("ambient", 60) }
        if (i.hasExtra("black")) { Prefs.blackAfterMin = i.getIntExtra("black", 30) }
        if (i.hasExtra("follow")) { Prefs.followUpSec = i.getIntExtra("follow", 8) }
        i.getStringExtra("text")?.let { vs?.assistant?.handle(it, if (i.getBooleanExtra("sure", true)) Speaker("test", "Anna", "sure", 1f, 0xFFFF7AA8) else Speaker.GUEST) }
        i.getStringExtra("train")?.let { w -> vs?.train(w) }
        i.getStringExtra("rec")?.let { f -> thread { vs?.engine?.let { e -> val x = read(File(app.getExternalFilesDir(null), f)); dev.hermeshome.app.core.Hub.note("rec " + e.trainer.record(i.getStringExtra("word") ?: "computer", x, e.hear(x))) } } }
        i.getStringExtra("wav")?.let { f -> thread { vs?.engine?.inject(read(File(app.getExternalFilesDir(null), f))) } }
        i.getStringExtra("say")?.let { text ->
            thread {
                val s = vs?.speech?.synth
                val (x, rate) = s?.let { it.run(text, i.getIntExtra("voice", 0), 8, 1f, i.getStringExtra("lang") ?: "de") to it.rate }
                    ?: dev.hermeshome.app.net.VoiceServer.tts(text, i.getIntExtra("voice", 0), 1f, 8) ?: return@thread Hub.note("Debug: keine Stimme")
                val y = resample(x, rate)
                vs?.engine?.inject(FloatArray(RATE / 2) + y + FloatArray(RATE * 3 / 2))
            }
        }
        i.getStringExtra("enroll")?.let { name ->
            thread {
                val s = vs?.speech?.synth ?: return@thread
                val m = vs.engine ?: return@thread
                val prints = listOf("Hallo, das ist meine Stimme und ich spreche einen längeren Satz.", "Morgen früh möchte ich um sieben Uhr geweckt werden, bitte.", "Schalte das Licht im Wohnzimmer ein und spiel etwas Musik.")
                    .mapNotNull { m.embed(resample(s.run(it, i.getIntExtra("voice", 0), 8, 1f), s.rate)) }
                app.people.enroll(name, prints); Hub.note("Debug: $name eingelernt")
            }
        }
        if (i.hasExtra("download")) Hub.scope.launch { val ok = app.models.download(listOf("speaker")); Hub.note("Download: $ok ready=${app.models.ready()}"); vs?.modelsChanged() }
        if (i.hasExtra("dump")) android.util.Log.i("HermesHome", "DUMP voice=${Hub.voice.value} link=${Hub.link.value} ha=${Hub.ha.value} screen=${Hub.screen.value} ent=${Hub.entities.value.size} front=${Hub.appInFront.value}")
    }

    private fun read(f: File): FloatArray = WaveReader.readWave(f.path).let { if (it.sampleRate == RATE) it.samples else resample(it.samples, it.sampleRate) }

    private fun resample(x: FloatArray, from: Int): FloatArray {
        val n = (x.size.toLong() * RATE / from).toInt()
        return FloatArray(n) { i -> val p = i.toDouble() * from / RATE; val k = p.toInt().coerceAtMost(x.size - 1); val f = (p - k).toFloat(); x[k] * (1 - f) + x[(k + 1).coerceAtMost(x.size - 1)] * f }
    }

    @Suppress("unused") private val keep: Class<*> = Speech::class.java
}
