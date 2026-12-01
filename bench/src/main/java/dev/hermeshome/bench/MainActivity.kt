package dev.hermeshome.bench

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import android.widget.*
import org.json.JSONObject
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var env: Env
    private lateinit var out: TextView
    private lateinit var scroll: ScrollView
    private var live: LiveTests? = null
    private var busy = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        env = Env(this)
        out = TextView(this).apply { textSize = 13f; setPadding(24, 8, 24, 24); setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(out) }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun row(vararg items: Pair<String, () -> Unit>) = buttons.addView(LinearLayout(this).apply {
            items.forEach { (t, f) ->
                addView(Button(context).apply { text = t; isAllCaps = false; setOnClickListener { f() } }, LinearLayout.LayoutParams(0, -2, 1f))
            }
        })
        row("Alles messen" to { runJobs(Jobs.suite()) }, "Dauerlast 30 min" to { askSoak() }, "Löschen" to { env.clear(); out.text = "" })
        row("Wake-Word 3 m" to { withLive { it.wakeTrials() } }, "Fehlauslöser" to { withLive { it.wakeSoak() } }, "STT vorlesen" to { withLive { it.readSentences() } })
        row("Stimme einlernen" to { askName { n -> withLive { it.enroll(n) } } }, "Stimme testen" to { askName { n -> withLive { it.identify(n) } } })
        row("Schwarz-Test" to { display("black") }, "Panel-Test" to { display("panel") }, "Blur-Overlay" to { overlay() }, "Ladeschalter" to { charge() })
        row("Stopp" to { live?.stop(); Unit })
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true
            addView(buttons); addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        log("Modelle: ${env.models.list()?.sorted()?.joinToString("\n  ", "\n  ") ?: "keine – bench/run.ps1 ausführen"}")
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        handle(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }
    override fun onDestroy() { live?.stop(); super.onDestroy() }

    /** adb shell am start -n dev.hermeshome.bench/.MainActivity --es jobs "device,gen" */
    private fun handle(i: Intent) {
        val jobs = i.getStringExtra("jobs") ?: return
        i.removeExtra("jobs")
        if (i.getBooleanExtra("clear", false)) env.clear()
        runJobs(if (jobs == "all") Jobs.suite() else jobs.split(","))
    }

    fun log(s: String) = runOnUiThread { out.append(s + "\n"); scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) } }

    private fun runJobs(jobs: List<String>) {
        if (busy) return log("läuft bereits")
        busy = true
        Queue(this, env, jobs, ::log) { busy = false; env.append("end", "ok", JSONObject().put("jobs", jobs.size)); log("Fertig.") }.next()
    }

    private fun withLive(f: (LiveTests) -> Unit) {
        if (busy) return log("läuft bereits")
        busy = true
        val l = LiveTests(env, ::log).also { live = it }
        thread {
            try { f(l) } catch (e: Throwable) { log("Fehler: $e") }
            live = null; busy = false
        }
    }

    private fun askName(f: (String) -> Unit) {
        val e = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT; hint = "Name" }
        AlertDialog.Builder(this).setTitle("Wer spricht?").setView(e)
            .setPositiveButton("OK") { _, _ -> e.text.toString().trim().takeIf { it.isNotEmpty() }?.let(f) }.show()
    }

    private fun askSoak() {
        val names = arrayOf("kroko", "canary", "fastconf", "nemotron", "parakeet")
        AlertDialog.Builder(this).setTitle("STT-Modell").setItems(names) { _, w -> runJobs(listOf("soak/30/${names[w]}")) }.show()
    }

    private fun display(mode: String) = startActivity(Intent(this, DisplayActivity::class.java).putExtra("mode", mode))

    private fun overlay() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return log("Erlaubnis „Über anderen Apps anzeigen“ geben, dann erneut tippen.")
        }
        val blur = GlassOverlay.show(applicationContext)
        env.append("overlay", "ok", JSONObject().put("crossWindowBlur", blur))
        log("Overlay 20 s sichtbar, echter Blur laut System: $blur. Jetzt andere App öffnen und prüfen.")
    }

    private fun charge() {
        AlertDialog.Builder(this).setTitle("Ladeschalter testen")
            .setMessage("Gerät muss am Netzteil hängen. Jeder bekannte Schalter wird 6 s umgelegt und danach auf den alten Wert zurückgesetzt. Braucht Root.")
            .setNegativeButton("Abbrechen", null)
            .setPositiveButton("Testen") { _, _ ->
                thread {
                    if (!Root.available()) return@thread log("Kein Root-Zugriff.")
                    val list = Root.listSwitches(); log(list.toString(1))
                    val res = Root.tryChargeSwitches(::log)
                    env.append("charge", "ok", JSONObject().put("list", list).put("tests", res))
                    log("Ladeschalter-Test fertig.")
                }
            }.show()
    }
}
