package mcc.core.dot

/** DoT (Direction of Thought) logic is independent of Android. */
object DotText {
    const val INTRO = "Sometimes you don't have to think. An idea comes on its own when you give it a point to land on."
    const val SUB = "DoT - Direction of Thought. Focus your attention before recording."
}

/** a session timer; [totalMs] == null is infinity. Time is fed from outside (monotonic ms), so tests need no clock. */
class DotTimer(val totalMs: Long?) {
    init { require(totalMs == null || totalMs > 0) { "Timer must be positive" } }
    private var elapsed = 0L
    private var startedAt: Long? = null
    var finished = false; private set
    val running get() = startedAt != null && !finished
    val infinite get() = totalMs == null

    fun start(now: Long) { if (!finished && startedAt == null) startedAt = now }
    fun pause(now: Long) { startedAt?.let { elapsed += now - it }; startedAt = null }
    fun elapsedMs(now: Long): Long = elapsed + (startedAt?.let { now - it } ?: 0L)
    /** remaining ms, null for infinity */
    fun remainingMs(now: Long): Long? = totalMs?.let { (it - elapsedMs(now)).coerceAtLeast(0L) }
    /** call on every tick; returns true exactly once - the moment the timer ends. Infinity never ends. */
    fun tick(now: Long): Boolean {
        if (finished || totalMs == null || startedAt == null) return false
        if (elapsedMs(now) >= totalMs) { elapsed = totalMs; startedAt = null; finished = true; return true }
        return false
    }

    companion object {
        /** the preset choices in settings, minutes; 0 = infinity */
        val PRESETS_MIN = listOf(5, 10, 15, 20, 30, 45, 60, 0)
        fun ofMinutes(min: Int): DotTimer = DotTimer(if (min <= 0) null else min * 60_000L)
        fun label(min: Int) = if (min <= 0) "∞" else "$min min"
        fun clock(ms: Long?): String = if (ms == null) "∞" else (ms / 1000).let { s -> "%d:%02d".format(s / 60, s % 60) }
    }
}

/** A tap toggles the slider and controls. The panel remains visible until another tap. */
class DotPanel {
    private var shown = false
    /** tap on the screen: hidden -> show, visible -> hide */
    fun toggle() { shown = !shown }
    /** taps on the panel controls (slider, pause) keep it as is */
    fun touch(@Suppress("UNUSED_PARAMETER") now: Long) {}
    fun visible(@Suppress("UNUSED_PARAMETER") now: Long = 0L): Boolean = shown
    fun hide() { shown = false }
}

/** timer end: no sound, two soft vibrations, the second 5 s after the first (DOT_END) */
object DotEnd {
    const val PULSE_MS = 60L
    const val GAP_MS = 5_000L
    const val AMPLITUDE = 70            // soft: of 255
    /** waveform timings: wait 0, pulse, silence until 5 s after the first pulse start, pulse */
    val TIMINGS = longArrayOf(0L, PULSE_MS, GAP_MS - PULSE_MS, PULSE_MS)
    val AMPLITUDES = intArrayOf(0, AMPLITUDE, 0, AMPLITUDE)
    /** When the timer ends, leave the screen open and vibrate only if haptics are enabled. */
    data class EndAction(val vibrate: Boolean, val closeScreen: Boolean)
    fun onEnd(haptics: Boolean): EndAction = EndAction(vibrate = haptics, closeScreen = false)
    /** start times of the pulses (ms from the end of the timer) */
    fun pulseStarts(t: LongArray = TIMINGS, a: IntArray = AMPLITUDES): List<Long> {
        var at = 0L; val out = mutableListOf<Long>()
        for (i in t.indices) { if (a[i] > 0) out += at; at += t[i] }
        return out
    }
    /** DoT never plays a sound: the screen has no sound path, this is the only signal */
    const val SOUND = false
}

/** DoT settings: colours and dot size */
object DotLook {
    const val MIN_DP = 8f
    const val MAX_DP = 160f
    const val DEFAULT_DP = 32f
    fun clampSize(dp: Float) = dp.coerceIn(MIN_DP, MAX_DP)
}

/** DoT fills the screen. Hide the top and bottom bars of the app scaffold on this route. */
object DotChrome {
    const val ROUTE = "dot"
    fun fullBleed(route: String?): Boolean = route == ROUTE
}
