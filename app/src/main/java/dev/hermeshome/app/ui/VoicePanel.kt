package dev.hermeshome.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Phase
import dev.hermeshome.app.core.Voice
import dev.hermeshome.app.voice.TextTools
import dev.hermeshome.app.voice.VoiceService
import kotlinx.coroutines.delay

/** Shown while a conversation runs and a few seconds afterwards. */
@Composable
fun rememberVoiceVisible(v: Voice): Boolean {
    var linger by remember { mutableStateOf(false) }
    val active = v.phase == Phase.LISTENING || v.phase == Phase.THINKING || v.phase == Phase.SPEAKING
    LaunchedEffect(active, v.reply) {
        if (active) linger = true
        else if (linger) { delay(if (v.reply.length > 160) 14_000 else 8_000); linger = false }
    }
    return active || linger
}

/** Glass card with transcript, answer, current step and stop. `floating`: over other apps, blurred by the system. */
@Composable
fun VoicePanel(floating: Boolean, modifier: Modifier = Modifier) {
    val v by Hub.voice.collectAsState()
    val visible = rememberVoiceVisible(v)
    AnimatedVisibility(visible, modifier, enter = fadeIn() + slideInVertically(spring(0.8f, 380f)) { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
        VoiceCard(v, floating)
    }
}

@Composable
fun VoiceCard(v: Voice, floating: Boolean) {
    val level by Hub.level.collectAsState()
    val busy by Hub.agentBusy.collectAsState()
    val tint = v.speaker?.takeIf { it.level != "unknown" }?.let { Color(it.color) }
    val base = if (floating) Modifier else Modifier.glass(34.dp)
    Column(Modifier.fillMaxWidth().then(base).padding(20.dp).animateContentSize(spring(0.85f, 400f))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Orb(v.phase == Phase.LISTENING || v.phase == Phase.SPEAKING, v.phase == Phase.THINKING, level, 58.dp, tint)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                val who = v.speaker?.takeIf { it.level != "unknown" }
                T(when {
                    who != null -> who.name + if (who.level == "likely") " ?" else ""
                    v.phase == Phase.LISTENING -> "Ich höre zu"
                    v.phase == Phase.THINKING -> "Einen Moment"
                    else -> "Hermes"
                }, 14.sp, tint ?: C.dim, FontWeight.SemiBold)
                if (v.heard.isNotEmpty()) T(v.heard, 19.sp, if (v.heardFinal) C.text else C.dim, FontWeight.Medium, lines = 4)
                else if (v.phase == Phase.LISTENING) T("…", 19.sp, C.faint)
            }
            if (v.phase != Phase.IDLE) { Spacer(Modifier.width(8.dp)); StopButton() }
        }
        val step = busy ?: v.step
        if (step.isNotEmpty() && v.phase != Phase.IDLE) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon("hand", 16.dp, C.orange); Spacer(Modifier.width(8.dp)); T(step, 14.sp, C.orange, lines = 1)
        }
        if (v.reply.isNotEmpty() && v.phase != Phase.LISTENING) {
            Spacer(Modifier.height(12.dp))
            val sc = rememberScrollState()
            LaunchedEffect(v.reply) { sc.animateScrollTo(sc.maxValue) }
            Box(Modifier.heightIn(max = if (floating) 220.dp else 300.dp).verticalScroll(sc)) { T(TextTools.speakable(v.reply), 20.sp, C.text) }
        }
    }
}

@Composable
private fun StopButton() {
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).background(Color.White.copy(alpha = 0.16f)).clickable { VoiceService.instance?.assistant?.userStop() }, Alignment.Center) { Icon("stop", 20.dp, C.text) }
}
