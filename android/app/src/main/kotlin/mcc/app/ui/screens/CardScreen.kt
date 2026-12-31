package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import mcc.app.LocalApp
import mcc.app.ui.theme.Tokens
import mcc.core.exec.CardLabels
import mcc.core.exec.CardTask
import mcc.core.exec.Clarification
import mcc.core.exec.Span
import mcc.core.mcc.Eisenhower
import mcc.core.mcc.RuText

// ================================================================================================================
// “Meaning card” (MCC 3.1.9 mcc-card-1): what MCC understood from one record. Open clarifications are at
// the TOP; the user taps an option or types an answer (`card-answer --option=N | --text=... --by=user`). The app
// never edits the raw text, the facts or the tasks and never guesses; every answer stays in the card history.
// ================================================================================================================

@Composable
private fun L(text: String, muted: Boolean = true) = Text(RuText.clean(text), style = MaterialTheme.typography.bodySmall,
    color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)

private fun quotes(spans: List<Span>) = spans.filter { it.quote.isNotBlank() }.joinToString(" · ") { "“${it.quote}”" }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CardScreen(id: String, nav: androidx.navigation.NavHostController? = null) {
    val app = LocalApp.current
    val cards by app.exec.cards.collectAsState()
    LaunchedEffect(id) { app.exec.loadCard(id) }
    val reply = cards[id]
    val card = reply?.card
    var showRaw by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showBuckets by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Meaning card"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.exec.loadCard(id, byUser = true) }) { Icon(Icons.Filled.Refresh, "Refresh card") }
        }
        L("What MCC understood from the recording. MCC keeps the original text and asks about anything unclear.")
        // Offer Back, recording queue and Agenda navigation from a card.
        if (nav != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { if (!nav.popBackStack()) openRoute(nav, "voice") }) { Text(mcc.app.programs.Language.text("Back")) }
            OutlinedButton(onClick = { mcc.app.goTo(nav, "voice") }) { Text(mcc.app.programs.Language.text("Recording queue")) }
            OutlinedButton(onClick = { mcc.app.goTo(nav, "agenda") }) { Text(mcc.app.programs.Language.text("Agenda")) }
        }
        OpLine("card:$id")
        if (reply == null) L("Tap Refresh card to load the card from MCC.")
        reply?.composeError?.let { ErrorText("Card generation · $it") }
        if (reply != null && card == null) SectionCard("No card yet") {
            L("MCC has yet to create a card for this recording. It calls the server model once and checks word coverage.")
        }
        if (card != null) {
            val clars = card.clarificationsTopFirst
            if (clars.isNotEmpty()) SectionCard("Open questions · ${card.openCount} of ${clars.size}", tone = Tokens.quadrant("q3")) {
                clars.forEach { q -> ClarificationBlock(id, q) }
            }
            SectionCard("Summary") {
                L(card.gist ?: "no summary recorded", muted = false)
                card.deadlineText?.let { L("due $it", muted = false) }
                L("created by " + (CardLabels.PRODUCED_RU[card.producedKind] ?: card.producedKind ?: "unknown") +
                    (card.producedModel?.let { " ($it)" } ?: "") + (card.createdDisplay?.let { " · $it" } ?: ""))
                card.checks?.let { c ->
                    L("word coverage · " + (if (c.ok) "all words covered" else "uncovered words · ${c.uncovered}") +
                        (c.words?.let { " · words in recording · $it" } ?: ""))
                }
                card.warnings.forEach { L("warning · $it", muted = false) }
            }
            if (card.tasks.isNotEmpty()) SectionCard("Tasks (${card.tasks.size})") { card.tasks.forEach { TaskBlock(it) } }
            SuggestionsBlock(id, card)
            card.groups.filter { it.facts.isNotEmpty() }.forEach { g ->
                SectionCard(g.name) {
                    g.facts.forEach { f ->
                        L("• " + f.text + (f.quantity?.let { " - " + it.ru() } ?: "") + (if (f.needsClarification) " (awaiting clarification)" else ""), muted = false)
                    }
                }
            }
            // buckets (MCC 3.1.9.1) - collapsed; their words count as covered, they are not tasks or facts
            if (card.buckets.isNotEmpty()) SectionCard("Buckets (${card.buckets.size})") {
                L("Words intentionally left out of tasks and facts by the parser.")
                TextButton(onClick = { showBuckets = !showBuckets }) { Text(if (showBuckets) "Hide buckets" else "Show buckets") }
                if (showBuckets) card.buckets.forEach { b ->
                    L("• " + b.nameRu + (quotes(b.spans).takeIf { it.isNotEmpty() }?.let { ": $it" } ?: ""), muted = false)
                }
            }
            SectionCard("Original text") {
                TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "Hide original text" else "Show original text") }
                if (showRaw) {
                    L("Original transcript (unchanged)")
                    L(card.rawText, muted = false)
                    card.punctuatedText?.takeIf { it != card.rawText }?.let { L("With punctuation"); L(it, muted = false) }
                    L("punctuation · " + CardLabels.punctRu(card.punctState, card.punctReason))
                    card.rawSha256?.let { L("text fingerprint · " + it.take(12)) }
                }
            }
            SectionCard("Card history") {
                TextButton(onClick = { showHistory = !showHistory }) { Text((if (showHistory) "Hide history" else "Show history") + " (${card.history.size})") }
                if (showHistory) card.history.forEach { e -> L((e.display ?: e.at ?: "time unknown") + "  " + e.text, muted = false) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { app.exec.composeCard(id) }) { Text(if (card == null) "Create card" else "Regenerate") }
        }
        L("Regenerating keeps your previous answers to unchanged questions.")
        CardV080Panels(id)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskBlock(t: CardTask) {
    Text((t.n?.let { "$it. " } ?: "") + RuText.clean(t.title), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        t.quadrant?.let { InfoChip(Eisenhower.LABELS[it] ?: it, tone = Tokens.quadrant(it)) }
        if (t.priorityWords.isNotEmpty()) InfoChip("priority · " + t.priorityWords.joinToString(", "), tone = Tokens.quadrant("q1"))
        if (t.needsClarification) InfoChip("awaiting clarification", tone = Tokens.quadrant("q3"))
        t.targetAgent?.let { InfoChip("assignee · $it") }
    }
    t.items.forEach { i -> L("• " + i.name + (i.quantity?.let { " - " + it.ru() } ?: ""), muted = false) }
    if (t.after.isNotEmpty()) L("after " + t.after.joinToString(", "))
    quotes(t.spans).takeIf { it.isNotEmpty() }?.let { L("from recording · $it") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClarificationBlock(id: String, q: Clarification) {
    val app = LocalApp.current
    var edit by remember(q.id, q.status) { mutableStateOf(q.open) }
    var typed by rememberSaveable(q.id) { mutableStateOf("") }
    HorizontalDivider()
    Text(RuText.clean(q.question), style = MaterialTheme.typography.titleSmall)
    L(q.kindRu + (quotes(q.spans).takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") +
        (if (q.blocks.isNotEmpty()) " · related to " + q.blocks.joinToString(", ") else "") +
        (q.askedLineRu?.let { " · $it" } ?: ""))
    // agreement of the roles is shown visibly, the second role's wording and their kind names below
    if (q.agreement != null || q.kindsRu != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        q.agreementRu?.let { InfoChip(it, tone = Tokens.quadrant(if (q.agreement == "both") "q2" else "q3")) }
        q.kindsRu?.let { InfoChip(it) }
    }
    q.otherQuestion?.let { L(it.ru) }
    if (!q.open) {
        L("your answer · " + (q.answerText?.let { "“$it”" } ?: q.answerOption?.let { "option $it" } ?: "-") +
            (q.answeredDisplay?.let { " · $it" } ?: ""), muted = false)
        if (!edit) TextButton(onClick = { edit = true }) { Text(stringResource(R.string.ui_132)) }
    }
    if (edit) {
        if (q.options.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            q.options.forEachIndexed { k, o -> OutlinedButton(onClick = { app.exec.answerClarification(id, q.id, k + 1, null) }) {
                Text(if (q.optionNotInText(k + 1)) "$o · ${CardLabels.NOT_IN_TEXT}" else o) } }
        }
        if (q.notInText.isNotEmpty()) L("“${CardLabels.NOT_IN_TEXT}” means the parser suggested this option using words outside the recording.")
        OutlinedTextField(typed, { typed = it.take(500) }, label = { mcc.app.ui.screens.FieldLabel(CardLabels.OTHER_ANSWER) }, singleLine = false,
            modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { app.exec.answerClarification(id, q.id, null, typed.trim()) }, enabled = typed.isNotBlank()) { Text(stringResource(R.string.ui_79)) }
            if (!q.open) TextButton(onClick = { edit = false }) { Text(stringResource(R.string.ui_66)) }
        }
    }
}
