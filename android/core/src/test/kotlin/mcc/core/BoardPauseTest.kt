package mcc.core

import java.time.Instant
import mcc.core.agenda.OurAgendaItem
import mcc.core.board.BoardFilter
import mcc.core.board.BoardView
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.8.24: a task on a pause is off the board while its pause lasts, and stands among the paused. */
class BoardPauseTest {
    private val now = Instant.parse("2026-11-19T10:00:00Z")

    private fun item(anchor: String, kind: String = "user", pausedUntil: String? = null) =
        OurAgendaItem(anchor = anchor, title = "Task $anchor", kind = kind, clarify = false, executor = null, waits = null,
            quadrant = null, sha256 = "a".repeat(64), changedAt = null, date = null, anchorAmbiguous = false,
            suggestedQuadrant = null, product = null, chat = null, waitsForMe = null, issue = null, line = 1, pausedUntil = pausedUntil)

    // b: its pause ends at 11:00Z, an hour ahead of [now]; c: its pause ended a second before [now]; d is not the user's
    private val rows = listOf(item("a"), item("b", pausedUntil = "2026-11-19T12:00:00+01:00"),
        item("c", pausedUntil = "2026-11-19T10:59:59+01:00"), item("d", kind = "auto", pausedUntil = "2026-11-20T00:00:00Z"))

    @Test fun anItemOnAPauseIsNotAmongTheVisibleWhileItsPauseLasts() {
        assertEquals(listOf("a", "c"), BoardView.visible(rows, BoardFilter(), now).map { it.anchor })
    }

    @Test fun withoutAMomentThePauseIsNotLookedAt() {
        assertEquals(listOf("a", "b", "c"), BoardView.visible(rows, BoardFilter()).map { it.anchor })
    }

    @Test fun thePausedAreTheUsersItemsWhosePauseLasts() {
        assertEquals(listOf("b"), BoardView.paused(rows, now).map { it.anchor })
    }
}
