package mcc.app.ui.theme

import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import mcc.core.ui.Echo
import mcc.core.ui.EchoClock
import mcc.core.ui.EchoField
import mcc.core.ui.EchoGlow

// EchoField computes the contours and rings. This composable tracks time and touches
// and draws the current frame. The loop runs only while this screen is active.
// The theme controls grid spacing. Drawing is capped at about 24 frames per second.

/** true under Robolectric: there the background always stands still (an endless animation never lets a Compose test
 *  or the walk over the buttons come to rest) */
internal val underRobolectric: Boolean get() = Build.FINGERPRINT == "robolectric"

/**
 * The clock of the living background: one for the app, as the background is one. It stands on the still moment
 * until the frame loop runs; the loop moves it about 24 times a second and counts its frames.
 */
object BackdropClock {
    /** the moment the background is drawn for, ms */
    var time by mutableLongStateOf(EchoClock.STILL_MS)
        private set
    /** the rings of the touches */
    var echoes by mutableStateOf(emptyList<Echo>())
        private set
    /** frames the loop has drawn since the process started; it does not move while the background stands still */
    var frames = 0L
        private set

    /** the frame loop; it ends only when its coroutine is cancelled (the screen left, the background stopped) */
    suspend fun run() {
        var last = SystemClock.uptimeMillis()
        while (true) {
            delay(EchoClock.FRAME_MS)
            val now = SystemClock.uptimeMillis()
            time = EchoClock.next(time, now - last)
            last = now
            frames++
        }
    }

    /** a touch at ([x], [y]) dp sends its ring through the field */
    fun touch(x: Float, y: Float) { echoes = EchoField.touched(echoes, Echo(x, y, time)) }

    /** the background does not run: its clock goes to the moment the core's rule gives a background that stands
     *  ([EchoClock.moment]: one and the same frame, however long the app has run), and the rings are gone */
    fun still() { time = EchoClock.moment(runs = false, elapsedMs = time); echoes = emptyList() }
}

/**
 * The theme's background under the whole app and [content] over it: one for the app, placed at the root.
 * It moves only when the theme has a background, “Live background” is on, “Reduce motion” is off and the system does
 * not remove animations; otherwise it stands on one frame. A touch anywhere sends an echo through the field: the
 * event is only looked at on its way down to the buttons and never taken, so they work as before.
 * [covered]: the screen on view paints the whole window itself (the focus screen), so the background is neither
 * drawn nor moved under it.
 */
@Composable
fun LivingBackdrop(covered: Boolean = false, harness: Boolean = underRobolectric, content: @Composable () -> Unit) {
    val backdrop = Tokens.palette.backdrop.takeIf { !covered }
    val runs = EchoClock.runs(live = backdrop != null, calm = Look.calm, systemStill = Tokens.LocalReduceMotion.current, harness = harness)
    val owner = LocalLifecycleOwner.current
    var resumed by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) resumed = true else if (e == Lifecycle.Event.ON_PAUSE) resumed = false
        }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    // the frame loop lives only while the background moves and this screen is the active one
    LaunchedEffect(runs, resumed) { if (!runs) BackdropClock.still() else if (resumed) BackdropClock.run() }
    val density = LocalDensity.current.density
    val touch = if (!runs) Modifier else Modifier.pointerInput(density) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            BackdropClock.touch(down.position.x / density, down.position.y / density)
        }
    }
    Box(Modifier.fillMaxSize().then(touch)) {
        if (backdrop != null) {
            val painter = remember { BackdropPainter() }
            // its own layer: a new frame of the background repaints this layer, not the screen over it
            Canvas(Modifier.fillMaxSize().testTag("living_backdrop").graphicsLayer()) {
                painter.draw(this, backdrop, BackdropClock.time, BackdropClock.echoes)
            }
        }
        content()
    }
}

/** draws one frame: the page, the glows, the isolines; keeps its field and its buffers from frame to frame */
private class BackdropPainter {
    private var field: EchoField? = null
    private var buf = FloatArray(0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** [a] the share [k] of the way to [b], channel by channel, as the site mixes the two ends of its line */
    private fun mix(a: Color, b: Color, k: Float) =
        Color(a.red + (b.red - a.red) * k, a.green + (b.green - a.green) * k, a.blue + (b.blue - a.blue) * k)

    fun draw(scope: DrawScope, b: Backdrop, t: Long, echoes: List<Echo>) = with(scope) {
        drawRect(b.base)
        val w = size.width / density
        val h = size.height / density
        if (w <= 0f || h <= 0f) return@with
        val ts = t * b.speed.toDouble()
        b.glows.forEachIndexed { i, c ->
            val s = EchoGlow.spot(i, ts, w, h)
            drawRect(Brush.radialGradient(listOf(c, c.copy(alpha = 0f)), Offset(s.x * density, s.y * density), s.radius * density))
        }
        val f = field?.takeIf { it.width == w && it.height == h && it.cell == b.cell }
            ?: EchoField(w, h, b.cell).also { field = it; buf = FloatArray(it.maxFloats) }
        f.fill(t, echoes, b.speed.toDouble())
        drawIntoCanvas { canvas ->
            for (lv in 0 until f.levels) {
                val n = f.lines(lv, buf, density)
                if (n == 0) continue
                val k = EchoField.share(lv, f.levels)
                paint.color = mix(b.lineFrom, b.lineTo, k).copy(alpha = b.alphaFrom + (b.alphaTo - b.alphaFrom) * k * k).toArgb()
                paint.strokeWidth = (if (EchoField.heavy(lv)) 1.1f else 0.6f) * density
                canvas.nativeCanvas.drawLines(buf, 0, n, paint)
            }
        }
    }
}
