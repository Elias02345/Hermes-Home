package dev.hermeshome.app.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.tr

object C {
    val text = Color(0xFFF5F5F7)
    val dim = Color(0xB3EBEBF5)
    val faint = Color(0x66EBEBF5)
    val blue = Color(0xFF5AC8FA)
    val violet = Color(0xFFAF7BFF)
    val pink = Color(0xFFFF7AA8)
    val green = Color(0xFF63E28B)
    val orange = Color(0xFFFFB547)
    val red = Color(0xFFFF6B5E)
}

/** Steps the glass down when this GPU cannot keep up; starts fresh with every app start. */
object Quality {
    /** Starts plain so the first frame is instant, then builds up. */
    var glass by mutableIntStateOf(0)
    private var built = false

    @Composable
    fun Watch() {
        LaunchedEffect(Unit) {
            if (!built) {
                kotlinx.coroutines.delay(1200); glass = 1
                kotlinx.coroutines.delay(1200); glass = 2
                built = true
            }
            kotlinx.coroutines.delay(6000)
            var slow = 0
            while (glass > 0) {
                var n = 0; var late = 0; var last = 0L
                val end = System.currentTimeMillis() + 2500
                while (System.currentTimeMillis() < end) withFrameMillis { t -> if (last != 0L) { n++; if (t - last > 45) late++ }; last = t }
                slow = if (n > 0 && late * 3 > n) slow + 1 else 0
                if (slow >= 2) { slow = 0; glass--; dev.hermeshome.app.core.Hub.note("Glas vereinfacht auf Stufe $glass (Bildrate)") }
                kotlinx.coroutines.delay(45_000)
            }
        }
    }
}

val LocalGlass = staticCompositionLocalOf<LayerBackdrop?> { null }

@Composable
fun prefs(): Prefs { Prefs.version.collectAsState().value; return Prefs }

@Composable
fun T(s: String, size: TextUnit = 16.sp, color: Color = C.text, weight: FontWeight = FontWeight.Normal, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start, spacing: TextUnit = TextUnit.Unspecified) =
    BasicText(tr(s), modifier, TextStyle(color = color, fontSize = size, fontWeight = weight, textAlign = align, letterSpacing = spacing, lineHeight = size * 1.28f), maxLines = lines, overflow = TextOverflow.Ellipsis)

/** Liquid glass surface: refraction on Android 13+, blur on 12, plain on request. */
@Composable
fun Modifier.glass(radius: Dp = 28.dp, tint: Color = Color.Unspecified): Modifier {
    val p = prefs()
    val shape = RoundedCornerShape(radius)
    val back = LocalGlass.current
    val clear = p.glassClear
    val fill = if (tint != Color.Unspecified) tint else Color(0xFF10131C).copy(alpha = 0.62f - 0.5f * clear)
    val q = minOf(p.glass, Quality.glass)
    if (q == 0 || back == null) return this.clip(shape).background(if (tint != Color.Unspecified) tint else Color.White.copy(alpha = 0.09f)).border(0.7.dp, Color.White.copy(alpha = 0.14f), shape)
    return this.drawBackdrop(
        backdrop = back, shape = { shape },
        effects = {
            vibrancy()
            blur((4 + 14 * (1 - clear)).dp.toPx())
            if (q == 2 && Build.VERSION.SDK_INT >= 33) lens(14.dp.toPx(), 26.dp.toPx())
        },
        onDrawSurface = { drawRect(fill) },
    )
}

@Composable
fun Modifier.press(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val down by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) 0.96f else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "press")
    return this.scale(s).clickable(src, null, enabled, onClick = onClick)
}

@Composable
fun Pill(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, color: Color = C.blue, enabled: Boolean = true) {
    Box(modifier.press(enabled, onClick).heightIn(min = 46.dp)
        .then(if (primary) Modifier.clip(CircleShape).background(if (enabled) color else Color.White.copy(alpha = 0.12f)) else Modifier.glass(23.dp))
        .padding(horizontal = 20.dp, vertical = 11.dp), Alignment.Center) {
        T(label, 16.sp, if (primary && enabled) Color(0xFF05070D) else if (enabled) C.text else C.faint, FontWeight.SemiBold, lines = 1)
    }
}

@Composable
fun Toggle(on: Boolean, onChange: (Boolean) -> Unit) {
    val x by animateFloatAsState(if (on) 1f else 0f, spring(0.7f, 500f), label = "toggle")
    val bg by animateColorAsState(if (on) C.green else Color.White.copy(alpha = 0.18f), label = "toggle")
    Box(Modifier.size(52.dp, 31.dp).clip(CircleShape).background(bg).clickable(remember { MutableInteractionSource() }, null) { onChange(!on) }) {
        Box(Modifier.padding(2.dp).offset(x = (21 * x).dp).size(27.dp).clip(CircleShape).background(Color.White))
    }
}

@Composable
fun SliderBar(value: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier, color: Color = C.blue) {
    val v = value.coerceIn(0f, 1f)
    BoxWithConstraints(modifier.height(34.dp).fillMaxWidth()) {
        val w = with(LocalDensity.current) { maxWidth.toPx() }
        val knob = (maxWidth - 24.dp) * v
        val cb by rememberUpdatedState(onChange)
        Box(Modifier.fillMaxSize()
            .pointerInput(w) { detectTapGestures { cb((it.x / w).coerceIn(0f, 1f)) } }
            .pointerInput(w) { detectHorizontalDragGestures { c, _ -> cb((c.position.x / w).coerceIn(0f, 1f)) } }, Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.16f)))
            Box(Modifier.fillMaxWidth(v).height(6.dp).clip(CircleShape).background(color))
            Box(Modifier.offset(x = knob).size(24.dp).clip(CircleShape).background(Color.White))
        }
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, secret: Boolean = false, url: Boolean = false) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.10f)).padding(16.dp, 13.dp)) {
        if (value.isEmpty()) T(hint, 16.sp, C.faint, lines = 1)
        BasicTextField(value, onChange, Modifier.fillMaxWidth(), textStyle = TextStyle(color = C.text, fontSize = 16.sp), singleLine = true, cursorBrush = SolidColor(C.blue),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = !(secret || url), keyboardType = if (secret) KeyboardType.Password else if (url) KeyboardType.Uri else KeyboardType.Text),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
    }
}

/** Own line icons on a 24 grid. */
private val icons = mapOf(
    "mic" to "M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1 -6 0v-5a3 3 0 0 1 3 -3z M6 11a6 6 0 0 0 12 0 M12 17v4",
    "micoff" to "M9 6a3 3 0 0 1 6 0v5 M9 9v2a3 3 0 0 0 4.5 2.6 M6 11a6 6 0 0 0 9.5 4.8 M12 17v4 M4 4l16 16",
    "stop" to "M7 7h10v10h-10z",
    "gear" to "M12 9a3 3 0 1 0 0.01 0z M12 3v3 M12 18v3 M3 12h3 M18 12h3 M5.6 5.6l2.1 2.1 M16.3 16.3l2.1 2.1 M5.6 18.4l2.1 -2.1 M16.3 7.7l2.1 -2.1",
    "play" to "M8 5l11 7l-11 7z", "pause" to "M8 5v14 M16 5v14",
    "next" to "M6 5l9 7l-9 7z M18 5v14", "previous" to "M18 5l-9 7l9 7z M6 5v14",
    "timer" to "M12 6a7.5 7.5 0 1 0 0.01 0z M12 10v4 M9.5 3h5", "alarm" to "M12 6a7.5 7.5 0 1 0 0.01 0z M12 10v4l2.5 1.5 M4.5 6l3 -2.5 M19.5 6l-3 -2.5",
    "bell" to "M6 16v-5a6 6 0 0 1 12 0v5l1.5 2h-15z M10 21h4", "light" to "M9 17h6 M10 20h4 M12 3a6 6 0 0 0 -3.5 10.8c0.5 0.5 0.5 1.5 0.5 3.2h6c0 -1.7 0 -2.7 0.5 -3.2a6 6 0 0 0 -3.5 -10.8z",
    "power" to "M12 4v8 M7.5 7a7 7 0 1 0 9 0", "scene" to "M4 6h16 M4 12h16 M4 18h16 M8 4v4 M15 10v4 M10 16v4", "lock" to "M6 11h12v9h-12z M8.5 11v-3a3.5 3.5 0 0 1 7 0v3",
    "climate" to "M10 14v-8a2 2 0 0 1 4 0v8a4 4 0 1 1 -4 0z", "cover" to "M4 4h16v16h-16z M4 9h16 M4 14h16", "media" to "M9 18a2.5 2.5 0 1 1 -0.01 0 M9 18v-12l10 -2v11 M19 15a2.5 2.5 0 1 1 -0.01 0",
    "sensor" to "M3 12h4l3 -8l4 16l3 -8h4", "x" to "M6 6l12 12 M18 6l-12 12", "back" to "M15 5l-7 7l7 7", "chevron" to "M9 5l7 7l-7 7", "check" to "M5 12.5l4.5 4.5l9.5 -10", "person" to "M12 4a4 4 0 1 0 0.01 0z M4.5 20a7.5 7.5 0 0 1 15 0",
    "sun" to "M12 8a4 4 0 1 0 0.01 0z M12 2v2 M12 20v2 M2 12h2 M20 12h2 M5 5l1.4 1.4 M17.6 17.6l1.4 1.4 M5 19l1.4 -1.4 M17.6 6.4l1.4 -1.4",
    "cloud" to "M7 18a4 4 0 0 1 0 -8a5.5 5.5 0 0 1 10.5 1a3.5 3.5 0 0 1 -0.5 7z", "partly" to "M8 19a3.5 3.5 0 0 1 0 -7a4.8 4.8 0 0 1 9 1a3 3 0 0 1 -0.5 6z M13 4v1.5 M18.5 6.5l-1 1 M7.5 6.5l1 1 M10 10a3.2 3.2 0 0 1 6 0",
    "rain" to "M7 14a4 4 0 0 1 0 -8a5.5 5.5 0 0 1 10.5 1a3.5 3.5 0 0 1 -0.5 7z M8 17l-1 3 M12.5 17l-1 3 M17 17l-1 3", "snow" to "M12 3v18 M4.2 7.5l15.6 9 M19.8 7.5l-15.6 9", "storm" to "M7 13a4 4 0 0 1 0 -8a5.5 5.5 0 0 1 10.5 1a3.5 3.5 0 0 1 -0.5 7 M13 11l-3 5h4l-3 5", "fog" to "M4 8h16 M6 12h12 M4 16h16 M8 20h8",
    "wave" to "M5 10v4 M8.5 7v10 M12 4v16 M15.5 7v10 M19 10v4", "home" to "M4 11l8 -7l8 7v9h-5v-6h-6v6h-5z", "battery" to "M4 8h14v8h-14z M20.5 11v2", "link" to "M9 15l6 -6 M10 7l2 -2a4 4 0 0 1 6 6l-2 2 M14 17l-2 2a4 4 0 0 1 -6 -6l2 -2",
    "hand" to "M8 13v-7a1.5 1.5 0 0 1 3 0v5 M11 11v-6a1.5 1.5 0 0 1 3 0v6 M14 11v-4.5a1.5 1.5 0 0 1 3 0v8.5a6 6 0 0 1 -11 3l-2.5 -4a1.6 1.6 0 0 1 2.6 -1.8l1.9 2", "display" to "M3 5h18v11h-18z M9 20h6",
)

@Composable
fun Icon(name: String, size: Dp = 22.dp, color: Color = C.text, modifier: Modifier = Modifier) {
    val path = remember(name) { PathParser().parsePathString(icons[name] ?: icons.getValue("sensor")).toPath() }
    Canvas(modifier.size(size)) {
        val k = this.size.width / 24f
        withTransform({ scale(k, k, Offset.Zero) }) { drawPath(path, color, style = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    }
}

@Composable
fun IconButton(name: String, onClick: () -> Unit, size: Dp = 46.dp, color: Color = C.text, modifier: Modifier = Modifier, tint: Color = Color.Unspecified) {
    Box(modifier.size(size).press(onClick = onClick).glass(size / 2, tint), Alignment.Center) { Icon(name, size * 0.48f, color) }
}

/** Slow colour field behind the glass. */
@Composable
fun Aurora(modifier: Modifier = Modifier, accent: Color = C.violet) {
    // Every step makes all glass blur again (measured on the S9+), so this drifts in rare, small steps.
    var a by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { while (true) { a = ((System.currentTimeMillis() % 120_000) / 120_000f * 2 * Math.PI).toFloat(); kotlinx.coroutines.delay(if (Quality.glass == 0) 2000 else 5000) } }
    Canvas(modifier.fillMaxSize()) {
        drawRect(Color(0xFF04060C))
        val w = size.width; val h = size.height; val r = maxOf(w, h) * 0.62f
        fun blob(cx: Float, cy: Float, c: Color, rad: Float) = drawCircle(Brush.radialGradient(listOf(c, Color.Transparent), Offset(cx, cy), rad), rad, Offset(cx, cy))
        blob(w * (0.2f + 0.12f * kotlin.math.cos(a)), h * (0.18f + 0.08f * kotlin.math.sin(a)), Color(0x66245BFF), r)
        blob(w * (0.85f + 0.1f * kotlin.math.sin(a * 2)), h * (0.35f + 0.1f * kotlin.math.cos(a)), accent.copy(alpha = 0.34f), r * 0.9f)
        blob(w * (0.45f + 0.18f * kotlin.math.sin(a)), h * (0.95f + 0.06f * kotlin.math.cos(a * 2)), Color(0x5512A5A0), r)
    }
}

/** The assistant itself. Phase decides the motion, level the size. */
@Composable
fun Orb(active: Boolean, thinking: Boolean, level: Float, size: Dp, color: Color? = null) {
    var spin by remember { mutableFloatStateOf(20f) }
    var breathe by remember { mutableFloatStateOf(1f) }
    if (active || thinking) LaunchedEffect(thinking) {
        // Half the frame rate looks the same on a soft ball and costs half.
        while (true) { withFrameMillis { t ->
            spin = t % (if (thinking) 1800 else 6000) * 360f / (if (thinking) 1800 else 6000)
            breathe = 0.99f + 0.05f * kotlin.math.sin(t / 500.0).toFloat()
        }; kotlinx.coroutines.delay(24) }
    }
    val lv by animateFloatAsState(if (active) level.coerceIn(0f, 1f) else 0f, spring(0.6f, 300f), label = "lv")
    val c1 = color ?: C.blue
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2
        val base = r * 0.62f * (if (active || thinking) breathe else 0.9f) * (1f + 0.35f * lv)
        drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = 0.45f + 0.3f * lv), Color.Transparent), center, r), r)
        withTransform({ rotate(spin) }) {
            drawCircle(Brush.linearGradient(listOf(c1, C.violet, C.pink), Offset(center.x - base, center.y - base), Offset(center.x + base, center.y + base)), base)
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.85f), Color.Transparent), Offset(center.x - base * 0.3f, center.y - base * 0.35f), base * 0.52f), base * 0.52f, Offset(center.x - base * 0.3f, center.y - base * 0.35f))
        }
        drawCircle(Color.White.copy(alpha = 0.25f), base, style = Stroke(1.5f))
    }
}
