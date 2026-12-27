package mcc.core

import mcc.core.v080.RestoreConfirm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Restoration requires confirmation by default. */
class RestoreConfirmTest {
    @Test fun default_asks_and_restores_only_after_yes() {
        assertFalse(RestoreConfirm.DEFAULT_NO_CONFIRM)
        var restored = 0; var asked: (() -> Unit)? = null
        RestoreConfirm.gate(RestoreConfirm.DEFAULT_NO_CONFIRM, "x", { _, r -> asked = r }) { restored++ }
        assertEquals(0, restored)                       // Verify that skipping the prompt cannot silently restore an item.
        assertTrue(asked != null)
        asked!!(); assertEquals(1, restored)
    }

    @Test fun tick_on_restores_without_question() {
        var restored = 0
        RestoreConfirm.gate(true, "x", { _, _ -> error("there should be no prompt") }) { restored++ }
        assertEquals(1, restored)
    }
}
