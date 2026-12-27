package mcc.core.ui

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Calculates the animated background independently of the display.
 * Each frame combines three elements,
 * a drifting Perlin noise field, its contours drawn with marching squares, and a soft ring
 * spreading from each touch. Distances are in dp and elapsed time is in milliseconds.
 * The same size, moment and echoes always give the same frame.
 */
object EchoNoise {
    /** the site's permutation: a Lehmer shuffle from seed 42, doubled so that an index never has to wrap */
    private val perm: IntArray = run {
        val p = IntArray(256) { it }
        var s = 42L
        for (i in 255 downTo 1) {
            s = s * 16807L % 2147483647L
            val j = (s % (i + 1)).toInt()
            val t = p[i]; p[i] = p[j]; p[j] = t
        }
        IntArray(512) { p[it and 255] }
    }
    private val gx = doubleArrayOf(1.0, 1.0, -1.0, -1.0, 1.0, -1.0, 0.0, 0.0)
    private val gy = doubleArrayOf(1.0, -1.0, 1.0, -1.0, 0.0, 0.0, 1.0, -1.0)

    private fun fade(t: Double) = t * t * t * (t * (t * 6 - 15) + 10)
    private fun dot(g: Int, x: Double, y: Double) = gx[g] * x + gy[g] * y

    /** gradient noise, about -1..1, zero at every whole point */
    fun noise(x0: Double, y0: Double): Double {
        val fx = floor(x0); val fy = floor(y0)
        val xi = fx.toInt() and 255; val yi = fy.toInt() and 255
        val x = x0 - fx; val y = y0 - fy
        val u = fade(x); val v = fade(y)
        val a = perm[xi] + yi; val b = perm[xi + 1] + yi
        val top = dot(perm[a] and 7, x, y).let { it + u * (dot(perm[b] and 7, x - 1, y) - it) }
        val bottom = dot(perm[a + 1] and 7, x, y - 1).let { it + u * (dot(perm[b + 1] and 7, x - 1, y - 1) - it) }
        return top + v * (bottom - top)
    }

    /** [octaves] layers of the noise, each half as strong and 2.1 times finer than the one before */
    fun fbm(x: Double, y: Double, octaves: Int): Double {
        var v = 0.0; var a = 1.0; var f = 1.0; var m = 0.0
        repeat(octaves) { v += noise(x * f, y * f) * a; m += a; a *= 0.5; f *= 2.1 }
        return v / m
    }
}

/** one touch: where on the screen (dp) and when (ms on the background's clock) */
data class Echo(val x: Float, val y: Float, val t0: Long)

/**
 * The field over a screen of [width] x [height] dp, sampled every [cell] dp, and its [levels] isolines.
 * [fill] computes the grid for a moment, [lines] reads the isolines of that grid. One instance per screen size:
 * the arrays are reused, a frame allocates nothing.
 */
class EchoField(val width: Float, val height: Float, val cell: Float, val levels: Int = LEVELS) {
    init { require(width > 0f && height > 0f && cell > 0f && levels >= 2) { "Background size, spacing and line count must be positive" } }

    val cols = ceil(width / cell).toInt() + 1
    val rows = ceil(height / cell).toInt() + 1
    private val stride = cols + 1
    /** the field at the grid points of the last [fill]: rows + 1 lines of cols + 1 values */
    val values = FloatArray(stride * (rows + 1))
    /** how many floats [lines] can write for one level: at most two pieces in a cell, four numbers each */
    val maxFloats get() = cols * rows * 8

    fun at(i: Int, j: Int): Float = values[j * stride + i]

    /** the grid at moment [t]; [speed] scales the drift of the field (not the echoes: a ring lives its own 3 seconds) */
    fun fill(t: Long, echoes: List<Echo> = emptyList(), speed: Double = 1.0) {
        val ts = t * speed
        val drift = ts * DRIFT
        val live = alive(echoes, t)
        for (j in 0..rows) {
            val py = (j * cell).toDouble()
            for (i in 0..cols) {
                val px = (i * cell).toDouble()
                var v = EchoNoise.fbm(px * NS + drift, py * NS + drift * 0.6, 4) +
                    EchoNoise.fbm(px * NS * 0.4 - drift * 0.8, py * NS * 0.4 + drift * 0.5, 2) * 0.5 +
                    sin(px * 0.004 + ts * 0.0003) * cos(py * 0.0035 - ts * 0.0002) * 0.12
                for (e in live) v += ring(px, py, e, t)
                values[j * stride + i] = v.toFloat()
            }
        }
    }

    /**
     * the isolines of level [lv] in the last [fill]: x1, y1, x2, y2 of every piece, each multiplied by [scale]
     * (dp to px). Returns how many floats were written; [out] holds at least [maxFloats].
     */
    fun lines(lv: Int, out: FloatArray, scale: Float = 1f): Int {
        val thr = threshold(lv, levels)
        val step = cell.toDouble()
        var n = 0
        for (j in 0 until rows) {
            val y0 = j * step
            for (i in 0 until cols) {
                val k = j * stride + i
                val v0 = values[k].toDouble(); val v1 = values[k + 1].toDouble()
                val v2 = values[k + stride + 1].toDouble(); val v3 = values[k + stride].toDouble()
                var case = 0
                if (v0 >= thr) case = case or 8
                if (v1 >= thr) case = case or 4
                if (v2 >= thr) case = case or 2
                if (v3 >= thr) case = case or 1
                if (case == 0 || case == 15) continue
                val x0 = i * step
                for (edge in PIECES[case]) {
                    val x: Double; val y: Double
                    when (edge) {
                        0 -> { x = x0 + part(v0, v1, thr) * step; y = y0 }
                        1 -> { x = x0 + step; y = y0 + part(v1, v2, thr) * step }
                        2 -> { x = x0 + (1.0 - part(v2, v3, thr)) * step; y = y0 + step }
                        else -> { x = x0; y = y0 + (1.0 - part(v3, v0, thr)) * step }
                    }
                    out[n] = (x * scale).toFloat(); out[n + 1] = (y * scale).toFloat()
                    n += 2
                }
            }
        }
        return n
    }

    companion object {
        /** as many lines as the site draws */
        const val LEVELS = 14
        /** the scale of the noise: one cell of it is 200 dp wide */
        const val NS = 0.005
        /** how fast the field drifts: noise cells per ms */
        const val DRIFT = 0.00006
        /** a ring lives this long */
        const val ECHO_MS = 3000L
        /** how far a ring travels in its life, dp */
        const val ECHO_REACH = 260.0
        /** how high a fresh ring lifts the field */
        const val ECHO_GAIN = 0.32
        /** more touches than this at once: the oldest ring is dropped */
        const val MAX_ECHOES = 8

        /** marching squares: the edges (0 top, 1 right, 2 bottom, 3 left) each case joins, two edges to a piece */
        private val PIECES = arrayOf(
            intArrayOf(), intArrayOf(3, 2), intArrayOf(2, 1), intArrayOf(3, 1), intArrayOf(1, 0), intArrayOf(1, 0, 3, 2),
            intArrayOf(2, 0), intArrayOf(3, 0), intArrayOf(0, 3), intArrayOf(0, 2), intArrayOf(0, 1, 2, 3), intArrayOf(0, 1),
            intArrayOf(1, 3), intArrayOf(1, 2), intArrayOf(2, 3), intArrayOf())

        /** where between two corner values the line crosses the edge, 0..1 */
        private fun part(p: Double, q: Double, thr: Double): Double = if (abs(q - p) < 1e-5) 0.5 else (thr - p) / (q - p)

        /** the value line [lv] follows: the lines are spread evenly between -1.1 and 1.1 */
        fun threshold(lv: Int, levels: Int = LEVELS): Double = -1.1 + 2.2 * (lv + 1) / (levels + 1)
        /** 0 for the first line, 1 for the last: the colour and the strength of a line run between the two ends the theme gives */
        fun share(lv: Int, levels: Int = LEVELS): Float = lv.toFloat() / (levels - 1)
        /** every fourth line is the heavier one */
        fun heavy(lv: Int): Boolean = lv % 4 == 0

        /** what one echo adds at ([px], [py]) at moment [t]: a ring that widens and fades, and is gone after [ECHO_MS] */
        fun ring(px: Double, py: Double, e: Echo, t: Long): Double {
            val age = (t - e.t0) / ECHO_MS.toDouble()
            if (age < 0.0 || age >= 1.0) return 0.0
            val width = 30.0 + age * 60.0
            val off = abs(hypot(px - e.x, py - e.y) - age * ECHO_REACH)
            if (off >= width) return 0.0
            val f = 1.0 - off / width
            return f * f * (1.0 - age) * (1.0 - age) * ECHO_GAIN
        }

        /** the echoes still sounding at [t] */
        fun alive(echoes: List<Echo>, t: Long): List<Echo> = echoes.filter { t - it.t0 in 0 until ECHO_MS }

        /** a new touch joins the echoes that still sound; with more than [MAX_ECHOES] the oldest leaves */
        fun touched(echoes: List<Echo>, e: Echo): List<Echo> = (alive(echoes, e.t0) + e).takeLast(MAX_ECHOES)
    }
}

/** one coloured glow under the lines: its centre (dp) and its radius (dp) */
data class GlowSpot(val x: Float, val y: Float, val radius: Float)

object EchoGlow {
    /** glow number [i] at drift time [ts] (ms): each glow walks its own slow path over the screen */
    fun spot(i: Int, ts: Double, width: Float, height: Float): GlowSpot {
        val k = ts * 0.00004 * (1 + i * 0.37)
        return GlowSpot((width * (0.5 + 0.42 * sin(k * 1.3 + i * 2.1))).toFloat(),
            (height * (0.5 + 0.4 * cos(k * 0.9 + i * 1.7))).toFloat(), (280 + 90 * sin(k * 0.7 + i)).toFloat())
    }
}

/** when the background moves: the frame loop runs only for a living background, and then about 24 times a second */
object EchoClock {
    /** between two frames: about 24 a second (the site draws 25; a phone pays for every frame) */
    const val FRAME_MS = 42L
    /** the moment a still background stands on */
    const val STILL_MS = 0L

    /**
     * whether the frame loop runs: the theme's background is on ([live]), the user did not ask for less motion
     * ([calm]), the system does not remove animations ([systemStill]) and this is not a test harness ([harness]:
     * an endless animation never lets a Compose test come to rest)
     */
    fun runs(live: Boolean, calm: Boolean, systemStill: Boolean, harness: Boolean): Boolean =
        live && !calm && !systemStill && !harness

    /** the moment a frame is drawn for: a still background shows one and the same frame, however long the app runs */
    fun moment(runs: Boolean, elapsedMs: Long): Long = if (runs) elapsedMs else STILL_MS

    /** the clock after one more frame: real time, but never less than a frame and never a jump (a stalled loop does not leap) */
    fun next(elapsedMs: Long, passedMs: Long): Long = elapsedMs + passedMs.coerceIn(FRAME_MS, 4 * FRAME_MS)
}
