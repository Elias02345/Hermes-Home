package dev.hermeshome.app.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Eyes and hands of the agent on this screen. Only acts on explicit agent calls. */
class ControlService : AccessibilityService() {
    @Volatile var frontPackage = ""; private set
    private val nodes = ArrayList<Pair<AccessibilityNodeInfo, Rect>>()

    override fun onServiceConnected() { instance = this; Hub.note("Gerätesteuerung aktiv") }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onInterrupt() {}

    @Volatile private var lastChange = 0L

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        lastChange = android.os.SystemClock.uptimeMillis()
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val p = e.packageName?.toString().orEmpty()
            if (p.isNotEmpty() && p != "com.android.systemui" && !p.contains("inputmethod")) {
                frontPackage = p
                if (p != packageName) Hub.lastActivity = System.currentTimeMillis()
            }
        }
    }

    private fun blocked() = Prefs.blockedApps.split(',').map { it.trim() }.any { it.isNotEmpty() && it == frontPackage }

    /** Numbered, compact description of everything visible and useful. */
    @Synchronized fun tree(find: String = ""): JSONObject {
        nodes.clear()
        // Some apps change pages without telling; the cache then still shows the old one.
        if (android.os.Build.VERSION.SDK_INT >= 33) clearCache()
        val dm = resources.displayMetrics
        val out = JSONArray()
        if (blocked()) return JSONObject().put("app", frontPackage).put("error", "Diese App ist für den Agenten gesperrt.")
        val screen = Rect(0, 0, dm.widthPixels, dm.heightPixels)
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60 || nodes.size >= 220) return
            if (n.isVisibleToUser) {
                val r = Rect(); n.getBoundsInScreen(r)
                val text = n.text?.toString()?.take(160).orEmpty()
                val desc = n.contentDescription?.toString()?.take(120).orEmpty()
                val useful = n.isClickable || n.isEditable || n.isScrollable || n.isCheckable || text.isNotBlank() || desc.isNotBlank()
                if (useful && r.width() > 2 && r.height() > 2 && Rect.intersects(r, screen)) {
                    nodes.add(n to r)
                    val o = JSONObject().put("n", nodes.size).put("at", "${r.centerX()},${r.centerY()}")
                    if (n.isPassword) o.put("text", "(Passwortfeld)") else { if (text.isNotBlank()) o.put("text", text); if (desc.isNotBlank() && desc != text) o.put("desc", desc) }
                    val f = listOfNotNull("tap".takeIf { n.isClickable }, "edit".takeIf { n.isEditable }, "scroll".takeIf { n.isScrollable },
                        (if (n.isChecked) "on" else "off").takeIf { n.isCheckable }, "selected".takeIf { n.isSelected })
                    if (f.isNotEmpty()) o.put("can", f.joinToString(","))
                    // With a search only the hits are returned; the numbers stay valid.
                    if (find.isEmpty() || text.contains(find, true) || desc.contains(find, true)) out.put(o)
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        windows.sortedBy { -it.layer }.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION || it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM && it.isActive }
            .forEach { w -> w.root?.takeIf { it.packageName != packageName || w.isActive }?.let { walk(it, 0) } }
        if (nodes.isEmpty()) walk(rootInActiveWindow, 0)
        return JSONObject().put("app", frontPackage).put("size", "${dm.widthPixels}x${dm.heightPixels}").put("elements", out)
    }

    /** JPEG, at most 1000 px on the long side. Password fields are blacked out. */
    suspend fun screenshot(): JSONObject {
        if (blocked()) return JSONObject().put("error", "Diese App ist für den Agenten gesperrt.")
        val done = CompletableDeferred<Bitmap?>()
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(s: ScreenshotResult) {
                done.complete(Bitmap.wrapHardwareBuffer(s.hardwareBuffer, s.colorSpace)?.copy(Bitmap.Config.ARGB_8888, true))
                s.hardwareBuffer.close()
            }
            override fun onFailure(code: Int) { done.complete(null) }
        })
        val b = withTimeoutOrNull(5000) { done.await() } ?: return JSONObject().put("error", "Screenshot nicht möglich")
        tree()
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.BLACK }
        val canvas = android.graphics.Canvas(b)
        synchronized(this) { nodes.filter { runCatching { it.first.isPassword }.getOrDefault(false) }.forEach { canvas.drawRect(it.second, paint) } }
        val scale = minOf(1f, 1000f / maxOf(b.width, b.height))
        val small = Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true)
        val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
        return JSONObject().put("app", frontPackage).put("width", small.width).put("height", small.height).put("scale", scale.toDouble())
            .put("jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP))
    }

    /** Last gate before any input: own app, blocked apps and open approvals stay out of reach. */
    private fun locked() = Hub.approval.value != null || blocked() || rootInActiveWindow?.packageName == packageName

    private suspend fun gesture(path: Path, ms: Long): Boolean {
        if (locked()) return false
        val done = CompletableDeferred<Boolean>()
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { done.complete(true) }
            override fun onCancelled(g: GestureDescription?) { done.complete(false) }
        }, null)
        return ok && (withTimeoutOrNull(ms + 3000) { done.await() } ?: false)
    }

    private fun node(n: Int) = synchronized(this) { nodes.getOrNull(n - 1) }

    /** Number of the element that fits a text best: the whole text first, then its beginning, then any part; tappable before not. */
    @Synchronized fun find(text: String, editable: Boolean = false): Int? {
        tree()
        val q = text.trim().lowercase()
        return nodes.withIndex().mapNotNull { (i, p) ->
            val n = p.first
            if (editable && !n.isEditable) return@mapNotNull null
            val words = listOfNotNull(n.text?.toString(), n.contentDescription?.toString(), n.hintText?.toString()).map { it.trim().lowercase() }
            val s = when { words.any { it == q } -> 0; words.any { it.startsWith(q) } -> 2; words.any { q in it } -> 4; else -> return@mapNotNull null }
            (i + 1) to s + (if (n.isClickable || n.isEditable) 0 else 1)
        }.minByOrNull { it.second }?.first
    }

    /** Descriptions of everything visible with their numbers, for recipes that know an app. */
    @Synchronized fun described(): List<Pair<Int, String>> {
        tree()
        return nodes.withIndex().mapNotNull { (i, p) -> p.first.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { (i + 1) to it } }
    }

    suspend fun await(text: String, seconds: Int): Boolean {
        val end = android.os.SystemClock.uptimeMillis() + seconds.coerceIn(1, 15) * 1000
        while (android.os.SystemClock.uptimeMillis() < end) { if (find(text) != null) return true; delay(300) }
        return false
    }

    /** Scrolls until a text is visible. */
    suspend fun scrollTo(text: String, dir: String): Boolean {
        repeat(12) {
            if (find(text) != null) return true
            val before = synchronized(this) { nodes.map { it.first.text?.toString() to it.second } }
            if (!swipe(dir)) return false
            settle()
            tree()
            if (synchronized(this) { nodes.map { it.first.text?.toString() to it.second } } == before) return false
        }
        return false
    }

    suspend fun drag(x1: Int, y1: Int, x2: Int, y2: Int): Boolean = gesture(Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }, 600)

    suspend fun tap(n: Int?, x: Int?, y: Int?, long: Boolean): Boolean {
        if (locked()) return false
        val t = n?.let { node(it) }
        if (t != null && !long) {
            var c: AccessibilityNodeInfo? = t.first
            // Some apps put the touch area next to the text instead of around it.
            if (c?.isClickable == false) synchronized(this) { nodes.firstOrNull { it.first.isClickable && it.second == t.second }?.first }?.let { c = it }
            while (c != null && c?.isClickable == false) c = c?.parent
            if (c?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        }
        val px = t?.second?.centerX() ?: x ?: return false
        val py = t?.second?.centerY() ?: y ?: return false
        return gesture(Path().apply { moveTo(px.toFloat(), py.toFloat()) }, if (long) 700 else 60)
    }

    suspend fun swipe(dir: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
        val (a, b) = when (dir) {
            "up" -> (w / 2 to h * 0.25f) to (w / 2 to h * 0.75f)     // scroll content up = show what is above
            "down" -> (w / 2 to h * 0.75f) to (w / 2 to h * 0.25f)
            "left" -> (w * 0.2f to h / 2) to (w * 0.85f to h / 2)
            "right" -> (w * 0.85f to h / 2) to (w * 0.2f to h / 2)
            else -> return false
        }
        return gesture(Path().apply { moveTo(a.first, a.second); lineTo(b.first, b.second) }, 350)
    }

    fun type(text: String, n: Int?): Boolean {
        if (locked()) return false
        val t = n?.let { node(it)?.first } ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (t.isPassword) return false
        t.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return t.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
    }

    fun enter(): Boolean = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        ?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) ?: false

    fun key(name: String): Boolean = if (locked()) false else when (name) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        "enter" -> enter()
        else -> false
    }

    /** Waits until the window stops changing so the next look is not outdated. */
    suspend fun settle() {
        val start = android.os.SystemClock.uptimeMillis()
        delay(200)
        while (true) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastChange > 260 || now - start > 1600) return
            delay(60)
        }
    }

    companion object { @Volatile var instance: ControlService? = null; private set }
}
