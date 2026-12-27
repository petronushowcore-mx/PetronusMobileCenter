package mcc.core

import mcc.core.ui.WordBreak
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Detect a break inside a word. */
class WordBreakTest {
    private val t = "Automatic cleanup"
    @Test fun mid_word_detected() = assertTrue(WordBreak.midWord(t, listOf(t.length - 1, t.length)))
    @Test fun break_at_space_ok() = assertFalse(WordBreak.midWord(t, listOf(t.indexOf(' ') + 1, t.length)))
    @Test fun one_line_ok() = assertFalse(WordBreak.midWord(t, listOf(t.length)))
    @Test fun shrink_stops_at_min() { assertEquals(0.95f, WordBreak.next(1f)!!, 1e-4f); assertEquals(null, WordBreak.next(0.75f)) }
}
