package dev.hermeshome.app.ui

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.hermeshome.app.App
import dev.hermeshome.app.core.*
import dev.hermeshome.app.device.Charger
import dev.hermeshome.app.device.NotificationHub
import dev.hermeshome.app.device.Timers
import dev.hermeshome.app.net.HomeAssistant
import dev.hermeshome.app.net.Net
import dev.hermeshome.app.net.Weather
import dev.hermeshome.app.voice.TextTools
import dev.hermeshome.app.voice.VoiceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun rememberNow(): LocalDateTime {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { now = LocalDateTime.now(); delay(1000L - System.currentTimeMillis() % 1000) } }
    return now
}

private fun hm(t: Long) = SimpleDateFormat("HH:mm", Locale.GERMAN).format(t)

@Composable
fun Dashboard(onSettings: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth > 620.dp && maxWidth > maxHeight
        val small = maxHeight < 430.dp
        if (wide) Row(Modifier.fillMaxSize().padding(24.dp, 16.dp), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            Column(Modifier.weight(0.44f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                Header(if (small) 72 else 100)
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { MediaTile(); BottomBar(onSettings) }
            }
            Column(Modifier.weight(0.56f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) { Tiles(2) }
        } else Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Header(84)
                MediaTile()
                Tiles(2)
                Spacer(Modifier.height(8.dp))
            }
            Box(Modifier.padding(18.dp, 6.dp, 18.dp, 14.dp)) { BottomBar(onSettings) }
        }
    }
}

@Composable
private fun Header(size: Int) {
    val now = rememberNow()
    val w by Weather.now.collectAsState()
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        T(now.format(DateTimeFormatter.ofPattern(if (Lang.code == "de") "EEEE, d. MMMM" else "EEEE, d MMMM", Lang.locale)), 18.sp, C.dim, FontWeight.Medium)
        T(now.format(DateTimeFormatter.ofPattern("HH:mm")), size.sp, C.text, FontWeight.Thin, spacing = (-2).sp)
        w?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(it.kind, 26.dp, C.text); Spacer(Modifier.width(10.dp))
                T("${it.temp}°", 24.sp, C.text, FontWeight.Medium); Spacer(Modifier.width(10.dp))
                T(listOfNotNull(it.text.ifEmpty { null }?.let { x -> tr(x) }, it.high?.let { h -> "↑ $h°" }, it.low?.let { l -> "↓ $l°" }, it.rain?.takeIf { r -> r > 0 }?.let { r -> tr("Regen {0} %", r) }).joinToString("  ·  "), 15.sp, C.dim, lines = 1)
            }
        }
    }
}

@Composable
private fun Tiles(columns: Int) {
    CardTile()
    TimerTile()
    Favorites(columns)
    Notices()
    Hints()
    StatusTile()
}

@Composable
private fun Tile(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().glass().padding(18.dp), content = content)

// ---- agent card ----

@Composable
private fun rememberRemoteImage(url: String): ImageBitmap? {
    var img by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url) {
        img = withContext(Dispatchers.IO) {
            runCatching {
                if (!Net.allowed(url)) return@runCatching null
                Net.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    val b = r.body!!.bytes()
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(b, 0, b.size, o)
                    BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(o.outWidth, o.outHeight) / 1400) })?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    return img
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun CardTile() {
    val c = Hub.card.collectAsState().value ?: return
    LaunchedEffect(c) { while (System.currentTimeMillis() < c.until) delay(1000); if (Hub.card.value === c) Hub.card.value = null }
    Tile {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(c.title.ifEmpty { "Hermes" }, 20.sp, C.text, FontWeight.SemiBold, Modifier.weight(1f), lines = 2)
            IconButton("x", { Hub.card.value = null }, 36.dp, C.dim)
        }
        Spacer(Modifier.height(8.dp))
        if (c.body.isNotEmpty()) T(TextTools.speakable(c.body).ifEmpty { c.body }, 18.sp, C.text)
        c.items.forEachIndexed { i, s ->
            Row(Modifier.padding(vertical = 5.dp)) { T("${i + 1}", 17.sp, C.blue, FontWeight.SemiBold, Modifier.width(30.dp)); T(s, 17.sp, C.text) }
        }
        if (c.kind == "image") {
            val img = rememberRemoteImage(c.url)
            if (img != null) Image(img, null, Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.Fit) else T("Bild wird geladen …", 15.sp, C.faint)
        }
        if (c.kind == "web") AndroidView({ ctx ->
            WebView(ctx).apply { settings.javaScriptEnabled = true; settings.allowFileAccess = false; settings.allowContentAccess = false; webViewClient = object : WebViewClient() { override fun onRenderProcessGone(v: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { Hub.card.value = null; return true } }; setBackgroundColor(0) }
        }, Modifier.fillMaxWidth().height(440.dp).clip(RoundedCornerShape(18.dp)), onRelease = { it.destroy() }, update = { if (it.tag != c.url) { it.tag = c.url; it.loadUrl(c.url) } })
    }
}

// ---- timers ----

fun clock(ms: Long): String { val s = maxOf(0, (ms + 999) / 1000); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

@Composable
private fun TimerTile() {
    val list by Timers.list.collectAsState()
    if (list.isEmpty()) return
    val now = rememberNow()
    Tile {
        list.forEachIndexed { i, t ->
            if (i > 0) Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(t.kind, 24.dp, C.orange); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    key(now) { T(if (t.kind == "alarm") hm(t.at) else clock(t.at - System.currentTimeMillis()), 26.sp, C.text, FontWeight.Light) }
                    T(t.label.ifEmpty { if (t.kind == "alarm") (if (Timers.isTomorrow(t.at)) "Wecker morgen" else "Wecker heute") else "Timer" }, 14.sp, C.dim)
                }
                IconButton("x", { Timers.remove(t.id) }, 38.dp, C.dim)
            }
        }
    }
}

// ---- smart home ----

fun favoriteEntities(all: Map<String, Entity>): List<Entity> {
    val ids = Prefs.haFavorites.split(',').filter { it.isNotEmpty() }
    if (ids.isNotEmpty()) return ids.mapNotNull { all[it] }
    return all.values.filter { it.domain == "light" || it.domain == "scene" }.sortedBy { it.name }.take(6)
}

fun entityIcon(d: String) = when (d) { "light" -> "light"; "scene", "script", "automation" -> "scene"; "lock" -> "lock"; "climate" -> "climate"; "cover" -> "cover"; "media_player" -> "media"; "sensor", "binary_sensor" -> "sensor"; else -> "power" }

private fun stateText(e: Entity): String = when (e.domain) {
    "scene" -> "Szene"
    "script" -> "Skript"
    "sensor" -> e.state + e.attrs.optString("unit_of_measurement").let { if (it.isEmpty()) "" else " $it" }
    "climate" -> e.attrs.optString("current_temperature").let { if (it.isEmpty()) e.state else "$it°" }
    "light" -> if (e.state == "on") (if (e.attrs.has("brightness") && !e.attrs.isNull("brightness")) "${e.attrs.optInt("brightness") * 100 / 255} %" else "An") else if (e.state == "off") "Aus" else "–"
    else -> when (e.state) { "on" -> "An"; "off" -> "Aus"; "open" -> "Offen"; "closed" -> "Zu"; "locked" -> "Verriegelt"; "unlocked" -> "Entriegelt"; "playing" -> "Spielt"; "paused" -> "Pause"; "unavailable" -> "Nicht da"; else -> e.state }
}

@Composable
private fun Favorites(columns: Int) {
    prefs()
    val all by Hub.entities.collectAsState()
    val list = favoriteEntities(all)
    if (list.isEmpty()) return
    val scope = rememberCoroutineScope()
    list.chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { e ->
                val on = e.state in setOf("on", "open", "playing", "unlocked", "heat")
                val readOnly = e.domain == "sensor" || e.domain == "binary_sensor" || e.domain == "weather"
                Row(Modifier.weight(1f).press(!readOnly) { scope.launch { if (!HomeAssistant.toggle(e)) Hub.note("Schalten fehlgeschlagen: ${e.name}") } }
                    .glass(24.dp, if (on) Color(0xD9F5F5F7) else Color.Unspecified).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(38.dp).clip(CircleShape).background(if (on) C.orange else Color.White.copy(alpha = 0.12f)), Alignment.Center) { Icon(entityIcon(e.domain), 21.dp, if (on) Color.White else C.dim) }
                    Spacer(Modifier.width(11.dp))
                    Column { T(e.name, 15.sp, if (on) Color(0xFF111318) else C.text, FontWeight.SemiBold, lines = 1); T(stateText(e), 13.sp, if (on) Color(0xFF55585F) else C.dim, lines = 1) }
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

// ---- media, notifications, status ----

@Composable
private fun MediaTile() {
    val n = Hub.nowPlaying.collectAsState().value ?: return
    Row(Modifier.fillMaxWidth().glass().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        val art = n.art
        if (art != null) Image(art.asImageBitmap(), null, Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Crop)
        else Box(Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.1f)), Alignment.Center) { Icon("media", 28.dp, C.dim) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) { T(n.title, 17.sp, C.text, FontWeight.SemiBold, lines = 1); T(n.artist, 14.sp, C.dim, lines = 1) }
        IconButton("previous", { NotificationHub.instance?.media("previous") }, 40.dp); Spacer(Modifier.width(6.dp))
        IconButton(if (n.playing) "pause" else "play", { NotificationHub.instance?.media("toggle") }, 48.dp); Spacer(Modifier.width(6.dp))
        IconButton("next", { NotificationHub.instance?.media("next") }, 40.dp)
    }
}

@Composable
private fun Notices() {
    val list by Hub.notices.collectAsState()
    if (list.isEmpty()) return
    Tile {
        list.take(4).forEachIndexed { i, n ->
            if (i > 0) Box(Modifier.padding(vertical = 10.dp).fillMaxWidth().height(0.6.dp).background(Color.White.copy(alpha = 0.12f)))
            Row(Modifier.press { NotificationHub.instance?.dismiss(n.key) }) {
                Column(Modifier.weight(1f)) {
                    T(n.app, 13.sp, C.faint, FontWeight.Medium)
                    T(n.title, 16.sp, C.text, FontWeight.SemiBold, lines = 1)
                    if (n.text.isNotEmpty()) T(n.text, 15.sp, C.dim, lines = 2)
                }
                T(hm(n.time), 13.sp, C.faint)
            }
        }
        if (list.size > 4) T(tr("+ {0} weitere", list.size - 4), 14.sp, C.faint, modifier = Modifier.padding(top = 10.dp))
    }
}

/** What is still missing for full function. */
@Composable
private fun Hints() {
    val link by Hub.link.collectAsState()
    val info by Hub.linkInfo.collectAsState()
    val v by Hub.voice.collectAsState()
    val people by (LocalContext.current.applicationContext as App).people.list.collectAsState()
    val list = listOfNotNull(
        "Hermes ist noch nicht gekoppelt".takeIf { link == Link.NONE },
        (tr("Hermes nicht erreichbar") + (if (info.isEmpty()) "" else ": " + tr(info))).takeIf { link == Link.OFFLINE },
        ("Hermes: " + tr(info)).takeIf { link == Link.DENIED },
        v.info.takeIf { it.isNotEmpty() && Prefs.micEnabled },
        "Noch keine Stimme eingelernt: alle gelten als Gast".takeIf { people.isEmpty() && link == Link.ONLINE },
    )
    if (list.isEmpty()) return
    Tile { list.forEach { Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(8.dp).clip(CircleShape).background(C.orange)); Spacer(Modifier.width(12.dp)); T(it, 15.sp, C.dim) } } }
}

@Composable
private fun StatusDot(s: String, c: Color) = Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(7.dp).clip(CircleShape).background(c)); Spacer(Modifier.width(7.dp)); T(s, 13.sp, C.faint, lines = 1) }

@Composable
private fun StatusTile() {
    val link by Hub.link.collectAsState()
    val ha by Hub.ha.collectAsState()
    val lux by Hub.lux.collectAsState()
    rememberNow()
    val b = Charger.state
    fun col(l: Link) = when (l) { Link.ONLINE -> C.green; Link.CONNECTING -> C.orange; Link.NONE -> C.faint; else -> C.red }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        StatusDot("Hermes", col(link))
        StatusDot("Home Assistant", col(ha))
        if (b.level >= 0) StatusDot("${b.level} % · ${"%.0f".format(b.temp)} °C", if (b.temp >= 45) C.red else if (b.temp >= 40) C.orange else C.faint)
        if (lux >= 0) StatusDot("${lux.toInt()} lx", C.faint)
    }
}

@Composable
private fun BottomBar(onSettings: () -> Unit) {
    val v by Hub.voice.collectAsState()
    val p = prefs()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).press {
            if (!p.micEnabled) { p.micEnabled = true; VoiceService.instance?.engine?.applyAudioSettings() } else VoiceService.instance?.assistant?.userTap()
        }.glass(30.dp).padding(14.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Orb(false, v.phase == Phase.LOADING, 0f, 34.dp, if (p.micEnabled) null else C.faint)
            Spacer(Modifier.width(12.dp))
            T(when {
                !p.micEnabled -> "Mikrofon aus – tippen"
                v.phase == Phase.LOADING -> "Sprachmodelle laden …"
                v.phase == Phase.OFF -> v.info.ifEmpty { "Sprachdienst aus" }
                else -> "„${dev.hermeshome.app.voice.Wake.shown()}“"
            }, 16.sp, C.dim, lines = 1)
        }
        Spacer(Modifier.width(10.dp))
        IconButton(if (p.micEnabled) "mic" else "micoff", { p.micEnabled = !p.micEnabled; VoiceService.instance?.engine?.applyAudioSettings() }, 56.dp, if (p.micEnabled) C.text else C.red)
        Spacer(Modifier.width(10.dp))
        IconButton("gear", onSettings, 56.dp)
    }
}

// ---- dimmed states ----

@Composable
fun Ambient(shift: Pair<Int, Int>) {
    val now = rememberNow()
    val w by Weather.now.collectAsState()
    val timers by Timers.list.collectAsState()
    val notices by Hub.notices.collectAsState()
    val np by Hub.nowPlaying.collectAsState()
    val grey = Color(0xFFB8B8BE)
    val low = Color(0xFF7C7C84)
    Box(Modifier.fillMaxSize().background(Color.Black).padding(28.dp).offset(shift.first.dp, shift.second.dp), Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            T(now.format(DateTimeFormatter.ofPattern("HH:mm")), 104.sp, grey, FontWeight.Thin, spacing = (-3).sp)
            T(now.format(DateTimeFormatter.ofPattern(if (Lang.code == "de") "EEEE, d. MMMM" else "EEEE, d MMMM", Lang.locale)), 18.sp, low)
            Spacer(Modifier.height(18.dp))
            w?.let { Row(verticalAlignment = Alignment.CenterVertically) { Icon(it.kind, 22.dp, low); Spacer(Modifier.width(9.dp)); T("${it.temp}°  ${tr(it.text)}", 18.sp, low) } }
            timers.firstOrNull()?.let { t ->
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(t.kind, 20.dp, low); Spacer(Modifier.width(9.dp))
                    T((if (t.label.isEmpty()) "" else t.label + "  ") + if (t.kind == "alarm") hm(t.at) else clock(t.at - System.currentTimeMillis()), 18.sp, low)
                }
            }
            np?.takeIf { it.playing }?.let { Spacer(Modifier.height(14.dp)); T("♪  ${it.title} – ${it.artist}", 16.sp, low, lines = 1) }
            if (notices.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                notices.take(2).forEach { T("${it.app}: ${it.title}", 15.sp, low, lines = 1, align = TextAlign.Center) }
                if (notices.size > 2) T("+ ${notices.size - 2}", 14.sp, low)
            }
        }
    }
}

@Composable
fun Night(showClock: Boolean, shift: Pair<Int, Int>) {
    Box(Modifier.fillMaxSize().background(Color.Black).offset(shift.first.dp, shift.second.dp), Alignment.Center) {
        if (showClock) T(rememberNow().format(DateTimeFormatter.ofPattern("HH:mm")), 84.sp, Color(0xFF4A0F0A), FontWeight.Thin)
    }
}

/** Nothing behind a dialog may be touched. */
private fun Modifier.modal() = pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }

@Composable
fun Ringing() {
    val r = Timers.ringing.collectAsState().value ?: return
    Box(Modifier.fillMaxSize().background(Color(0xE6000000)).modal(), Alignment.Center) {
        Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Orb(true, false, 0.8f, 150.dp, C.orange)
            Spacer(Modifier.height(20.dp))
            T(if (r.kind == "alarm") rememberNow().format(DateTimeFormatter.ofPattern("HH:mm")) else "Timer abgelaufen", 40.sp, C.text, FontWeight.Light)
            if (r.label.isNotEmpty()) T(r.label, 24.sp, C.orange, FontWeight.Medium)
            Spacer(Modifier.height(34.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Pill(if (r.kind == "alarm") "Schlummern" else "+ 5 Minuten", { Timers.snooze(if (r.kind == "alarm") 9 else 5) })
                Pill("Stopp", { Timers.stopRinging() }, primary = true, color = C.orange)
            }
            Spacer(Modifier.height(14.dp))
            T("Oder sag „Stopp“", 15.sp, C.faint)
        }
    }
}

@Composable
fun ApprovalDialog(onChoice: (Boolean) -> Unit) {
    val a = Hub.approval.collectAsState().value ?: return
    LaunchedEffect(a) { while (true) { Hub.poke(); delay(10_000) } }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)).modal(), Alignment.Center) {
        Column(Modifier.padding(24.dp).widthIn(max = 560.dp).clip(RoundedCornerShape(30.dp)).background(Color(0xFF1B1F2A)).padding(24.dp)) {
            T("Hermes bittet um Freigabe", 22.sp, C.text, FontWeight.SemiBold)
            if (a.text.isNotEmpty()) { Spacer(Modifier.height(8.dp)); T(a.text, 16.sp, C.dim) }
            if (a.command.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.4f)).verticalScroll(rememberScrollState()).padding(14.dp)) { T(a.command, 15.sp, C.text) }
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Pill("Ablehnen", { onChoice(false) }); Pill("Freigeben", { onChoice(true) }, primary = true, color = C.orange) }
        }
    }
}
