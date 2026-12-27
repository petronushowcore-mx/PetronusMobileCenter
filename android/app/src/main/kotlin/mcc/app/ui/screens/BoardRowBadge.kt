package mcc.app.ui.screens

import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.delay
import mcc.app.data.OurAgendaState
import mcc.core.agenda.AgendaRowAddress
import mcc.core.agenda.OurAgendaItem

internal data class BoardRowNotice(val sinceMs: Long, val unavailable: Boolean, val unresolved: Boolean)

internal fun OurAgendaState.notice(row: OurAgendaItem, stepId: String? = null): BoardRowNotice? {
    val anchor = row.anchor?.takeUnless { row.withheld || row.anchorAmbiguous } ?: return null
    if (stepId != null && row.plan?.step(stepId)?.withheld != false) return null
    val address = AgendaRowAddress(anchor, stepId)
    val board = boardRows.pending[address]
    val decisions = decisionRows.pending[address]
    val since = listOfNotNull(board, decisions).minOrNull() ?: return null
    return BoardRowNotice(since, board != null && boardReadFailed || decisions != null && decisionsReadFailed,
        address in boardRows.unresolved || address in decisionRows.unresolved)
}

@Composable
internal fun BoardRowBadge(notice: BoardRowNotice?) {
    if (notice == null) return
    val deadline = notice.sinceMs + mcc.core.agenda.AgendaRowSync.NORMAL_WAIT_MS
    var delayed by remember(deadline) { mutableStateOf(SystemClock.elapsedRealtime() >= deadline) }
    LaunchedEffect(deadline) {
        delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        delayed = true
    }
    val text = when {
        notice.unavailable -> "Change detected · new data unavailable"
        notice.unresolved -> "Change detected · check version"
        delayed -> "Change detected · update delayed"
        else -> "Change detected"
    }
    Text(text, Modifier.testTag("board-row-change"), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary)
}
