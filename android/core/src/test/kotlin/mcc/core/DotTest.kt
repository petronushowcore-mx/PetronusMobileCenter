package mcc.core

import mcc.core.dot.DotEnd
import mcc.core.dot.DotLook
import mcc.core.dot.DotPanel
import mcc.core.dot.DotText
import mcc.core.dot.DotTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DotTest {
    @Test fun timerEndsOnceAtTotal() {
        val t = DotTimer(10_000); t.start(1000)
        assertFalse(t.tick(10_999)); assertEquals(1L, t.remainingMs(10_999))
        assertTrue(t.tick(11_000)); assertTrue(t.finished)
        assertFalse(t.tick(12_000)); assertEquals(0L, t.remainingMs(20_000))
    }
    @Test fun pauseStopsTime() {
        val t = DotTimer(10_000); t.start(0); t.pause(4000)
        assertFalse(t.tick(100_000)); assertEquals(6000L, t.remainingMs(100_000))
        t.start(100_000); assertFalse(t.tick(105_999)); assertTrue(t.tick(106_000))
    }
    @Test fun infinityNeverEnds() {
        val t = DotTimer.ofMinutes(0); t.start(0)
        assertTrue(t.infinite); assertNull(t.remainingMs(Long.MAX_VALUE / 2))
        assertFalse(t.tick(Long.MAX_VALUE / 2)); assertFalse(t.finished)
        assertEquals("∞", DotTimer.clock(null)); assertEquals("∞", DotTimer.label(0))
        assertEquals(60_000L * 7, DotTimer.ofMinutes(7).totalMs)
        assertEquals("1:05", DotTimer.clock(65_000))
    }
    @Test fun panelTapToggles() {
        val p = DotPanel(); assertFalse(p.visible(0))
        p.toggle(); assertTrue(p.visible(1000))
        assertTrue(p.visible(1000 + 60_000))                         // The panel has no automatic timeout.
        p.touch(70_000); assertTrue(p.visible(70_000))               // Slider and pause controls leave the panel visible.
        p.toggle(); assertFalse(p.visible(70_001))                   // Another tap hides it.
        p.toggle(); assertTrue(p.visible(0)); p.hide(); assertFalse(p.visible(0))
    }
    @Test fun twoSoftPulses5sApartNoSound() {
        assertEquals(listOf(0L, 5000L), DotEnd.pulseStarts())
        assertTrue(DotEnd.AMPLITUDES.filter { it > 0 }.all { it in 1..100 })
        assertFalse(DotEnd.SOUND)
    }
    @Test fun textsAndSize() {
        assertEquals("Sometimes you don't have to think. An idea comes on its own when you give it a point to land on.", DotText.INTRO)
        assertEquals("DoT - Direction of Thought. Focus your attention before recording.", DotText.SUB)
        assertEquals(8f, DotLook.clampSize(1f)); assertEquals(160f, DotLook.clampSize(999f))
    }
}
