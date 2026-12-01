package dev.hermeshome.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewRenderProcess
import android.webkit.WebViewRenderProcessClient
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.hermeshome.app.core.Drawing
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Phase
import dev.hermeshome.app.net.HermesClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt

/**
 * What the agent draws with HTML, CSS and JavaScript, in a box of its own above the dashboard.
 * The page is alone with itself: no network, no files, no way back into the app.
 */
object Canvas {
    private const val ADDRESS = "https://canvas.invalid/"
    private const val POLICY = "sandbox allow-scripts; default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'; style-src 'unsafe-inline'; img-src data: blob:; " +
        "font-src data:; media-src data: blob:; connect-src 'none'; frame-src 'none'; worker-src 'none'; form-action 'none'; base-uri 'none'"
    private const val MEASURE = "(function(){var d=document.documentElement,b=document.body;return JSON.stringify({width:innerWidth,height:innerHeight," +
        "content_width:Math.max(d.scrollWidth,b?b.scrollWidth:0),content_height:Math.max(d.scrollHeight,b?b.scrollHeight:0)})})()"

    @SuppressLint("StaticFieldLeak") // cleared in release()
    private var web: WebView? = null
    @SuppressLint("StaticFieldLeak") private var gone: WebView? = null
    private val errors = ArrayDeque<String>()
    @Volatile private var base = ""
    /** Values of controls and watched entities, sent by Hermes. */
    @Volatile private var values = JSONObject()

    /** Look, controls and small charts, so the agent has to write little. */
    private fun base(ctx: Context) = base.ifEmpty { ctx.assets.open("canvas.html").use { it.readBytes().decodeToString() }.also { base = it } }

    /** What the page may say: the name of a control the agent declared and a value, and only right after a touch. */
    private class Bridge(private val owner: Drawing) {
        private var last = 0L
        @JavascriptInterface fun send(text: String) {
            val m = runCatching { JSONObject(text.take(2000)) }.getOrNull() ?: return
            val id = m.optInt("id")
            val now = System.currentTimeMillis()
            if (Hub.drawing.value !== owner) return
            if (now - touched > 4000) return answer(id, JSONObject().put("error", "only after a touch"))
            if (now - last < 60) return answer(id, JSONObject().put("error", "too fast"))
            last = now
            Hub.poke()
            if (!HermesClient.control(id, m.optString("name").take(40), m.opt("value"))) answer(id, JSONObject().put("error", "Hermes is not connected"))
        }
        @JavascriptInterface fun close() { if (System.currentTimeMillis() - touched < 4000 && Hub.drawing.value === owner) Hub.drawing.value = null }
    }

    fun answer(id: Int, r: JSONObject) = script("window.hermes&&hermes._answer($id,$r)")
    fun values(v: JSONObject) { values = v; script("window.hermes&&hermes._values($v)") }
    private fun script(js: String) { Handler(Looper.getMainLooper()).post { web?.evaluateJavascript(js, null) } }
    @Volatile private var loaded: CompletableDeferred<Unit>? = null
    /** A real finger; only then may a page send something. */
    @Volatile var touched = 0L; private set
    @Volatile var kept = 0L; private set

    /** Shows a drawing and reports what became of it, so the agent can correct itself. */
    suspend fun draw(d: Drawing): JSONObject {
        val done = CompletableDeferred<Unit>()
        loaded = done
        values = JSONObject()
        synchronized(errors) { errors.clear() }
        Hub.drawing.value = d
        val out = JSONObject().put("ok", true)
        if (withTimeoutOrNull(5000) { done.await() } == null) return out.put("note", "Drawn, but not loaded within 5 s. Is the display in use for something else?")
        delay(350) // scripts get their first frames
        val m = eval(MEASURE)?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (m != null) {
            out.put("box", m)
            if (m.optInt("content_height") > m.optInt("height") + 8 || m.optInt("content_width") > m.optInt("width") + 8) out.put("hint", "The content is larger than the box and scrolls.")
        }
        return report(out)
    }

    /** Runs a script in the open drawing, for example to change a value. */
    suspend fun run(js: String): JSONObject {
        if (Hub.drawing.value == null) return JSONObject().put("error", "Nothing is drawn. Use screen_draw first.")
        synchronized(errors) { errors.clear() }
        kept = System.currentTimeMillis()
        val r = eval("(function(){try{var r=(0,eval)(${JSONObject.quote(js)});return r===undefined?'':typeof r==='string'?r:JSON.stringify(r)}catch(e){return 'error: '+e}})()")
        return report(JSONObject().put("ok", r != null && !r.startsWith("error: ")).put("result", r?.take(4000) ?: "no answer"))
    }

    private fun report(out: JSONObject) = synchronized(errors) { if (errors.isNotEmpty()) out.put("errors", JSONArray(errors.toList())) else out }

    private suspend fun eval(js: String): String? = withContext(Dispatchers.Main) {
        val w = web ?: return@withContext null
        val got = CompletableDeferred<String>()
        w.evaluateJavascript(js) { got.complete(it ?: "") }
        val r = withTimeoutOrNull(3000) { got.await() }
        if (r == null) { note("The drawing hung and was closed."); w.webViewRenderProcess?.terminate() }
        r?.let { runCatching { JSONArray("[$it]").getString(0) }.getOrDefault("") }
    }

    private fun note(s: String) = synchronized(errors) { if (errors.size < 8) errors.addLast(s.take(300)) }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    fun create(ctx: Context): WebView = WebView(ctx).apply {
        setBackgroundColor(0)
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setGeolocationEnabled(false)
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.mediaPlaybackRequiresUserGesture = true
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) note("${m.message()} (line ${m.lineNumber()})")
                return true
            }
            override fun onPermissionRequest(r: PermissionRequest) = r.deny()
            override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) = cb.invoke(origin, false, false)
            override fun onJsAlert(v: WebView, u: String, m: String, r: JsResult): Boolean { r.cancel(); return true }
            override fun onJsConfirm(v: WebView, u: String, m: String, r: JsResult): Boolean { r.cancel(); return true }
            override fun onJsPrompt(v: WebView, u: String, m: String, d: String?, r: JsPromptResult): Boolean { r.cancel(); return true }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse {
                val page = if (r.isForMainFrame && r.url.toString() == ADDRESS) base(v.context) + (Hub.drawing.value?.html ?: "") else null
                return WebResourceResponse("text/html", "utf-8", if (page != null) 200 else 403, if (page != null) "OK" else "Blocked",
                    mapOf("Content-Security-Policy" to POLICY, "Referrer-Policy" to "no-referrer", "Cache-Control" to "no-store"), ByteArrayInputStream((page ?: "").toByteArray()))
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = true
            override fun onPageFinished(v: WebView, url: String) { if (url == ADDRESS) { loaded?.complete(Unit); if (values.length() > 0) values(values) } }
            // A drawing that eats all memory takes only itself down.
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { gone = v; if (web === v) { Hub.note("Zeichnung abgebrochen"); note("The drawing crashed."); Hub.drawing.value = null }; return true }
        }
        webViewRenderProcessClient = object : WebViewRenderProcessClient() {
            override fun onRenderProcessUnresponsive(v: WebView, p: WebViewRenderProcess?) { note("The drawing hangs."); p?.terminate() }
            override fun onRenderProcessResponsive(v: WebView, p: WebViewRenderProcess?) {}
        }
        setOnTouchListener { _, _ -> touched = System.currentTimeMillis(); false }
        web = this
    }

    fun load(w: WebView, d: Drawing) {
        w.removeJavascriptInterface("HermesBridge")
        if (d.interactive) w.addJavascriptInterface(Bridge(d), "HermesBridge")
        w.loadUrl(ADDRESS)
    }

    /** An endless loop would also block every later drawing, they share one process. */
    fun release(w: WebView) {
        if (web === w) web = null
        if (gone === w) { gone = null; w.destroy(); return }
        var alive = false
        w.evaluateJavascript("1") { alive = true }
        Handler(Looper.getMainLooper()).postDelayed({ if (!alive) w.webViewRenderProcess?.terminate(); w.destroy() }, 1500)
    }
}

const val BAR = 42
const val GRIP = 24

/** The box: moved by its title, resized at its corner, gone some time after the conversation. */
@Composable
fun DrawingBox(modifier: Modifier = Modifier) {
    val d = Hub.drawing.collectAsState().value ?: return
    DisposableEffect(d) { onDispose { if (d.interactive && Hub.drawing.value == null) HermesClient.drawingClosed() } }
    LaunchedEffect(d) {
        var until = System.currentTimeMillis() + d.seconds * 1000L
        while (Hub.drawing.value === d) {
            val now = System.currentTimeMillis()
            val talking = Hub.voice.value.phase.let { it == Phase.LISTENING || it == Phase.THINKING || it == Phase.SPEAKING }
            if (talking || Hub.agentBusy.value != null) until = maxOf(until, now + d.seconds * 1000L)
            until = maxOf(until, maxOf(Canvas.touched, Canvas.kept) + minOf(d.seconds, 60) * 1000L)
            if (now > until) Hub.drawing.value = null
            delay(500)
        }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val px = LocalDensity.current
        val maxW = maxWidth.value
        val maxH = maxHeight.value
        // Pixels are the agent's: the frame comes on top of them.
        fun size(v: Int, all: Float, frame: Int) = (if (v <= 100) all * v / 100f else v.toFloat() + frame).coerceIn(minOf(140f, all), all)
        var w by remember(d.placed) { mutableFloatStateOf(size(d.width, maxW, 16)) }
        var h by remember(d.placed) { mutableFloatStateOf(size(d.height, maxH, BAR + GRIP)) }
        var x by remember(d.placed) { mutableFloatStateOf((maxW - w) / 2) }
        var y by remember(d.placed) { mutableFloatStateOf((maxH - h) / 2) }
        fun fit() {
            w = w.coerceIn(minOf(140f, maxW), maxW); h = h.coerceIn(minOf(140f, maxH), maxH)
            x = x.coerceIn(0f, maxW - w); y = y.coerceIn(0f, maxH - h)
        }
        LaunchedEffect(maxW, maxH) { fit() }
        Column(Modifier.offset { with(px) { IntOffset(x.dp.toPx().roundToInt(), y.dp.toPx().roundToInt()) } }.size(w.dp, h.dp).glass()) {
            Row(Modifier.fillMaxWidth().height(BAR.dp).padding(start = 16.dp, end = 4.dp).pointerInput(d.placed, maxW, maxH) {
                detectDragGestures { c, by -> c.consume(); x += by.x.toDp().value; y += by.y.toDp().value; fit() }
            }, verticalAlignment = Alignment.CenterVertically) {
                T(d.title.ifEmpty { "Hermes" }, 16.sp, C.text, FontWeight.SemiBold, Modifier.weight(1f), lines = 1)
                IconButton("x", { Hub.drawing.value = null }, 34.dp, C.dim)
            }
            AndroidView({ Canvas.create(it) }, Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp).clip(RoundedCornerShape(14.dp)),
                onRelease = { Canvas.release(it) }, update = { if (it.tag !== d) { it.tag = d; Canvas.load(it, d) } })
            Box(Modifier.fillMaxWidth().height(GRIP.dp)) {
                Box(Modifier.align(Alignment.BottomEnd).size(56.dp, GRIP.dp).pointerInput(d.placed, maxW, maxH) {
                    detectDragGestures { c, by -> c.consume(); w += by.x.toDp().value; h += by.y.toDp().value; fit() }
                }, Alignment.Center) { T("◢", 13.sp, C.dim) }
            }
        }
    }
}
