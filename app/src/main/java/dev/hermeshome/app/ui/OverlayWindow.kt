package dev.hermeshome.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Phase
import dev.hermeshome.app.device.ControlService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The conversation as a glass card above other apps, so the agent can work there and still be talked to. */
class OverlayWindow(private val ctx: Context) : SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = saved.savedStateRegistry

    private val main = Handler(Looper.getMainLooper())
    private var wm = ctx.getSystemService(WindowManager::class.java)
    private var view: Dialog? = null
    private val job: Job

    init {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
        job = Hub.scope.launch {
            combine(Hub.voice, Hub.appInFront, Hub.agentBusy) { v, front, busy ->
                val talking = v.phase == Phase.LISTENING || v.phase == Phase.THINKING || v.phase == Phase.SPEAKING
                if (front) 0 else if (talking || busy != null) 2 else 1
            }.distinctUntilChanged().collectLatest { s ->
                when (s) { 2 -> main.post { add() }; 1 -> { delay(9000); main.post { hide() } }; else -> main.post { hide() } }
            }
        }
    }

    /** The overlay is decoration; whatever goes wrong must not take the assistant down. */
    private fun add() = runCatching { build() }.onFailure { Hub.note("Overlay: $it") }.let { }

    private fun build() {
        if (view != null) return
        // The accessibility layer also shows above apps that hide normal overlays, e.g. the system settings.
        val service = ControlService.instance
        if (service == null && !Settings.canDrawOverlays(ctx)) return
        val host: Context = service ?: ctx
        wm = host.getSystemService(WindowManager::class.java)
        val d = ctx.resources.displayMetrics.density
        val w = minOf(ctx.resources.displayMetrics.widthPixels - (24 * d).toInt(), (620 * d).toInt())
        val blur = wm.isCrossWindowBlurEnabled
        val dlg = Dialog(host, android.R.style.Theme_Translucent_NoTitleBar)
        val win = dlg.window ?: return
        win.setType(if (service != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        win.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        win.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        // Real blur only under the card; without it the card must be darker to stay readable.
        win.setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 34 * d; setColor(if (blur) 0x7A0E1219 else 0xE60E1219.toInt()); setStroke(d.toInt(), 0x38FFFFFF) })
        val v = ComposeView(host).apply { setContent { VoicePanel(floating = true) } }
        win.decorView.setViewTreeLifecycleOwner(this) // also creates the decor view, which the blur needs
        if (blur) win.setBackgroundBlurRadius((34 * d).toInt())
        win.decorView.setViewTreeSavedStateRegistryOwner(this)
        dlg.setContentView(v)
        dlg.setCancelable(false)
        runCatching {
            registry.currentState = Lifecycle.State.RESUMED
            dlg.show()
            win.setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
            win.attributes = win.attributes.apply { y = (28 * d).toInt() }
            view = dlg
        }.onFailure { Hub.note("Overlay: $it") }
    }

    private fun hide() {
        val v = view ?: return
        view = null
        registry.currentState = Lifecycle.State.CREATED
        runCatching { v.dismiss() }
    }

    fun remove() { job.cancel(); main.post { hide() } }
}
