package mcc.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import mcc.app.ui.theme.Silver
import mcc.app.ui.theme.SilverDark
import mcc.app.ui.theme.SilverDim
import mcc.app.ui.theme.SilverShine
import mcc.core.ui.RingFrame
import mcc.core.ui.RingsGeometry
import mcc.core.ui.RingsMotion

/**
 * Compose Canvas draws the five silver gradient rings around an open center.
 * [frames] come from mcc.core.ui.RingsMotion (static IDLE when not recording). [margin] leaves room for the
 * largest animated scale and the glow.
 */
@Composable
fun RingsLogo(modifier: Modifier = Modifier, frames: List<RingFrame> = RingsMotion.IDLE, margin: Float = 1.14f) {
    Canvas(modifier) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val r = minOf(size.width, size.height) / 2f / margin
        val w = RingsGeometry.WIDTH * r
        val silver = Brush.linearGradient(
            listOf(SilverShine, Silver, SilverDim, Silver, SilverDark),
            start = Offset(c.x - r, c.y - r), end = Offset(c.x + r, c.y + r),
        )
        for (i in 0 until RingsGeometry.RINGS) {
            val f = frames.getOrElse(i) { RingFrame(1f, 1f, 0f) }
            val rr = RingsGeometry.centre(i) * r * f.scale
            if (f.glow > 0f) {
                // soft glow: three wider, fainter strokes under the ring
                for (k in 3 downTo 1) drawCircle(Silver.copy(alpha = f.glow * 0.16f * (4 - k)), radius = rr, center = c,
                    style = Stroke(width = w * (1f + k * 0.3f)))
            }
            drawCircle(silver, radius = rr, center = c, alpha = f.alpha, style = Stroke(width = w))
        }
    }
}
