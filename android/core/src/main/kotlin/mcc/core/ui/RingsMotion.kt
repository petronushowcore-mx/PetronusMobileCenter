package mcc.core.ui

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The UI draws five concentric rings from these dimensions.
 * Relative to the outer radius, the ring radii are 1, 0.8, 0.6, 0.4 and 0.2.
 * Each ring has a width of about 0.09, leaving the center open.
 */
object RingsGeometry {
    const val RINGS = 5
    const val WIDTH = 0.09f
    /** outer edge radius of ring i (0 = innermost), as a fraction of the logo radius */
    fun outer(i: Int): Float = (i + 1f) / RINGS
    /** stroke centre radius (for Canvas drawCircle with Stroke) */
    fun centre(i: Int): Float = outer(i) - WIDTH / 2f
}

object Levels {
    const val FLOOR_DB = -55f
    const val RANGE_DB = 45f

    /** 16-bit PCM -> 0..1 via dBFS: -55 dBFS and below = 0, -10 dBFS and above = 1 */
    fun fromPcm(buf: ShortArray, n: Int = buf.size): Float {
        if (n <= 0) return 0f
        var sum = 0.0
        for (k in 0 until n) { val v = buf[k].toDouble(); sum += v * v }
        val rms = sqrt(sum / n)
        if (rms < 1.0) return 0f
        val db = 20.0 * log10(rms / 32768.0)
        return fromDb(db.toFloat())
    }

    fun fromDb(db: Float): Float = ((db - FLOOR_DB) / RANGE_DB).coerceIn(0f, 1f)
}

/** Fast attack, slow release: the rings jump with a syllable and settle softly. */
class LevelSmoother(private val attack: Float = 0.6f, private val release: Float = 0.12f) {
    var value = 0f; private set
    fun push(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        val k = if (t > value) attack else release
        value += (t - value) * k
        return value
    }
    fun reset() { value = 0f }
}

/** Keeps recent (time, level) samples so ring i can show the level of [delayMs]*i ago: a wave going outward. */
class LevelHistory(private val keepMs: Long = 1000) {
    private val t = ArrayDeque<Long>(); private val v = ArrayDeque<Float>()
    fun add(nowMs: Long, level: Float) {
        t.addLast(nowMs); v.addLast(level)
        while (t.isNotEmpty() && nowMs - t.first() > keepMs) { t.removeFirst(); v.removeFirst() }
    }
    /** latest sample at or before [atMs]; 0 when nothing that old */
    fun at(atMs: Long): Float {
        var r = 0f
        for (k in t.indices) { if (t[k] <= atMs) r = v[k] else break }
        return r
    }
    fun clear() { t.clear(); v.clear() }
}

data class RingFrame(val scale: Float, val alpha: Float, val glow: Float)

object RingsMotion {
    const val DELAY_MS = 70L

    /** idle: static, every ring scale 1, no glow */
    val IDLE = List(RingsGeometry.RINGS) { RingFrame(1f, 1f, 0f) }

    /** level of ring i (0 = innermost) given the history: inner rings react first, outer ones later */
    fun ringLevel(h: LevelHistory, nowMs: Long, i: Int): Float = h.at(nowMs - i * DELAY_MS)

    fun frame(i: Int, level: Float): RingFrame {
        val l = level.coerceIn(0f, 1f)
        val amp = 0.10f - i * 0.012f
        return RingFrame(scale = 1f + l * amp, alpha = 0.75f + 0.25f * l, glow = 0.15f + 0.6f * l)
    }

    fun frames(recording: Boolean, h: LevelHistory, nowMs: Long): List<RingFrame> =
        if (!recording) IDLE else List(RingsGeometry.RINGS) { i -> frame(i, ringLevel(h, nowMs, i)) }
}
