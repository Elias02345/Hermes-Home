package dev.hermeshome.app.ui

import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.core.Screen
import dev.hermeshome.app.net.HermesClient
import dev.hermeshome.app.net.Weather
import dev.hermeshome.app.voice.VoiceService
import kotlinx.coroutines.delay
import kotlin.math.ln

class MainActivity : ComponentActivity() {
    private val pairLink = mutableStateOf<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        read(intent)
        setContent { Root() }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); read(intent) }

    /** hermeshome://pair?url=ws://host:8655&code=ABCD-EFGH */
    private fun read(i: Intent?) {
        val u = i?.data ?: return
        if (u.scheme == "hermeshome") pairLink.value = (u.getQueryParameter("url") ?: "") to (u.getQueryParameter("code") ?: "")
    }

    override fun onResume() {
        super.onResume()
        Hub.appInFront.value = true
        Hub.agentBusy.value = null
        VoiceService.start(this)
        HermesClient.hello() // the screen may have been turned
        Weather.start()
    }

    override fun onPause() { super.onPause(); Hub.appInFront.value = false }

    private fun immersive(on: Boolean) {
        val c = window.insetsController ?: return
        c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) c.hide(WindowInsets.Type.systemBars()) else c.show(WindowInsets.Type.systemBars())
    }

    private fun light(v: Float) { window.attributes = window.attributes.apply { screenBrightness = v } }

    /** Approving needs the fingerprint or PIN if the device has one. */
    private fun decide(yes: Boolean) {
        if (!yes || !getSystemService(KeyguardManager::class.java).isDeviceSecure) return HermesClient.approve(yes)
        BiometricPrompt.Builder(this).setTitle("Hermes freigeben").setDescription(Hub.approval.value?.text.orEmpty())
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
            .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult?) = HermesClient.approve(true)
            })
    }

    @Composable
    private fun Root() {
        val p = prefs()
        val screen by Hub.screen.collectAsState()
        val lux by Hub.lux.collectAsState()
        var page by remember { mutableStateOf(if (Prefs.setupDone) "home" else "setup") }
        val link = pairLink.value
        LaunchedEffect(link) { if (link != null && page == "home") page = "settings" }
        LaunchedEffect(p.landscapeLock) {
            requestedOrientation = when (p.landscapeLock) { 1 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; 2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE; else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER }
        }
        val state = if (page == "home") screen else Screen.ACTIVE
        LaunchedEffect(page) { immersive(page == "home") }
        val step = (ln(lux.coerceAtLeast(0f) + 1.0) * 4).toInt()
        LaunchedEffect(state, step, p.brightness) {
            light(when (state) {
                Screen.ACTIVE -> if (p.brightness >= 0) p.brightness.coerceAtLeast(0.01f) else if (lux < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else (0.12f + 0.11f * ln(lux + 1f)).coerceIn(0.12f, 1f)
                // As dark as possible while still readable in a bright room.
                Screen.AMBIENT -> if (lux > 400) 0.12f else if (lux > 120) 0.05f else 0.01f
                else -> 0f
            })
        }
        var minute by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (true) { delay(60_000); minute++ } }
        val shift = remember(minute) { listOf(0 to 0, 6 to 3, 10 to -5, 3 to -9, -5 to -6, -10 to 2, -6 to 8, 2 to 10)[minute % 8] }

        Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            awaitEachGesture {
                // A touch on the dark screen only wakes it.
                val e = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val wake = Hub.screen.value != Screen.ACTIVE
                Hub.poke()
                if (wake) { e.consume(); do { val ev = awaitPointerEvent(PointerEventPass.Initial); ev.changes.forEach { it.consume() } } while (ev.changes.any { it.pressed }) }
            }
        }) {
            Crossfade(state, animationSpec = tween(if (state == Screen.ACTIVE) 220 else 900), label = "screen") { s ->
                when (s) {
                    Screen.ACTIVE -> Active(page, shift) { page = it }
                    Screen.AMBIENT -> Ambient(shift)
                    Screen.NIGHT -> Night(p.nightClock, shift)
                    Screen.BLACK -> Box(Modifier.fillMaxSize().background(Color.Black))
                }
            }
            Ringing()
            ApprovalDialog { yes -> decide(yes) }
        }
    }

    @Composable
    private fun Active(page: String, shift: Pair<Int, Int>, go: (String) -> Unit) {
        val back = rememberLayerBackdrop()
        Quality.Watch()
        val v by Hub.voice.collectAsState()
        Box(Modifier.fillMaxSize()) {
            Aurora(Modifier.layerBackdrop(back), v.speaker?.takeIf { it.level != "unknown" }?.let { Color(it.color) } ?: C.violet)
            CompositionLocalProvider(LocalGlass provides back) {
                when (page) {
                    "setup" -> Setup(pairLink.value) { Prefs.setupDone = true; go("home") }
                    "settings" -> { BackHandler { go("home") }; Settings(pairLink.value, { pairLink.value = null }) { go("home") } }
                    else -> {
                        BackHandler { }
                        Box(Modifier.offset((shift.first / 4).dp, (shift.second / 4).dp)) { Dashboard { go("settings") } }
                        DrawingBox(Modifier.safeDrawingPadding().padding(12.dp, 12.dp, 12.dp, 84.dp))
                        VoicePanel(false, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().widthIn(max = 720.dp).padding(16.dp, 0.dp, 16.dp, 88.dp))
                    }
                }
            }
        }
    }
}
