package mcc.app.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.NavBackStackEntry
import java.time.Instant
import kotlinx.coroutines.delay
import mcc.app.LocalApp
import mcc.app.data.OurAgendaRequest
import mcc.core.ui.BoardRoutes

// what the board “Agenda” and the screens it leads to share. The routes themselves are modules of
// mcc.core.ui.ModuleRegistry (BoardRoutes); a screen is opened with openRoute(nav, BoardRoutes.X) or, for a task,
// openRoute(nav, BoardRoutes.task(anchor)).

/**
 * the board checks itself while a screen of it is on view: every boardCheckSeconds (Settings), and at once on
 * entering or returning. With manual checks only the main board reads on entry.
 * the board's screens keep the same check going, so a request's answer arrives while the user looks at them.
 */
@Composable
internal fun BoardAutoRefresh(atOnce: Boolean = false) {
    val app = LocalApp.current
    val board = app.board
    val rev by app.settings.rev.collectAsState()
    val every = remember(rev) { app.settings.boardCheckSeconds }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) resumed = true
            else if (e == Lifecycle.Event.ON_PAUSE) resumed = false
        }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    LaunchedEffect(board, resumed, every) {
        if (!resumed) return@LaunchedEffect
        if (atOnce) board.refresh() else if (every > 0) board.refreshVisible()
        if (every > 0) while (true) { delay(every * 1000L); board.refreshVisible() }
    }
}

/** the anchor of the task a screen was opened for: the argument of the screen's own route ([BoardRoutes.TASK],
 *  [BoardRoutes.EDIT]). Inside the NavHost the owner of a screen is its own entry of the back stack. */
@Composable
internal fun boardAnchor(): String? =
    (androidx.compose.ui.platform.LocalLifecycleOwner.current as? NavBackStackEntry)?.arguments?.getString(BoardRoutes.ANCHOR)

/** the phone's clock for the countdown of the decisions held on it: it ticks every second, and only while one is held */
@Composable
internal fun boardNowMs(requests: List<OurAgendaRequest>): Long {
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(requests) { nowMs = System.currentTimeMillis() }
    val anyHeld = requests.any { it.state == "local" && (it.holdUntil ?: 0L) > nowMs }
    LaunchedEffect(anyHeld) { while (anyHeld) { delay(1000L); nowMs = System.currentTimeMillis() } }
    return nowMs
}

/** the time for the ages on a screen (the board's age, how long a question waits): renewed at the next deadline or within one minute */
@Composable
internal fun boardNow(deadlines: List<Instant> = emptyList()): Instant {
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(deadlines) {
        while (true) {
            val current = Instant.now()
            now = current
            val next = deadlines.filter { it.isAfter(current) }.minOrNull()
            val waitMs = next?.let { java.time.Duration.between(current, it).toMillis().coerceIn(1L, 60_000L) }
            delay(waitMs ?: 60_000L)
        }
    }
    return now
}

/** what one screen of the board hands to the next one it opens. It lives while the app does: a
 *  hand-over that was not taken is simply lost, and the screen opens as it always does. */
internal object BoardHandoff {
    /** Remember the chat type and name for a new auto-reply rule. */
    var rule: Pair<String, String>? = null
    /** the tab the screen of the decisions opens on (“Automatic reply log” asks for "auto") */
    var decisionsTab: String? = null

    fun takeRule(): Pair<String, String>? = rule.also { rule = null }
    fun takeTab(): String = (decisionsTab ?: "now").also { decisionsTab = null }
}
