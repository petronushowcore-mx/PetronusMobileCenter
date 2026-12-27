package mcc.app.debug

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import mcc.app.debug.cardcolor.CardColor
import mcc.app.debug.cardcolor.CardContrast
import mcc.app.debug.cardcolor.CardMuted
import mcc.app.debug.taskcard.Attempt
import mcc.app.debug.taskcard.AttemptOutcome
import mcc.app.debug.taskcard.PreviewTaskCard

// Read-only debug task card. Reply buttons do not write data.

private fun t(s: String?) = s?.take(16)?.replace('T', ' ')?.let { "$it UTC" } ?: "time unknown"

@Composable private fun Muted(s: String) = Text(s, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = LocalMutedAlpha.current))
/** Adjust muted text alpha to the backdrop, defaulting to 0.8. */
private val LocalMutedAlpha = androidx.compose.runtime.compositionLocalOf { CardMuted.MUTED_ALPHA }
@Composable private fun H(s: String) = Text(s, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

@Composable private fun Chip(s: String, strong: Boolean = false) = Surface(shape = MaterialTheme.shapes.small,
    color = if (strong) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
    Text(s, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
}

@Composable private fun AttemptRow(n: Int, a: Attempt, current: Boolean) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor =
        if (current) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Attempt $n  ·  ${a.attemptId}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (current) Chip("current", strong = true) else Chip("superseded")
            }
            Text("Assigned to ${a.executor ?: "invalid worker"}")
            Text("Started ${t(a.startedAt)}")
            Text("Last observed ${t(a.observedAt)}")
            Text("Outcome · ${a.outcome.ru}", fontWeight = FontWeight.SemiBold)
            a.note?.let { Muted(it) }
            a.acceptedBy?.let { Muted("Accepted by $it (independent reviewer)") }
            if (!current && a.outcome == AttemptOutcome.DONE_CLAIMED) Muted("An earlier result cannot close the current attempt.")
        }
    }
}

/** Select top, attempts, ask or result for screenshots. A null backdrop restores the task selection. */
@Composable
fun TaskPreviewScreen(card: PreviewTaskCard, section: String?, backdrop: CardColor? = null) {
    var chosen by remember(card.taskId) { mutableStateOf(TaskPreviewBackdrop.of(card.taskId)) }
    val b = backdrop ?: chosen
    val pick: (CardColor) -> Unit = { TaskPreviewBackdrop.pick(card.taskId, it); chosen = it }
    val tinted = b.argb != null
    val bg = b.argb?.let { Color(it) } ?: MaterialTheme.colorScheme.background
    // Choose dark or white text by WCAG contrast.
    val fg = b.argb?.let { Color(CardContrast.textOn(it)) } ?: MaterialTheme.colorScheme.onBackground
    val idx = when (section) { "attempts" -> 3; "ask" -> 4 + card.attempts.size; "result" -> 5 + card.attempts.size; else -> 0 }
    val st = rememberLazyListState(initialFirstVisibleItemIndex = idx)
    val cur = card.current
    // Surface supplies onBackground so titles remain legible on dark cards.
    Surface(Modifier.fillMaxSize(), color = bg, contentColor = fg) {
    androidx.compose.runtime.CompositionLocalProvider(LocalMutedAlpha provides (b.argb?.let { CardMuted.alphaOn(it) } ?: CardMuted.MUTED_ALPHA)) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = st,
        verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 16.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.small) {
                    Text("Task preview · simulated data · read only", Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium)
                }
                Text("Task card", style = MaterialTheme.typography.headlineSmall)
                Text(card.title, style = MaterialTheme.typography.titleLarge)
                Muted(card.taskId)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { Chip("status · ${card.status.ru}", strong = true); Chip("waiting_on: ${card.waitingOn.raw}") }
                Muted(card.waitingOn.ru)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CardColor.entries.forEach { x ->
                        Surface(onClick = { pick(x) }, shape = CircleShape, color = x.argb?.let { Color(it) } ?: MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(if (x == b) 3.dp else 1.dp, fg),
                            modifier = Modifier.size(32.dp).semantics { contentDescription = "background · ${x.ru}" }) {
                            if (x.argb == null) Box(contentAlignment = Alignment.Center) { Text("x", style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                }
                Muted("Background · ${b.ru} · shown on this screen only")
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                H("Acceptance")
                Text(if (card.acceptedNow) "An independent reviewer accepted the current attempt · ${cur?.acceptedBy}"
                     else "No independent acceptance for the current attempt.")
                Muted("The worker reports completion. A different reviewer accepts it.")
                card.problems.forEach { Muted("Issue · $it") }
            }
        }
        item { H("Attempts (${card.attempts.size})") }
        card.attempts.forEachIndexed { i, a -> item { AttemptRow(i + 1, a, a === cur) } }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val ask = card.ask
                H(ask?.kind?.ru?.replaceFirstChar { it.uppercase() } ?: "Question or blocker")
                if (ask == null) Muted("No open questions for you.") else Card(Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    border = if (tinted) BorderStroke(2.dp, fg) else null) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(ask.text)
                        Muted("To ${ask.addressee} · from attempt ${ask.fromAttempt ?: "?"} · ${t(ask.askedAt)}")
                        ask.holder?.let { Muted("Held by $it") }
                        ask.need?.let { Muted("Needed · $it") }
                        if (ask.options.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ask.options.forEach { OutlinedButton(onClick = {}, enabled = false) { Text(it) } }
                        }
                        Muted("Only you can decide. This preview does not save answers.")
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                H("Saved result")
                val r = card.result
                if (r == null) Muted("No result yet.") else {
                    if (r.ref == null) Text("Invalid link", color = if (tinted) fg else MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                    else Text(r.ref, style = MaterialTheme.typography.bodyMedium, color = if (tinted) fg else MaterialTheme.colorScheme.primary,
                        textDecoration = if (tinted) TextDecoration.Underline else null)
                    Muted("From attempt ${r.fromAttempt} · saved ${t(r.storedAt)}")
                    Muted(if (r.executorReleased) "Worker released. The result remains available at this link." else "Attempt still in progress.")
                    Muted("Link only. Terminal logs, source records and ideas stay private.")
                }
            }
        }
    }
    }
    }
}
