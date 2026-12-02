package dev.hermeshome.app.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as S
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.hermeshome.app.App
import dev.hermeshome.app.BuildConfig
import dev.hermeshome.app.core.*
import dev.hermeshome.app.device.Charger
import dev.hermeshome.app.device.ControlService
import dev.hermeshome.app.device.NotificationHub
import dev.hermeshome.app.device.Root
import dev.hermeshome.app.net.HermesClient
import dev.hermeshome.app.net.HomeAssistant
import dev.hermeshome.app.net.VoiceServer
import android.net.ConnectivityManager
import dev.hermeshome.app.voice.People
import dev.hermeshome.app.voice.RATE
import dev.hermeshome.app.voice.Rooms
import dev.hermeshome.app.voice.WakeTrainer
import dev.hermeshome.app.voice.Speech
import dev.hermeshome.app.voice.VoiceEngine
import dev.hermeshome.app.voice.VoiceService
import dev.hermeshome.app.voice.Wake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ctxApp @Composable get() = LocalContext.current.applicationContext as App

@Composable
fun Group(title: String, icon: String = "", content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        Row(Modifier.padding(8.dp, 0.dp, 0.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon.isNotEmpty()) { Icon(icon, 18.dp, C.dim); Spacer(Modifier.width(8.dp)) }
            T(title, 15.sp, C.dim, FontWeight.SemiBold)
        }
        Column(Modifier.fillMaxWidth().glass(26.dp).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
    }
}

@Composable
private fun RowSwitch(label: String, on: Boolean, hint: String = "", onChange: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) { T(label, 16.sp); if (hint.isNotEmpty()) T(hint, 13.sp, C.faint) }
    Toggle(on, onChange)
}

@Composable
private fun RowSlider(label: String, value: Float, from: Float, to: Float, show: (Float) -> String, onChange: (Float) -> Unit) = Column {
    Row { T(label, 16.sp, modifier = Modifier.weight(1f)); T(show(value), 15.sp, C.dim) }
    SliderBar((value - from) / (to - from), { onChange(from + it * (to - from)) })
}

@Composable
private fun RowChoice(label: String, options: List<String>, selected: Int, onChange: (Int) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    T(label, 16.sp)
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(Color.White.copy(alpha = 0.10f)).padding(3.dp)) {
        options.forEachIndexed { i, o ->
            Box(Modifier.weight(1f).clip(CircleShape).background(if (i == selected) Color.White.copy(alpha = 0.22f) else Color.Transparent).press { onChange(i) }.padding(vertical = 9.dp), Alignment.Center) {
                T(o, 14.sp, if (i == selected) C.text else C.dim, FontWeight.Medium, lines = 1)
            }
        }
    }
}

@Composable
private fun RowInfo(label: String, value: String, color: Color = C.dim) = Row { T(label, 16.sp, modifier = Modifier.weight(1f)); T(value, 15.sp, color, lines = 2, modifier = Modifier.weight(1f, false)) }

// ---- building blocks shared by setup and settings ----

private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

@Composable
fun PermissionsBlock(onMic: () -> Unit) {
    val c = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onMic() }
    key(tick) {
        val mic = granted(c, Manifest.permission.RECORD_AUDIO)
        val overlay = S.canDrawOverlays(c)
        val control = ControlService.instance != null
        val notif = NotificationHub.instance != null
        LaunchedEffect(mic) { if (mic) onMic() }
        val net = c.getSystemService(ConnectivityManager::class.java).activeNetwork != null
        Check("Netzwerk", net, "Verbinden") { open(c, Intent(S.ACTION_WIFI_SETTINGS)) }
        Check("Mikrofon", mic) { ask.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_CONNECT)) }
        Check("Über anderen Apps anzeigen", overlay) { open(c, Intent(S.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${c.packageName}"))) }
        Check("Gerätesteuerung (Bedienungshilfe)", control) {
            if (!Root.enableControl(c)) {
                result = "Öffnet sich die Seite nicht (manche ROMs stürzen dort ab): unten „per Root erlauben“ tippen oder am PC install.ps1 -Control ausführen."
                open(c, Intent(S.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        Check("Benachrichtigungen und Medien", notif) {
            runCatching { c.startActivity(Intent(S.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(S.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(c, NotificationHub::class.java).flattenToString())) }
                .onFailure { open(c, Intent(S.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
    }
    Pill(if (busy) "Läuft …" else "Alles per Root (Magisk) erlauben", {
        var why = ""
        busy = true; result = "Bitte die Magisk-Anfrage bestätigen."
        scope.launch {
            val r = withContext(Dispatchers.IO) { if (!Root.ask()) { why = Root.denial(); null } else Root.provision(c, true) }
            result = if (r == null) "$why" else if (r.isEmpty()) "Fertig." else tr("Fertig, außer: {0}", r.joinToString())
            busy = false
        }
    }, Modifier.fillMaxWidth(), primary = true, enabled = !busy)
    if (result.isNotEmpty()) T(result, 14.sp, C.dim)
}

private fun open(c: Context, i: Intent) { runCatching { c.startActivity(i) }.onFailure { Hub.note("Einstellungsseite fehlt: ${i.action}") } }

@Composable
private fun Check(label: String, ok: Boolean, action: String = "Erlauben", fix: () -> Unit) = Row(Modifier.fillMaxWidth().press(!ok, fix), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(28.dp).clip(CircleShape).background(if (ok) C.green else Color.White.copy(alpha = 0.14f)), Alignment.Center) { if (ok) Icon("check", 17.dp, Color(0xFF05070D)) }
    Spacer(Modifier.width(14.dp)); T(label, 16.sp, modifier = Modifier.weight(1f)); if (!ok) T(action, 15.sp, C.blue, FontWeight.SemiBold)
}

@Composable
fun ModelsBlock() {
    val m = ctxApp.models
    val p by m.progress.collectAsState()
    val req = m.required(); val ready = m.ready() && !p.running
    fun load(groups: List<String>) { Hub.scope.launch { if (m.download(groups)) VoiceService.instance?.modelsChanged() } }
    RowInfo("Grundmodelle", if (ready) "geladen" else "${m.megabytes(req.filter { !m.has(it) })} MB", if (ready) C.green else C.orange)
    RowInfo("Genaue Erkennung", if (m.has("parakeet")) "geladen" else tr("{0} MB, optional", m.megabytes(listOf("parakeet"))), if (m.has("parakeet")) C.green else C.dim)
    if (p.running) {
        Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f))) { Box(Modifier.fillMaxHeight().fillMaxWidth(if (p.total > 0) p.done.toFloat() / p.total else 0f).clip(CircleShape).background(C.blue)) }
        T(tr("{0} von {1} MB · {2}", p.done / 1_000_000, p.total / 1_000_000, p.file), 13.sp, C.dim, lines = 1)
    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!ready) Pill("Laden", { load(req) }, primary = true)
        if (!m.has("parakeet")) Pill(if (ready) "Genaue Erkennung laden" else "Alles laden", { load(if (ready) listOf("parakeet") else req + "parakeet") })
    }
    p.error?.let { T(tr("Fehler: {0}. Erneut antippen setzt fort.", it), 14.sp, C.red) }
    prefs()
    if (Prefs.blockedLoads().isNotEmpty()) {
        T("Beim Laden abgestürzt und deshalb ausgeschaltet: ${Prefs.blockedLoads().joinToString { mapOf("stt" to "Spracherkennung", "big" to "genaue Erkennung", "tts" to "Stimme")[it] ?: it }}", 14.sp, C.red)
        Pill("Neu versuchen", { Prefs.resetGuards(); VoiceService.instance?.modelsChanged() })
    }
}

@Composable
fun HermesBlock(link: Pair<String, String>?, onUsed: () -> Unit = {}) {
    val p = prefs()
    val state by Hub.link.collectAsState(); val info by Hub.linkInfo.collectAsState()
    var url by remember { mutableStateOf(link?.first?.ifEmpty { null } ?: p.hermesUrl) }
    var code by remember { mutableStateOf(link?.second ?: "") }
    var name by remember { mutableStateOf(p.deviceName.ifEmpty { android.os.Build.MODEL }) }
    var room by remember { mutableStateOf(p.room) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(link) { if (link != null) { if (link.first.isNotEmpty()) url = link.first; code = link.second } }
    RowInfo("Status", when (state) { Link.ONLINE -> "verbunden"; Link.CONNECTING -> "verbindet …"; Link.NONE -> "nicht gekoppelt"; Link.DENIED -> info.ifEmpty { "abgelehnt" }; Link.OFFLINE -> "nicht erreichbar" }, if (state == Link.ONLINE) C.green else C.orange)
    T("In der Weboberfläche des Servers auf „Display hinzufügen“ tippen und den Code scannen oder hier eingeben.", 14.sp, C.dim)
    Field(url, { url = it }, "Serveradresse, z. B. 192.168.1.50:8657 oder wss://…", url = true)
    Field(code, { code = it.uppercase() }, "Code, z. B. ABCD-EFGH", url = true)
    Field(name, { name = it }, "Gerätename")
    Field(room, { room = it }, "Raum, z. B. Küche")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill("Koppeln", {
            p.hermesUrl = url.trim(); p.deviceName = name.trim(); p.room = room.trim(); msg = "Verbinde …"
            HermesClient.connect(code.trim()) { e -> msg = e ?: "Gekoppelt."; if (e == null) onUsed() }
        }, primary = true, enabled = url.isNotBlank() && code.isNotBlank())
        if (p.deviceId.isNotEmpty()) Pill("Neu verbinden", { p.hermesUrl = url.trim(); msg = ""; HermesClient.connect() })
    }
    if (msg.isNotEmpty()) T(msg, 14.sp, C.dim)
    val far by VoiceServer.state.collectAsState()
    RowInfo("Sprachserver", when (far) { Link.ONLINE -> "verbunden"; Link.CONNECTING -> "verbindet …"; Link.NONE -> if (p.voiceServer) "keiner eingerichtet" else "aus"; Link.DENIED -> VoiceServer.info; Link.OFFLINE -> "nicht erreichbar, Gerät übernimmt" }, if (far == Link.ONLINE) C.green else C.dim)
    RowSwitch("Sprachserver nutzen", p.voiceServer, "Erkennung und Stimme im Heimnetz statt auf dem Handy. Wake-Word und Stimmprofile bleiben hier.") { p.voiceServer = it; VoiceServer.connect() }
}

@Composable
fun HomeAssistantBlock() {
    val p = prefs()
    val state by Hub.ha.collectAsState()
    var url by remember { mutableStateOf(p.haUrl) }
    var token by remember { mutableStateOf("") }
    RowInfo("Status", when (state) { Link.ONLINE -> "verbunden"; Link.CONNECTING -> "verbindet …"; Link.NONE -> "nicht eingerichtet"; Link.DENIED -> "Token oder Adresse abgelehnt"; Link.OFFLINE -> "nicht erreichbar" }, if (state == Link.ONLINE) C.green else C.dim)
    Field(url, { url = it }, "http://homeassistant.local:8123", url = true)
    Field(token, { token = it }, if (p.haToken.isEmpty()) "Langlebiges Zugriffstoken" else "Token gespeichert, zum Ändern neu eingeben", secret = true)
    Pill("Verbinden", { p.haUrl = url.trim(); if (token.isNotBlank()) { p.haToken = token.trim(); token = "" }; HomeAssistant.connect() }, primary = true, enabled = url.isNotBlank())
    RowSwitch("Einfache Befehle direkt an Home Assistant", p.haLocalFirst, "Schneller, ohne Hermes") { p.haLocalFirst = it }
}

private const val READ = "Hallo Hermes, ich heiße wie ich heiße und das ist meine Stimme. Heute ist ein guter Tag, um in Ruhe zu sprechen. Schalte bitte das Licht im Wohnzimmer ein und spiel etwas Musik. Morgen früh möchte ich um sieben Uhr geweckt werden. Manchmal spreche ich leise, manchmal etwas lauter, und manchmal stehe ich weiter weg. Wie wird das Wetter am Wochenende, und was steht auf meinem Kalender? Danke, das war es schon fast. Jetzt gehe ich noch einmal durch den Raum und zähle von eins bis zwanzig."

@Composable
fun PeopleBlock() {
    val app = ctxApp
    val p = prefs()
    val people by app.people.list.collectAsState()
    var name by remember { mutableStateOf("") }
    var left by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val level by Hub.level.collectAsState()
    people.forEach { x ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(CircleShape).background(Color(x.color)), Alignment.Center) { T(x.name.take(1).uppercase(), 15.sp, Color(0xFF05070D), FontWeight.Bold) }
            Spacer(Modifier.width(12.dp)); T(x.name, 17.sp, modifier = Modifier.weight(1f)); IconButton("x", { app.people.remove(x.id) }, 38.dp, C.dim)
        }
    }
    if (left > 0) {
        T(tr(READ), 19.sp, C.text)
        Row(verticalAlignment = Alignment.CenterVertically) { Orb(true, false, level, 54.dp); Spacer(Modifier.width(14.dp)); T(tr("Noch {0} s. Lies vor und geh dabei langsam durch den Raum.", left), 15.sp, C.dim) }
    } else {
        fun learn(who: String) {
            val engine = VoiceService.instance?.engine
            if (engine == null || !engine.canEmbed()) { msg = "Zuerst Mikrofon erlauben und Modelle laden."; return }
            msg = ""; left = 45
            scope.launch {
                val buf = ArrayList<FloatArray>()
                engine.record { f -> synchronized(buf) { buf.add(f) }; var m = 0f; for (v in f) m = maxOf(m, kotlin.math.abs(v)); Hub.level.value = minOf(1f, m * 2.5f) }
                try { while (left > 0) { delay(1000); left--; Hub.poke() } } finally { engine.stopRecord(); Hub.level.value = 0f }
                msg = "Wird gelernt …"
                msg = withContext(Dispatchers.Default) {
                    val all = synchronized(buf) { buf.flatMap { it.asIterable() }.toFloatArray() }
                    val voiced = VoiceEngine.voicedOnly(all)
                    // Two seconds each, half overlapping: more and more different samples from the same reading.
                    val parts = (0..voiced.size - RATE * 2 step RATE).map { voiced.copyOfRange(it, it + RATE * 2) }
                    if (parts.size < 10) tr("Zu wenig Sprache gehört ({0} s). Bitte näher und lauter wiederholen.", voiced.size / RATE)
                    else {
                        val prints = parts.mapNotNull { engine.embed(it) }
                        if (prints.size < 10) return@withContext "Die Stimmerkennung hat nicht geantwortet. Bitte wiederholen."
                        // Drop pieces that do not sound like the rest (noise, other people).
                        val mean = FloatArray(prints[0].size) { i -> prints.sumOf { it[i].toDouble() }.toFloat() / prints.size }
                        val good = prints.sortedByDescending { People.cosine(it, mean) }.take(maxOf(8, prints.size * 4 / 5))
                        // The same voice from across the room and quietly: measured, that is where it was missed.
                        val rnd = java.util.Random()
                        val far = parts.filterIndexed { i, _ -> i % 3 != 2 }.mapNotNull { engine.embed(Rooms.vary(it, 0, it.size, 4 + rnd.nextInt(8), rnd)) }.filter { People.cosine(it, mean) > 0.35f }
                        app.people.enroll(who, good + far)
                        val n = app.people.list.value.firstOrNull { it.name.equals(who, true) }?.all?.size ?: 0
                        tr("{0} ist eingelernt ({1} Proben). Mehr Durchgänge machen es sicherer.", who, n)
                    }
                }
                name = ""
            }
        }
        people.forEach { x ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(tr("{0}: {1} Proben, {2} aus dem Alltag", x.name, x.prints.size, x.auto.size), 14.sp, C.dim, modifier = Modifier.weight(1f))
                Pill("Weiter lernen", { learn(x.name) })
            }
        }
        RowSwitch("Stimmen passen sich an", p.voiceLearn, "Sehr sichere Erkennungen im Alltag verbessern das Profil. Alles bleibt hier.") { p.voiceLearn = it }
        T("Die Stimme bleibt verschlüsselt auf diesem Gerät. Aufnahmen werden nicht gespeichert.", 14.sp, C.dim)
        Field(name, { name = it }, "Name")
        Pill("Stimme einlernen (45 s)", { learn(name.trim()) }, primary = true, enabled = name.isNotBlank())
    }
    if (msg.isNotEmpty()) T(msg, 14.sp, C.dim)
}

private val HOW = listOf("Sprich normal, etwa einen Meter entfernt.", "Sprich leise.", "Geh einen Schritt zurück und sprich normal.", "Sprich schnell, so wie im Alltag.", "Dreh den Kopf weg oder geh ans andere Ende des Raums.", "Sprich laut und deutlich.")

@Composable
fun WakeTrainBlock() {
    val p = prefs()
    val engine = VoiceService.instance?.engine
    val scope = rememberCoroutineScope()
    val level by Hub.level.collectAsState()
    var word by remember { mutableStateOf("") }
    var n by remember { mutableIntStateOf(0) }
    var listen by remember { mutableStateOf(false) }
    var missed by remember { mutableIntStateOf(0) }
    if (engine == null) { T("Zuerst Mikrofon erlauben und Modelle laden.", 14.sp, C.dim); return }
    val trainer = engine.trainer
    val st by trainer.state.collectAsState()
    val ver by trainer.version.collectAsState()
    T("Je mehr Proben, desto sicherer. Das Gerät lernt auch im Alltag und mit künstlichen Stimmen dazu. Gespeichert werden nur Klangmerkmale, verschlüsselt, nie Aufnahmen.", 14.sp, C.dim)
    if (word.isNotEmpty()) {
        val rounds = HOW.size * 5
        Row(verticalAlignment = Alignment.CenterVertically) {
            Orb(listen, false, level, 64.dp); Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                T(if (listen) word.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) } else "…", 30.sp, C.text, FontWeight.SemiBold)
                T(HOW[(n / 5).coerceAtMost(HOW.lastIndex)], 15.sp, C.dim)
                T(tr("{0} von {1}", n, rounds) + if (missed > 0) "  ·  " + tr("{0} nicht gehört", missed) else "", 13.sp, C.faint)
            }
            Pill("Beenden", { word = "" })
        }
    } else (p.wakeWords.split(',').map { it.trim() }.filter { it.isNotEmpty() }).forEach { w ->
        // The first look reads an encrypted file; not on the main thread.
        val x = produceState<WakeTrainer.Word?>(null, ver, w) { value = withContext(Dispatchers.IO) { trainer.word(w) } }.value ?: return@forEach
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(w.replaceFirstChar(Char::uppercase), 17.sp, C.text, FontWeight.SemiBold)
                T(if (st.word == w) tr(st.step) + "  ${(st.progress * 100).toInt()} %"
                  else if (x.counts.isEmpty()) tr("noch nicht trainiert")
                  else tr("{0} Proben von dir, {1} aus dem Alltag, {2} künstlich", x.count('u') / 40, x.count('a') / 3, x.count('t') / 20) + if (x.net != null) "  ·  " + tr("{0} % erkannt", (x.recall * 100).toInt()) else "", 13.sp, if (st.word == w) C.blue else C.dim)
            }
            if (st.word != w) {
                Pill("Aufnehmen", {
                    word = w; n = 0; missed = 0
                    scope.launch {
                        val buf = ArrayList<FloatArray>()
                        var take = false
                        engine.record { f -> if (take) synchronized(buf) { buf.add(f) }; var m = 0f; for (v in f) m = maxOf(m, kotlin.math.abs(v)); Hub.level.value = minOf(1f, m * 2.5f) }
                        val work = kotlinx.coroutines.channels.Channel<FloatArray>(kotlinx.coroutines.channels.Channel.UNLIMITED)
                        val worker = launch(Dispatchers.Default) { for (s in work) if (!trainer.record(w, s, engine.hear(s))) missed++ }
                        try {
                            while (n < HOW.size * 5 && word == w) {
                                if (n % 5 == 0) delay(1800) // time to read what to do
                                delay(450); listen = true; Hub.poke()
                                synchronized(buf) { buf.clear() }; take = true
                                delay(1900); take = false; listen = false
                                work.send(synchronized(buf) { buf.flatMap { it.asIterable() }.toFloatArray() })
                                n++
                            }
                        } finally { engine.stopRecord(); Hub.level.value = 0f; listen = false; work.close() }
                        val stopped = word != w
                        word = ""
                        worker.join()
                        if (!stopped || n >= 5) VoiceService.instance?.train(w)
                    }
                }, primary = x.count('u') < 400)
                if (x.counts.isNotEmpty()) { Spacer(Modifier.width(8.dp)); Pill("Lernen", { VoiceService.instance?.train(w) }); Spacer(Modifier.width(8.dp)); IconButton("x", { trainer.forget(w) }, 38.dp, C.dim) }
            }
        }
    }
    RowSwitch("Lernt im Alltag weiter", p.wakeLearn, "Echte Rufe und Fehlalarme verbessern die Erkennung, nachts und am Ladegerät.") { p.wakeLearn = it }
}

@Composable
fun LanguageBlock() {
    val p = prefs(); val c = LocalContext.current
    val codes = Lang.all.keys.toList()
    RowChoice("Sprache", Lang.all.values.toList(), codes.indexOf(Lang.code)) {
        p.language = codes[it]; Lang.load(c); VoiceService.instance?.modelsChanged()
    }
    T("Für Anzeige, Spracherkennung und Stimme. Danach unter „Sprachmodelle“ das passende Modell laden.", 13.sp, C.faint)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WakeBlock() {
    val p = prefs()
    val on = p.wakeWords.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    var own by remember { mutableStateOf("") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (Wake.presets + on.filter { it !in Wake.presets }).forEach { w ->
            val sel = w in on
            Box(Modifier.clip(CircleShape).background(if (sel) C.blue else Color.White.copy(alpha = 0.10f)).press { val n = if (sel) on - w else on + w; if (n.isNotEmpty()) p.wakeWords = n.joinToString(",") }.padding(16.dp, 9.dp)) {
                T(w.replaceFirstChar(Char::uppercase), 15.sp, if (sel) Color(0xFF05070D) else C.text, FontWeight.Medium)
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Field(own, { own = it }, "Eigenes Wort", Modifier.weight(1f))
        Spacer(Modifier.width(10.dp))
        Pill("Hinzufügen", { val w = own.trim().lowercase().filter { it.isLetter() || it == ' ' }; if (w.length >= 3) { p.wakeWords = (on + w).distinct().joinToString(","); own = "" } }, enabled = own.trim().length >= 3)
    }
    RowSwitch("Name allein genügt", p.wakeBare, "Am Satzanfang, ohne „Hey“: „Computer, Licht an“") { p.wakeBare = it }
}

@Composable
private fun PlaceBlock() {
    val p = prefs()
    val keys = listOf("auto", "device", "server"); val names = listOf("Auto", "Gerät", "Server")
    RowChoice("Spracherkennung", names, keys.indexOf(p.placeStt)) { p.placeStt = keys[it] }
    RowChoice("Stimme", names, keys.indexOf(p.placeTts)) { p.placeTts = keys[it] }
    RowChoice("Wer spricht", names, keys.indexOf(p.placeSpeaker)) { p.placeSpeaker = keys[it] }
    T("Auto nimmt, was schneller ist. Wake-Word und Wiedergabe laufen immer auf dem Gerät.", 13.sp, C.faint)
}

// ---- setup ----

@Composable
fun Setup(link: Pair<String, String>?, onDone: () -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    val c = LocalContext.current
    val app = ctxApp
    val titles = listOf("Willkommen", "Hermes", "Sprachmodelle", "Home Assistant", "Stimmen", "Aktivierungswort")
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).widthIn(max = 640.dp).verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) { Orb(false, false, 0f, 72.dp); Spacer(Modifier.width(16.dp)); T(titles[step], 34.sp, C.text, FontWeight.Bold) }
            Spacer(Modifier.height(20.dp))
            when (step) {
                0 -> { Group("Sprache") { LanguageBlock() }; Group("Aktivierungswort") { WakeBlock() }; T("Dieses Gerät wird zum Sprachassistenten. Dafür braucht die App ein paar Rechte.", 17.sp, C.dim); Spacer(Modifier.height(16.dp)); Group("Rechte") { PermissionsBlock { VoiceService.start(c) } } }
                2 -> { T(if (VoiceServer.state.collectAsState().value == Link.ONLINE) "Der Sprachserver übernimmt Erkennung und Stimme. Hier reicht das kleine Modell für das Wake-Word; die übrigen sind der Ersatz, falls er ausfällt." else "Alles läuft auf dem Gerät. Die Modelle werden einmal geladen und geprüft.", 17.sp, C.dim); Spacer(Modifier.height(16.dp)); Group("Modelle") { ModelsBlock() } }
                1 -> Group("Kopplung") { HermesBlock(link) }
                3 -> Group("Optional") { HomeAssistantBlock() }
                4 -> Group("Wer wohnt hier?") { PeopleBlock() }
                else -> { T("Optional: Sprich dein Aktivierungswort ein paar Mal, dann hört das Gerät dich auch leise und von weiter weg. Ohne Aufnahmen lernt es nachts mit künstlichen Stimmen.", 17.sp, C.dim); Spacer(Modifier.height(16.dp)); Group("Aktivierungswort") { WakeTrainBlock() } }
            }
        }
        Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (step > 0) Pill("Zurück", { step-- }) else Spacer(Modifier.width(1.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) { repeat(titles.size) { Box(Modifier.size(8.dp).clip(CircleShape).background(if (it == step) C.text else C.faint)) } }
            val prog by app.models.progress.collectAsState()
            val blocked = step == 2 && !prog.running && !app.models.ready()
            Pill(if (step == titles.lastIndex) "Fertig" else if (blocked) "Später" else "Weiter", { if (step == titles.lastIndex) onDone() else step++ }, primary = true)
        }
    }
}

// ---- settings ----

@Composable
fun Settings(link: Pair<String, String>?, onLinkUsed: () -> Unit, onBack: () -> Unit) {
    val p = prefs()
    val c = LocalContext.current
    LaunchedEffect(Unit) { while (true) { Hub.poke(); delay(20_000) } }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton("back", onBack); Spacer(Modifier.width(14.dp)); T("Einstellungen", 28.sp, C.text, FontWeight.Bold)
        }
        Column(Modifier.weight(1f).widthIn(max = 760.dp).verticalScroll(rememberScrollState()).padding(16.dp, 6.dp)) {
            Group("Hermes", "link") { HermesBlock(link, onLinkUsed) }
            Group("Home Assistant", "home") { HomeAssistantBlock(); FavoritesPicker() }
            Group("Stimmen", "person") {
                PeopleBlock()
                RowSwitch("Gäste dürfen sprechen", p.allowGuests, "Ohne private Daten und nur harmlose Aktionen") { p.allowGuests = it }
                RowSlider("Strenge der Stimmerkennung", p.speakerStrict, 0.4f, 0.75f, { "%.2f".format(it) }) { p.speakerStrict = it }
            }
            Group("Sprache", "wave") { LanguageBlock() }
            Group("Aufgaben", "link") { PlaceBlock() }
            Group("Zuhören", "mic") {
                RowSwitch("Mikrofon", p.micEnabled) { p.micEnabled = it; VoiceService.instance?.engine?.applyAudioSettings() }
                RowSlider("Wake-Word-Schwelle", p.wakeThreshold, 0.2f, 0.9f, { "%.2f".format(it) }) { p.wakeThreshold = it }
                RowSwitch("Wake-Word auch im Text erkennen", p.textWake, "Für alle Wörter außer „Hey Hermes“ nötig") { p.textWake = it }
                WakeBlock()
                WakeTrainBlock()
                RowSlider("Nachfragen ohne Wake-Word", p.followUpSec.toFloat(), 0f, 15f, { if (it < 1) "aus" else "${it.toInt()} s" }) { p.followUpSec = it.toInt() }
                RowSlider("Pause bis zum Satzende", p.endSilenceMs.toFloat(), 400f, 1600f, { "%.1f s".format(it / 1000) }) { p.endSilenceMs = it.toInt() }
                RowChoice("Mikrofonquelle", listOf("Erkennung", "Gespräch", "Roh"), when (p.micSource) { 7 -> 1; 1 -> 2; else -> 0 }) { p.micSource = listOf(6, 7, 1)[it]; VoiceService.instance?.engine?.applyAudioSettings() }
                RowSwitch("Echo und Rauschen unterdrücken", p.echoCancel) { p.echoCancel = it; VoiceService.instance?.engine?.applyAudioSettings() }
                RowSwitch("Genauer zweiter Durchgang", p.bigStt, "Nur wenn das Gerät schnell genug ist; gilt nach Neustart") { p.bigStt = it }
            }
            Group("Sprechen", "wave") {
                RowChoice("Stimme", (1..5).map { "$it" }, p.ttsVoice.takeIf { it < 5 } ?: -1) { p.ttsVoice = it; demo() }
                RowChoice("", (6..10).map { "$it" }, (p.ttsVoice - 5).takeIf { it >= 0 } ?: -1) { p.ttsVoice = it + 5; demo() }
                RowChoice("Qualität", listOf("Auto", "Schnell", "Mittel", "Hoch"), listOf(0, 2, 5, 8).indexOf(p.ttsSteps).coerceAtLeast(0)) { p.ttsSteps = listOf(0, 2, 5, 8)[it]; demo() }
                RowSlider("Tempo", p.ttsSpeed, 0.8f, 1.4f, { "%.2f".format(it) }) { p.ttsSpeed = it }
                RowSlider("Lautstärke der Stimme", p.ttsVolume.toFloat(), 10f, 100f, { "${it.toInt()} %" }) { p.ttsVolume = it.toInt() }
                RowSwitch("Signaltöne", p.chimes) { p.chimes = it }
                RowSwitch("Hinweise und kleine Freuden", p.hints, "Hermes darf von sich aus etwas zeigen, wenn jemand da ist. Nie nachts, nie laut.") { p.hints = it }
                Pill("Probe hören", { demo() })
            }
            Group("Display", "display") {
                RowChoice("Glas", listOf("Schlicht", "Blur", "Liquid"), p.glass) { p.glass = it }
                RowSlider("Klar bis getönt", p.glassClear, 0f, 1f, { if (it > 0.66f) "klar" else if (it < 0.33f) "getönt" else "mittel" }) { p.glassClear = it }
                RowSwitch("Helligkeit automatisch", p.brightness < 0) { p.brightness = if (it) -1f else 0.5f }
                if (p.brightness >= 0) RowSlider("Helligkeit", p.brightness, 0.01f, 1f, { "${(it * 100).toInt()} %" }) { p.brightness = it }
                RowSlider("Abdunkeln nach", p.ambientAfterSec.toFloat(), 15f, 300f, { "${it.toInt()} s" }) { p.ambientAfterSec = it.toInt() }
                RowSlider("Im Dunkeln schwarz nach", p.nightAfterSec.toFloat(), 5f, 120f, { "${it.toInt()} s" }) { p.nightAfterSec = it.toInt() }
                RowSlider("Schwarz nach", p.blackAfterMin.toFloat(), 1f, 120f, { "${it.toInt()} min" }) { p.blackAfterMin = it.toInt() }
                RowSlider("Dunkel unter", p.darkLux, 0f, 30f, { "${it.toInt()} lx (jetzt ${Hub.lux.value.toInt()})" }) { p.darkLux = it }
                RowSwitch("Rote Uhr bei Nacht", p.nightClock) { p.nightClock = it }
                RowSwitch(tr("Panel nach {0} min ganz ausschalten", p.panelOffMin), p.panelOffByRoot, "Braucht Root") { p.panelOffByRoot = it }
                RowChoice("Ausrichtung", listOf("Frei", "Hoch", "Quer"), p.landscapeLock) { p.landscapeLock = it }
                Field(p.weatherPlace, { p.weatherPlace = it }, "Ort für das Wetter (über Open-Meteo)")
            }
            Group("Gerät", "battery") {
                val b = Charger.state
                RowInfo("Akku", "${b.level} %, ${b.temp} °C${if (b.charging) ", " + tr("lädt") else ""}")
                RowSwitch("Ladelimit", p.chargeLimit, if (Charger.info.isEmpty()) tr("Hält {0}–{1} %, braucht Root", p.chargeMin, p.chargeMax) else Charger.info) { p.chargeLimit = it; if (it && !p.rootOk) Hub.scope.launch(Dispatchers.IO) { Root.ask() } }
                RowSlider("Obergrenze", p.chargeMax.toFloat(), 40f, 90f, { "${it.toInt()} %" }) { p.chargeMax = it.toInt(); p.chargeMin = minOf(p.chargeMin, p.chargeMax - 10) }
                RowSwitch("Hermes darf das Gerät bedienen", p.agentControl) { p.agentControl = it }
                Field(p.blockedApps, { p.blockedApps = it }, "Gesperrte Apps (Paketnamen, Komma)", url = true)
                PermissionsBlock { VoiceService.start(c) }
            }
            Group("Modelle", "wave") { ModelsBlock() }
            Group("Protokoll", "sensor") {
                val log by Hub.log.collectAsState()
                T(log.takeLast(40).reversed().joinToString("\n"), 12.sp, C.dim)
                RowInfo("Version", BuildConfig.VERSION_NAME)
            }
            Spacer(Modifier.height(30.dp))
        }
    }
}

private fun demo() { val s: Speech = VoiceService.instance?.speech ?: return; s.stop(); s.say(tr("Hallo, ich bin Hermes. So klinge ich auf diesem Gerät.")) }

@Composable
private fun FavoritesPicker() {
    val p = prefs()
    val all by Hub.entities.collectAsState()
    var open by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    if (all.isEmpty()) return
    Pill(if (open) "Auswahl schließen" else "Kacheln auswählen", { open = !open })
    if (!open) return
    Field(q, { q = it }, "Suchen")
    val sel = p.haFavorites.split(',').filter { it.isNotEmpty() }
    val domains = setOf("light", "switch", "scene", "script", "cover", "climate", "lock", "media_player", "fan", "input_boolean", "button", "sensor", "binary_sensor", "automation", "vacuum")
    all.values.filter { it.domain in domains && (q.isBlank() || it.name.contains(q, true) || it.id.contains(q, true)) }
        .sortedWith(compareBy({ it.id !in sel }, { domains.indexOf(it.domain) }, { it.name })).take(60).forEach { e ->
            Row(Modifier.fillMaxWidth().press { p.haFavorites = (if (e.id in sel) sel - e.id else sel + e.id).joinToString(",") }, verticalAlignment = Alignment.CenterVertically) {
                Icon(entityIcon(e.domain), 20.dp, C.dim); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { T(e.name, 15.sp, lines = 1); T(e.id, 12.sp, C.faint, lines = 1) }
                if (e.id in sel) Icon("check", 20.dp, C.green)
            }
        }
}
