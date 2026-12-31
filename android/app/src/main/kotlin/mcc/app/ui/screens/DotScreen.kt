package mcc.app.ui.screens

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import kotlinx.coroutines.delay
import mcc.app.LocalActions
import mcc.app.LocalApp
import mcc.core.dot.DotEnd
import mcc.core.dot.DotLook
import mcc.core.dot.DotPanel
import mcc.core.dot.DotText
import mcc.core.dot.DotTimer

/** The focus screen starts with instructions and settings before showing the dot. */
@Composable
fun DotScreen(nav: NavController) {
    val app = LocalApp.current
    var running by remember { mutableStateOf(false) }
    if (!running) DotIntro(onStart = { running = true }, onClose = { nav.popBackStack() })
    else DotSession(app.settings.dotWhiteOnBlack, app.settings.dotSizeDp, app.settings.dotMinutes,
        onBack = { running = false },
        onRecord = {
            // Use the same RecordRouter path as the home button.
            if (!nav.popBackStack("voice", false)) push(nav, "voice", single = true)
            it.record()
        })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DotIntro(onStart: () -> Unit, onClose: () -> Unit) {
    val s = LocalApp.current.settings
    var white by remember { mutableStateOf(s.dotWhiteOnBlack) }
    var size by remember { mutableFloatStateOf(s.dotSizeDp) }
    var min by remember { mutableIntStateOf(s.dotMinutes) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()
        .verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(DotText.INTRO, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Text(DotText.SUB, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        HorizontalDivider()
        Text(mcc.app.programs.Language.text("Color"), style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(white, { white = true; s.dotWhiteOnBlack = true }, { Text(mcc.app.programs.Language.text("White on black")) }, Modifier.testTag("dot_white"))
            FilterChip(!white, { white = false; s.dotWhiteOnBlack = false }, { Text(mcc.app.programs.Language.text("Black on white")) }, Modifier.testTag("dot_black"))
        }
        Text("Dot size · ${size.toInt()} dp", style = MaterialTheme.typography.titleSmall)
        Slider(size, { size = DotLook.clampSize(it) }, valueRange = DotLook.MIN_DP..DotLook.MAX_DP,
            onValueChangeFinished = { s.dotSizeDp = size })
        Text(mcc.app.programs.Language.text("Timer"), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DotTimer.PRESETS_MIN.forEach { m -> FilterChip(min == m, { min = m; s.dotMinutes = m }, { Text(DotTimer.label(m)) }) }
        }
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth().testTag("dot_start")) { Text(mcc.app.programs.Language.text("Start")) }
        // Full-screen mode needs its own exit.
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth().testTag("dot_close")) { Text(mcc.app.programs.Language.text("Close")) }
    }
}

@Composable
private fun DotSession(whiteOnBlack: Boolean, startSize: Float, minutes: Int, onBack: () -> Unit, onRecord: (mcc.app.AppActions) -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val act = LocalActions.current
    val app = LocalApp.current
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val timer = remember { DotTimer.ofMinutes(minutes).also { it.start(SystemClock.elapsedRealtime()) } }
    val panel = remember { DotPanel() }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var size by remember { mutableFloatStateOf(startSize) }
    var paused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            if (timer.tick(now)) {
                // Keep the screen open at timeout. Respect the vibration setting.
                val end = DotEnd.onEnd(app.settings.haptics)
                if (end.vibrate) dotEndVibrate(ctx)
                if (end.closeScreen) onBack()
            }
            delay(250)
        }
    }
    val bg = if (whiteOnBlack) Color.Black else Color.White
    val fg = if (whiteOnBlack) Color.White else Color.Black
    val show = panel.visible(now)
    Box(Modifier.fillMaxSize().background(bg).testTag("dot_session")
        .clickable(remember { MutableInteractionSource() }, null) { panel.toggle(); now = SystemClock.elapsedRealtime() }) {
        Box(Modifier.align(Alignment.Center).size(size.dp).background(fg, CircleShape))
        if (show) {
            Text(DotTimer.clock(timer.remainingMs(now)), color = fg, modifier = Modifier.align(Alignment.TopCenter).padding(16.dp))
            // Vertical size control on the right.
            Slider(size, { size = DotLook.clampSize(it); panel.touch(SystemClock.elapsedRealtime()) },
                valueRange = DotLook.MIN_DP..DotLook.MAX_DP,
                colors = SliderDefaults.colors(thumbColor = fg, activeTrackColor = fg, inactiveTrackColor = fg.copy(alpha = 0.3f)),
                modifier = Modifier.align(Alignment.CenterEnd).width(260.dp).offset(x = 110.dp)
                    .graphicsLayer { rotationZ = -90f }.testTag("dot_size_slider"))
            Row(Modifier.align(Alignment.BottomCenter).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val c = ButtonDefaults.outlinedButtonColors(contentColor = fg)
                OutlinedButton(enabled = !timer.finished, colors = c, onClick = {
                    val t = SystemClock.elapsedRealtime()
                    if (paused) timer.start(t) else timer.pause(t); paused = !paused; panel.touch(t)
                }) { Text(if (paused) "Next" else "Pause") }
                OutlinedButton(colors = c, onClick = onBack) { Text(mcc.app.programs.Language.text("Back")) }
                OutlinedButton(colors = c, onClick = { onRecord(act) }, modifier = Modifier.testTag("dot_record")) { Text(mcc.app.programs.Language.text("Start recording")) }
            }
        }
    }
}

/** At timeout use two gentle vibrations five seconds apart, without sound. */
fun dotEndVibrate(ctx: Context) {
    val v: Vibrator? = if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
    if (v == null || !v.hasVibrator()) return
    val e = if (v.hasAmplitudeControl()) VibrationEffect.createWaveform(DotEnd.TIMINGS, DotEnd.AMPLITUDES, -1)
        else VibrationEffect.createWaveform(DotEnd.TIMINGS, -1)
    v.vibrate(e)
}
