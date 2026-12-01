package dev.hermeshome.bench

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * "black": black pixels at minimum brightness -> visible content, measured to the committed frame.
 * "panel": real screen off -> on (root if available, else wake lock).
 */
class DisplayActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var content: TextView
    private val times = JSONArray()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        content = TextView(this).apply { text = "22:30"; textSize = 96f; gravity = Gravity.CENTER; setTextColor(Color.WHITE) }
        setContentView(FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(content) })
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        if (intent.getStringExtra("mode") == "panel") panelRound(5) else blackRound(8)
    }

    private fun brightness(v: Float) { window.attributes = window.attributes.apply { screenBrightness = v } }

    private fun blackRound(left: Int) {
        if (left == 0) return end("display/black")
        content.visibility = View.INVISIBLE; brightness(0f)
        main.postDelayed({
            val t = SystemClock.elapsedRealtimeNanos()
            content.viewTreeObserver.registerFrameCommitCallback {
                times.put(round3((SystemClock.elapsedRealtimeNanos() - t) / 1e9))
                main.postDelayed({ blackRound(left - 1) }, 1500)
            }
            content.visibility = View.VISIBLE; brightness(0.5f)
        }, 2500)
    }

    private fun panelRound(left: Int) {
        val root = Root.available()
        val pm = getSystemService(PowerManager::class.java)
        thread {
            if (!root) return@thread runOnUiThread { times.put("kein Root: Bildschirm lässt sich nicht ausschalten"); end("display/panel") }
            repeat(left) {
                Root.sh("input keyevent 223") // SLEEP
                Thread.sleep(4000)
                val lock = Object(); var on = 0L
                val rx = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) = synchronized(lock) { on = SystemClock.elapsedRealtimeNanos(); lock.notifyAll() }
                }
                registerReceiver(rx, IntentFilter(Intent.ACTION_SCREEN_ON))
                val t = SystemClock.elapsedRealtimeNanos()
                @Suppress("DEPRECATION")
                val wl = pm.newWakeLock(PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "bench:wake")
                wl.acquire(3000)
                synchronized(lock) { if (on == 0L) lock.wait(2500) }
                val viaLock = on != 0L
                if (!viaLock) { Root.sh("input keyevent 224"); synchronized(lock) { if (on == 0L) lock.wait(3000) } }
                unregisterReceiver(rx)
                times.put(JSONObject().put("s", if (on == 0L) JSONObject.NULL else round3((on - t) / 1e9)).put("via", if (viaLock) "wakelock" else "root"))
                Thread.sleep(1500)
            }
            runOnUiThread { end("display/panel") }
        }
    }

    private fun end(job: String) {
        Env(this).append(job, "ok", JSONObject().put("times", times))
        finish()
    }
}

/** Glass card above every app; shows whether the ROM really blurs behind overlays. */
object GlassOverlay {
    fun show(ctx: Context): Boolean {
        val wm = ctx.getSystemService(WindowManager::class.java)
        val d = ctx.resources.displayMetrics.density
        val card = TextView(ctx).apply {
            text = "● Hermes hört zu …\n„Mach das Licht im Wohnzimmer aus“"
            textSize = 20f; setTextColor(Color.WHITE); setPadding((28 * d).toInt(), (24 * d).toInt(), (28 * d).toInt(), (24 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 32 * d; setColor(0x55101418); setStroke((1 * d).toInt(), 0x55FFFFFF) }
        }
        val lp = WindowManager.LayoutParams(
            (ctx.resources.displayMetrics.widthPixels * 0.92).toInt(), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_BLUR_BEHIND, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.BOTTOM; y = (48 * d).toInt(); blurBehindRadius = (40 * d).toInt() }
        wm.addView(card, lp)
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { wm.removeView(card) } }, 20_000)
        return wm.isCrossWindowBlurEnabled
    }
}
