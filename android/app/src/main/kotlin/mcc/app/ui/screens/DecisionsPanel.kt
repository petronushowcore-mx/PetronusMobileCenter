package mcc.app.ui.screens

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mcc.app.data.OurAgendaRequest
import mcc.app.data.hasDecisionAnswer
import mcc.app.data.isConfirmedWait
import mcc.core.agenda.DecisionItem
import mcc.core.agenda.OurAgendaDecisions
import mcc.core.agenda.OurAgendaItem
import mcc.core.mcc.RuText

/** “Awaiting your decision”: the chats' choice questions with the same options
 *  as in the chat. A single-choice question is answered with one tap; several questions or a multiple choice need
 *  “Reply”. The answer waits on the phone like every decision (10 s, “Withdraw”), then the computer gives it to the
 *  chat; a withheld question is answered in the chat itself.
 *  this list of whole cards is the screen of the decisions; the board shows the first question as such a card
 *  and the others as rows (BoardDecisions). [now]: the time to say how long each question waits (null: not said). */
@Composable
internal fun DecisionsPanel(decisions: OurAgendaDecisions?, requests: List<OurAgendaRequest>, nowMs: Long,
                            answer: (DecisionItem, List<List<Int>>) -> Unit, cancel: (String) -> Unit,
                            now: java.time.Instant? = null) {
    val items = decisions?.items.orEmpty()
    if (items.isEmpty()) return
    val byQid = remember(requests) { requests.filter { it.action == "decision" }.associateBy { it.anchor } }
    Column(Modifier.fillMaxWidth().testTag("decisions-list")
        .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val at = now ?: java.time.Instant.ofEpochMilli(nowMs)
        Text(decisionGroupTitle(items, at) + " · " + items.size, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        items.forEach { item -> DecisionCard(item, byQid[item.qid], nowMs, answer, cancel,
            now?.let { mcc.core.board.BoardText.waited(item.askedAt, it) }, now ?: java.time.Instant.ofEpochMilli(nowMs)) }
    }
}

internal class DecisionGroups(items: List<DecisionItem>, requests: List<OurAgendaRequest>, now: java.time.Instant) {
    val byQid = requests.filter { it.action == "decision" }.associateBy { it.anchor }
    val inChat = items.filter { !it.allowsPhoneAnswer(now) }
    private val onPhone = items.filter { it.allowsPhoneAnswer(now) }
    private val partition = onPhone.partition { byQid[it.qid]?.hasDecisionAnswer == true }
    val sent = partition.first
    val toAnswer = partition.second
    val confirmed = items.filter { it.isConfirmedWait(byQid[it.qid]) }
    val confirmedIds = confirmed.mapTo(mutableSetOf()) { it.qid }
    val waiting = confirmed + toAnswer.filter { it.qid !in confirmedIds }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun DecisionOverview(groups: DecisionGroups, nowMs: Long, now: java.time.Instant,
                              answer: (DecisionItem, List<List<Int>>) -> Unit, cancel: (String) -> Unit,
                              openRule: ((String, String) -> Unit)? = null, compactHiddenSources: Boolean = false,
                              tasks: List<OurAgendaItem> = emptyList(), openTask: ((String) -> Unit)? = null,
                              focusQid: String? = null, focusHandled: () -> Unit = {}) {
    val sourceDetail: @Composable (DecisionItem) -> Unit = { item ->
        val anchor = item.anchor
        val task = anchor?.let { value -> tasks.singleOrNull { it.anchor == value } }
        val visit: (() -> Unit)? = if (anchor != null && task != null && !task.withheld &&
            !task.anchorAmbiguous && openTask != null) ({ openTask(anchor) }) else null
        DecisionCard(item, groups.byQid[item.qid], nowMs, answer, cancel,
            mcc.core.board.BoardText.waited(item.askedAt, now), now, openTask = visit)
    }
    val (withdrawable, sent) = groups.sent.partition {
        val request = groups.byQid[it.qid]
        request?.state == "local" && (request.holdUntil ?: 0L) > nowMs
    }
    withdrawable.forEach { item -> key(item.qid) {
        DecisionCard(item, groups.byQid[item.qid], nowMs, answer, cancel,
            mcc.core.board.BoardText.waited(item.askedAt, now), now)
    } }
    val (hidden, otherSources) = groups.inChat.filter { it.qid !in groups.confirmedIds }.partition { compactHiddenSources && it.withheld }
    val (expiredSources, currentSources) = if (compactHiddenSources) emptyList<DecisionItem>() to otherSources
        else otherSources.partition { it.windowEnd?.let { end -> !end.isAfter(now) } == true }
    val sections = listOf("answer" to groups.toAnswer.filter { it.qid !in groups.confirmedIds }, "source" to currentSources,
        "expired-source" to expiredSources, "sent" to sent)
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val focusedRow = remember { BringIntoViewRequester() }
    LaunchedEffect(focusQid) {
        val qid = focusQid ?: return@LaunchedEffect
        if (qid in groups.confirmedIds) {
            open = null
            selected = qid
            focusedRow.bringIntoView()
        }
        focusHandled()
    }
    if (groups.confirmed.isNotEmpty()) {
        Text(mcc.app.programs.Language.text("Awaiting your reply"), style = MaterialTheme.typography.labelLarge)
        groups.confirmed.forEach { item -> key(item.qid) {
            val expanded = selected == item.qid
            val focusModifier = if (focusQid == item.qid) Modifier.bringIntoViewRequester(focusedRow) else Modifier
            val title = if (item.withheld) "Reply in the original chat"
                        else item.operatorSummary ?: mcc.core.board.BoardText.question(item).head
            TextButton(onClick = { open = null; selected = if (expanded) null else item.qid },
                modifier = Modifier.fillMaxWidth().then(focusModifier).testTag("decision-row-" + item.qid)
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }) {
                Column(Modifier.fillMaxWidth()) {
                    Text(decisionWho(item) + " · " + item.qid.takeLast(6), style = MaterialTheme.typography.labelMedium)
                    Text(title)
                }
            }
            if (expanded) {
                sourceDetail(item)
                if (openRule != null && item.allowsPhoneAnswer(now)) {
                    TextButton(onClick = { openRule(item.client, item.chat) }, modifier = Modifier.testTag("decision-rule-" + item.qid)) {
                        Text(mcc.app.programs.Language.text("Always reply this way…"))
                    }
                }
            }
        } }
    }
    for ((section, items) in sections) {
        if (items.isEmpty()) continue
        val expanded = open == section
        val sourceSection = section == "source" || section == "expired-source"
        val title = when (section) {
            "answer" -> "Reply here"
            "source" -> if (compactHiddenSources) "Check in chat" else "In original chats"
            "expired-source" -> "Expired reply windows"
            else -> "Sent replies"
        }
        val state = if (expanded) "Expanded" else "Collapsed"
        OutlinedButton(onClick = { open = if (expanded) null else section; selected = null },
            modifier = Modifier.fillMaxWidth().testTag("decision-group-" + section).semantics { stateDescription = state }) {
            val count = items.size
            val label = if (sourceSection && !compactHiddenSources) {
                "$count " + RuText.plural(count, "request", "requests", "requests")
            } else count.toString()
            Text("$title · $label")
        }
        if (!expanded) continue
        if (sourceSection && !compactHiddenSources) {
            key(section) {
                DecisionChatSources(items, selected, { selected = it }, sourceDetail)
            }
            continue
        }
        items.groupBy { it.client to it.sourceName }.forEach { (_, questions) ->
            Text(decisionWho(questions.first()) + " · " + questions.size, style = MaterialTheme.typography.labelLarge)
            questions.forEach { item -> key(item.qid) {
                val shown = selected == item.qid
                val action = when { shown -> "Collapse"; section == "answer" -> "Select reply"; section == "source" -> "Find in chat"; else -> "View reply" }
                val question = mcc.core.board.BoardText.question(item).head
                val description = if (shown) "Expanded" else "Collapsed"
                TextButton(onClick = { selected = if (shown) null else item.qid },
                    modifier = Modifier.fillMaxWidth().testTag("decision-row-" + item.qid).semantics { stateDescription = description }) {
                    val label = "$question · $action"
                    Text(if (compactHiddenSources) label else "$label · " + item.qid.takeLast(6),
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (shown) {
                    DecisionCard(item, groups.byQid[item.qid], nowMs, answer, cancel,
                        mcc.core.board.BoardText.waited(item.askedAt, now), now)
                    if (openRule != null && item.allowsPhoneAnswer(now)) {
                        TextButton(onClick = { openRule(item.client, item.chat) }, modifier = Modifier.testTag("decision-rule-" + item.qid)) {
                            Text(mcc.app.programs.Language.text("Always reply this way…"))
                        }
                    }
                }
            } }
        }
    }
    hidden.groupBy { it.client to it.sourceName }.entries.forEachIndexed { index, (source, questions) ->
        key(source) {
            val (clientCode, name) = source
            val client = clientCode.replaceFirstChar { it.uppercase() }
            val caption = name?.let { "$client · “$it”" } ?: "$client · Original chat title unavailable"
            val count = questions.size
            val noun = RuText.plural(count, "question", "questions", "questions")
            Column(Modifier.fillMaxWidth().testTag("decision-protected-source-$index")) {
                DecisionSourceRows(questions, "protected-$index", selected, { selected = it }, sourceDetail,
                    header = { Text("$caption · $count $noun in chat", style = MaterialTheme.typography.labelLarge) })
                if (name != null) CopyDecisionSource(client, name, name, "protected-$index")
            }
        }
    }
}

private const val CHAT_SOURCE_PAGE_SIZE = 8

@Composable
private fun DecisionChatSources(
    items: List<DecisionItem>,
    selected: String?,
    select: (String?) -> Unit,
    detail: @Composable (DecisionItem) -> Unit,
) {
    val sources = remember(items) { items.groupBy { it.client to it.sourceName }.entries.toList() }
    val named = sources.count { it.key.second != null }
    val nameCount = RuText.plural(named, "original chat", "original chats", "original chats")
    val summary = if (named == 0) "Original chat titles unavailable." else "$named $nameCount with a published title."
    Text(summary, style = MaterialTheme.typography.bodySmall)
    DecisionSourcePages(sources, "decision-source-pages") { index, source ->
        val (clientCode, name) = source.key
        val client = clientCode.replaceFirstChar { it.uppercase() }
        val questions = source.value
        val count = questions.size
        val noun = RuText.plural(count, "request", "requests", "requests")
        key(source.key) {
            BoardPanel(Modifier.testTag("decision-source-team-$index"), inner = true) {
                DecisionSourceRows(questions, index.toString(), selected, select, detail, header = {
                    Text(name ?: "Untitled chat", style = MaterialTheme.typography.titleSmall)
                    Text("$client · $count $noun", style = MaterialTheme.typography.bodySmall)
                })
                if (name != null) CopyDecisionSource(client, name, name, "chat-$index")
            }
        }
    }
}

@Composable
private fun DecisionSourceRows(
    questions: List<DecisionItem>, tag: String, selected: String?, select: (String?) -> Unit,
    detail: @Composable (DecisionItem) -> Unit, header: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth().testTag("decision-source-unknown-toggle-$tag")
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }) {
        Column(Modifier.fillMaxWidth()) {
            header()
            Text(if (expanded) "Hide requests" else "Show requests")
        }
    }
    if (!expanded) return
    val ordered = remember(questions) { questions.sortedBy { it.withheld } }
    DecisionSourcePages(ordered, "decision-source-question-pages-$tag") { _, item ->
        key(item.qid) {
            val shown = selected == item.qid
            TextButton(onClick = { select(if (shown) null else item.qid) },
                modifier = Modifier.fillMaxWidth().testTag("decision-row-" + item.qid)
                    .semantics { stateDescription = if (shown) "Expanded" else "Collapsed" }) {
                val title = if (item.withheld) "Question number · " + item.qid else mcc.core.board.BoardText.question(item).head
                Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (shown) detail(item)
        }
    }
}

@Composable
private fun <T> DecisionSourcePages(entries: List<T>, tag: String, show: @Composable (Int, T) -> Unit) {
    var index by rememberSaveable { mutableStateOf(0) }
    val last = (entries.lastIndex / CHAT_SOURCE_PAGE_SIZE).coerceAtLeast(0)
    val page = index.coerceIn(0, last)
    val start = page * CHAT_SOURCE_PAGE_SIZE
    for (i in start until minOf(start + CHAT_SOURCE_PAGE_SIZE, entries.size)) {
        show(i, entries[i])
    }
    if (last > 0) {
        Row(Modifier.fillMaxWidth().testTag(tag), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { index = page - 1 }, enabled = page > 0) { Text(mcc.app.programs.Language.text("Back")) }
            Text("${page + 1} of ${last + 1}", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { index = page + 1 }, enabled = page < last) { Text(mcc.app.programs.Language.text("Next")) }
        }
    }
}



@Composable
private fun DecisionSource(item: DecisionItem, openTask: (() -> Unit)?) {
    val name = item.sourceName
    val client = item.client.replaceFirstChar { it.uppercase() }
    Text(name?.let { "Original chat “$it”" } ?: "Original chat in $client",
        Modifier.testTag("decision-source-" + item.qid), style = MaterialTheme.typography.labelLarge)
    Text("Question number · " + item.qid, style = MaterialTheme.typography.bodySmall)
    if (openTask != null) {
        OutlinedButton(onClick = openTask, modifier = Modifier.testTag("decision-open-task-" + item.qid)) {
            Text(mcc.app.programs.Language.text("Open task"))
        }
    } else {
        Text(mcc.app.programs.Language.text("Give your Agenda the question number to find the request on the computer."),
            Modifier.testTag("decision-qid-help-" + item.qid), style = MaterialTheme.typography.bodySmall)
    }
    CopyDecisionSource(client, null, item.qid, item.qid)
}

@Composable
private fun CopyDecisionSource(client: String, name: String?, route: String, tag: String) {
    val ctx = LocalContext.current
    var result by remember(client, name, route) { mutableStateOf<String?>(null) }
    OutlinedButton(onClick = {
        val clipboard = ctx.getSystemService(android.content.ClipboardManager::class.java)
        result = try {
            checkNotNull(clipboard).setPrimaryClip(mcc.app.ui.SensitiveClipboard.clip(route))
            if (name == null) "Number copied. Open $client on your computer and give Agenda the question number."
            else "Title copied."
        } catch (_: SecurityException) { "Copy unavailable. Find the original chat in $client on your computer." }
          catch (_: IllegalStateException) { "Clipboard unavailable. Open $client on your computer." }
    }, modifier = Modifier.testTag("decision-copy-$tag")) {
        Text(if (name == null) "Copy question number" else "Copy chat title")
    }
    result?.let { Text(it, Modifier.testTag("decision-copy-result-$tag").semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall) }
}

internal fun decisionGroupTitle(items: List<DecisionItem>, now: java.time.Instant): String =
    if (items.any { !it.allowsPhoneAnswer(now) }) "Chat questions" else "Awaiting your decision"

internal fun decisionAge(item: DecisionItem, age: String, now: java.time.Instant): String = when {
    item.allowsPhoneAnswer(now) -> "waiting $age"
    age == "now" -> "request created just now"
    else -> "request created $age ago"
}

/** who asks: the kind of chat and its name come from the list itself: agent names are data, never literals in the code */
internal fun decisionWho(item: DecisionItem): String =
    item.client.replaceFirstChar { it.uppercase() } + (item.sourceName?.let { " · “$it”" } ?: "")

/** one question as a whole card with its options. [waited]: how long it has waited, in words (null: not said) */
@Composable
internal fun DecisionCard(item: DecisionItem, request: OurAgendaRequest?, nowMs: Long,
                          answer: (DecisionItem, List<List<Int>>) -> Unit, cancel: (String) -> Unit, waited: String? = null,
                          now: java.time.Instant = java.time.Instant.ofEpochMilli(nowMs), openTask: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().testTag("decision-" + item.qid), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(decisionWho(item), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (waited != null) Text(decisionAge(item, waited, now), Modifier.testTag("decision-waited-" + item.qid),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        var windowClosed by remember(item, now) { mutableStateOf(!item.allowsPhoneAnswer(now)) }
        LaunchedEffect(item, now) {
            val until = item.windowEnd
            if (item.allowsPhoneAnswer(now) && until != null) {
                kotlinx.coroutines.delay(java.time.Duration.between(now, until).toMillis().coerceAtLeast(1))
                windowClosed = true
            }
        }
        if (windowClosed || !item.allowsPhoneAnswer(now)) {
            if (item.withheld) Text(when (item.operatorWait) {
                "waiting" -> "Open the original chat to read and answer the question."
                "not_waiting" -> "The original chat no longer expects a reply."
                else -> "Filter hid the question. Check the reply status in the chat."
            }, style = MaterialTheme.typography.bodySmall)
            else item.questions.forEach { Text(it.question, style = MaterialTheme.typography.bodyMedium) }
            if (!item.withheld && item.answerState == "recorded") Text(mcc.app.programs.Language.text("Reply sent, awaiting confirmation"),
                Modifier.testTag("decision-recorded-" + item.qid), style = MaterialTheme.typography.labelLarge)
            if (item.operatorWait == "not_waiting") {
                if (!item.withheld) Text(mcc.app.programs.Language.text("The original chat no longer expects a reply."), style = MaterialTheme.typography.bodySmall)
            } else if (item.windowEnd?.let { !it.isAfter(now) } == true || windowClosed && item.allowsPhoneAnswer(now)) {
                Text(mcc.app.programs.Language.text("The MCC reply window expired."), style = MaterialTheme.typography.bodySmall)
            } else if (!item.withheld && item.answerState != "recorded") {
                Text(mcc.app.programs.Language.text("You can reply in the original chat."), style = MaterialTheme.typography.bodySmall)
            }
            DecisionSource(item, openTask)
            return@Column
        }
        val held = request != null && request.state == "local" && (request.holdUntil ?: 0L) > nowMs
        val sent = request != null && request.state in setOf("local", "queued", "delivered", "accepted")
        when {
            held -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sending reply in " + (((request!!.holdUntil ?: 0L) - nowMs + 999) / 1000) + " s", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { cancel(request.eventId) }) { Text(mcc.app.programs.Language.text("Cancel")) }
            }
            sent -> Text(mcc.app.programs.Language.text("Reply sent, awaiting the computer"), style = MaterialTheme.typography.bodySmall)
            request?.state == "applied" -> Text(mcc.app.programs.Language.text("Reply accepted for delivery to chat"), style = MaterialTheme.typography.bodySmall)
            request?.state == "conflict" -> Text("Question already closed" + (request.detail?.let { ": $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            request?.state == "rejected" -> Text("Reply rejected" + (request.detail?.let { ": $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (sent || request?.state == "applied") return@Column
        val picks = remember(item.qid, item.questions) { mutableStateListOf<Set<Int>>().apply { repeat(item.questions.size) { add(emptySet()) } } }
        val oneTap = item.questions.size == 1 && !item.questions[0].multiSelect
        item.questions.forEachIndexed { qi, q ->
            if (q.header.isNotBlank()) Text(q.header, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text(q.question, style = MaterialTheme.typography.bodyMedium, maxLines = 8, overflow = TextOverflow.Ellipsis)
            q.options.forEachIndexed { oi, option ->
                val chosen = oi in picks[qi]
                val pick = {
                    picks[qi] = if (q.multiSelect) (if (chosen) picks[qi] - oi else picks[qi] + oi) else setOf(oi)
                    if (oneTap) answer(item, listOf(listOf(oi)))
                }
                // the recommended option is filled too: a tick tells the user's own choice apart from the recommendation
                val label = (if (chosen) "✓ " else "") + option.label
                // the tag names the card too: two cards both have an option 0-0
                val tag = "decision-option-${item.qid}-$qi-$oi"
                if (option.recommended || chosen) Button(onClick = pick, modifier = Modifier.fillMaxWidth().testTag(tag)) {
                    Text(label, maxLines = 3, overflow = TextOverflow.Ellipsis)
                } else OutlinedButton(onClick = pick, modifier = Modifier.fillMaxWidth().testTag(tag)) {
                    Text(label, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (option.description.isNotBlank()) Text(option.description, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!oneTap) Button(onClick = { answer(item, picks.map { it.sorted() }) }, enabled = picks.all { it.isNotEmpty() },
            modifier = Modifier.testTag("decision-submit-" + item.qid)) { Text(mcc.app.programs.Language.text("Reply")) }
    }
}
