package mcc.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import mcc.app.data.OurAgendaRequest
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.DecisionItem
import mcc.core.agenda.OurAgendaDecisions
import mcc.core.agenda.OurAgendaItem
import mcc.core.board.BoardFilter
import mcc.core.board.BoardGrouping
import mcc.core.board.BoardLook
import mcc.core.board.BoardText
import mcc.core.board.BoardView
import mcc.core.ui.FilterPanel

// Agenda panels, rows, selectors and filters use colors from the Material scheme and theme tokens.

private val panelShape = RoundedCornerShape(12.dp)
private val rowShape = RoundedCornerShape(10.dp)

/** the fill of the board's panels and rows: one place, so that a theme has one place to change it.
 *  over a theme's living background the fill is as dense as the theme says (Tokens.panel), solid without one */
@Composable
private fun boardFill(): Color = Tokens.panel(MaterialTheme.colorScheme.surfaceContainer)

/** a panel of the board. [urgent]: what holds the work right now (an amber edge); [inner]: a panel inside a panel. */
@Composable
internal fun BoardPanel(modifier: Modifier = Modifier, urgent: Boolean = false, inner: Boolean = false,
                        content: @Composable ColumnScope.() -> Unit) {
    val fill = when {
        urgent -> Tokens.Amber.copy(alpha = 0.06f)
        inner -> Tokens.row(MaterialTheme.colorScheme.surface)
        else -> boardFill()
    }
    val line = if (urgent) Tokens.Amber.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
    Column(modifier.fillMaxWidth().background(fill, panelShape).border(1.dp, line, panelShape)
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** A row that leads somewhere: an icon, a title, a line under it, a value on the right and a chevron. [subTail] is the
 *  end of the line that is never cut off (the number of options of a question); [subLines] is how many lines the
 *  line under the title may take. */
@Composable
internal fun BoardListRow(icon: ImageVector, title: String, sub: String?, value: String?, modifier: Modifier = Modifier,
                          valueColor: Color? = null, iconTint: Color? = null, subTail: String? = null, subLines: Int = 1,
                          onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 52.dp).clip(rowShape).background(boardFill())
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, rowShape).clickable(role = Role.Button, onClick = onClick)
        .padding(start = 12.dp, top = 6.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = iconTint ?: MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Row {
                Text(sub, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = subLines, overflow = TextOverflow.Ellipsis)
                if (subTail != null) Text(" · $subTail", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
            }
        }
        if (value != null) Text(value, style = MaterialTheme.typography.labelLarge,
            color = valueColor ?: MaterialTheme.colorScheme.primary, maxLines = 1, softWrap = false)
        Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** a small mark on a card or in a panel: its tone as a pale fill and as the colour of the words */
@Composable
internal fun BoardPill(text: String, tone: Color, modifier: Modifier = Modifier) =
    Text(text, modifier.background(tone.copy(alpha = 0.16f), RoundedCornerShape(11.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall, color = tone)

/** the heading of a group of cards inside a window of the board: small capitals for the eye, the name as it is for a
 *  screen reader and for whoever looks for it */
@Composable
internal fun BoardLaneGroup(name: String) {
    Text(name.uppercase(), Modifier.padding(start = 2.dp, end = 2.dp, top = 3.dp).testTag("board-lane-group")
        .clearAndSetSemantics { text = AnnotatedString(name) },
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = 0.5.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** one choice of several in a row. The chosen segment is not a button: pressing it again would change nothing. */
@Composable
internal fun BoardSegments(options: List<Pair<String, String>>, selected: String, tag: String, modifier: Modifier = Modifier,
                           onPick: (String) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val line = MaterialTheme.colorScheme.outline
    Row(modifier.fillMaxWidth().height(36.dp).clip(shape).border(1.dp, line, shape)) {
        options.forEachIndexed { index, (key, label) ->
            val on = key == selected
            Box(Modifier.weight(1f).fillMaxHeight()
                .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .selectable(selected = on, enabled = !on, role = Role.Tab) { onPick(key) }.testTag("$tag-$key"),
                contentAlignment = Alignment.Center) {
                Text(label, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                    color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (index < options.lastIndex) Box(Modifier.width(1.dp).fillMaxHeight().background(line))
        }
    }
}

/** a choice from a list: “All” (null) and the values from the data. With nothing to choose from it is not a button. */
@Composable
internal fun BoardSelect(label: String, value: String?, choices: List<String>, tag: String, modifier: Modifier = Modifier,
                         none: String = "All", onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            // with nothing to choose from the select is pale and takes no press: it must not look like a working one
            val enabled = choices.isNotEmpty() || value != null
            Row(Modifier.fillMaxWidth().height(40.dp).alpha(if (enabled) 1f else 0.45f).clip(shape)
                .border(1.dp, MaterialTheme.colorScheme.outline, shape)
                .clickable(enabled = enabled, role = Role.DropdownList, onClickLabel = label) { open = true }
                .padding(start = 12.dp, end = 4.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
                Text(value ?: none, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 280.dp)) {
                DropdownMenuItem(text = { Text(none) }, onClick = { onPick(null); open = false })
                choices.forEach { choice -> DropdownMenuItem(text = { Text(choice) }, onClick = { onPick(choice); open = false }) }
            }
        }
    }
}

/** the four quadrants as buttons, two in a row; with [current] set, the way back to “Unsorted” too */
@Composable
internal fun QuadrantButtons(current: String?, move: (String) -> Unit) {
    for (pair in boardQuadrants.entries.chunked(2)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for ((id, label) in pair) OutlinedButton(onClick = { move(id) }, enabled = current != id, modifier = Modifier.weight(1f)) {
                Text("$id · $label", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            }
        }
    }
    if (current != null) TextButton(onClick = { move("none") }) { Text(mcc.app.programs.Language.text("Move to Unsorted")) }
}

/**
 * “Awaiting your decision” stands first on the board: it is what holds the work right now. The first
 * question is a whole card with its options ([DecisionCard], answered right here); the others are rows (who asks, the
 * beginning of the question and what there is to choose from, how long it waits) that lead to the screen of the
 * decisions, as “All” does. With no question the panel is one line. [autoAnswerLine]: the state of the auto-answer in
 * words, shown when it is on (null: no line); it leads to the screen of the auto-answer.
 */
@Composable
internal fun BoardDecisions(decisions: OurAgendaDecisions?, requests: List<OurAgendaRequest>, nowMs: Long, now: Instant,
                            answer: (DecisionItem, List<List<Int>>) -> Unit, cancel: (String) -> Unit, openAll: () -> Unit,
                            autoAnswerLine: String? = null, openAutoAnswer: () -> Unit = {},
                            tasks: List<OurAgendaItem> = emptyList(), openTask: ((String) -> Unit)? = null,
                            focusQid: String? = null, focusHandled: () -> Unit = {}) {
    val items = decisions?.items.orEmpty()
    if (items.isEmpty()) {
        Row(Modifier.fillMaxWidth().testTag("board-decisions").background(boardFill(), rowShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, rowShape).padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("No decisions pending"), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = openAll, modifier = Modifier.testTag("board-decisions-all")) { Text(mcc.app.programs.Language.text("All")) }
        }
        return
    }
    val groups = DecisionGroups(items, requests, now)
    BoardPanel(Modifier.testTag("board-decisions"), urgent = groups.waiting.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Chat questions"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = openAll, modifier = Modifier.testTag("board-decisions-all")) { Text(mcc.app.programs.Language.text("All")) }
        }
        DecisionOverview(groups, nowMs, now, answer, cancel, tasks = tasks, openTask = openTask,
            focusQid = focusQid, focusHandled = focusHandled)
        if (autoAnswerLine != null) Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = openAutoAnswer)
            .testTag("board-decisions-auto").padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Filled.AutoMode, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(autoAnswerLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Filters toggles the filter panel. Organize opens the batch and shows the unsorted count.
 * Task opens the creation dialog. Narrow screens retain the labels and hide the icons. */
@Composable
internal fun BoardActions(filterCount: Int, filtersOpen: Boolean, unsorted: Int, canBatch: Boolean,
                          onFilters: () -> Unit, onBatch: () -> Unit, onCreate: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("board-actions")) {
        val icons = maxWidth >= 380.dp
        val pad = PaddingValues(horizontal = 8.dp)
        val words = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp)
        // Place task, filters and batch actions in equal cells with descriptive labels.
        val tall = Modifier.fillMaxWidth().height(52.dp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Button(onClick = onCreate, modifier = tall.testTag("board-create"), contentPadding = pad) {
                    if (icons) { Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
                    Text(mcc.app.programs.Language.text("Task"), style = words, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
                HelpDot("our_agenda.create")
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                OutlinedButton(onClick = onFilters, modifier = tall.testTag("board-filters"), contentPadding = pad) {
                    if (icons) { Icon(if (filtersOpen) Icons.Filled.ExpandLess else Icons.Filled.Tune, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
                    Text(if (filterCount > 0) "Filters · $filterCount" else "Filters", style = words, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
                HelpDot("our_agenda.filters")
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                OutlinedButton(onClick = onBatch, enabled = canBatch, modifier = tall.testTag("board-batch"), contentPadding = pad) {
                    Text("Sort in bulk · $unsorted", style = words, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center)
                }
                HelpDot("our_agenda.batch")
            }
        }
    }
}

/**
 * the panel “View and filters” under the row of buttons. It edits a draft ([FilterPanel]): nothing changes on the
 * board until “Show · N”, where N is how many cards pass the draft's filters; “Reset” clears the draft's
 * filters and keeps the grouping, which hides nothing. [items]: the items of the snapshot.
 */
@Composable
internal fun BoardViewPanel(draft: BoardLook, items: List<OurAgendaItem>, now: Instant? = null, onChange: ((BoardLook) -> BoardLook) -> Unit,
                            onReset: () -> Unit, onShow: () -> Unit) {
    val filter = draft.filter
    val shown = remember(items, filter, now) { BoardView.visible(items, filter, now).size }
    val mineKnown = remember(items) { BoardView.mineKnown(items) }
    BoardPanel(Modifier.testTag("board-view-panel")) {
        HelpTitle("View and filters", "our_agenda.filters")
        OutlinedTextField(filter.search, { text -> onChange { it.copy(filter = it.filter.copy(search = text)) } }, singleLine = true,
            label = { FieldLabel("Find a task") }, leadingIcon = { Icon(Icons.Filled.Search, null) },
            shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth().testTag("board-view-search"))
        Text(mcc.app.programs.Language.text("Group cards in quadrants"), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        BoardSegments(BoardGrouping.entries.map { it.code to it.label }, draft.grouping.code, "board-view-group") { code ->
            onChange { it.copy(grouping = BoardGrouping.parse(code)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BoardSelect("Product", filter.product, remember(items) { BoardView.productChoices(items) }, "board-view-product",
                Modifier.weight(1f)) { choice -> onChange { it.copy(filter = it.filter.copy(product = choice)) } }
            BoardSelect("Chat", filter.chat, remember(items) { BoardView.chatChoices(items) }, "board-view-chat",
                Modifier.weight(1f)) { choice -> onChange { it.copy(filter = it.filter.copy(chat = choice)) } }
        }
        Row(Modifier.fillMaxWidth().toggleable(value = filter.mine, enabled = mineKnown, role = Role.Checkbox) { on ->
            onChange { it.copy(filter = it.filter.copy(mine = on)) } }.testTag("board-view-mine"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Checkbox(checked = filter.mine, onCheckedChange = null, enabled = mineKnown)
            Text(if (mineKnown) "Waiting for me only" else "Waiting for me only · no data",
                style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onReset, enabled = filter.activeCount > 0, modifier = Modifier.testTag("board-view-reset")) { Text(mcc.app.programs.Language.text("Reset")) }
            Button(onClick = onShow, modifier = Modifier.testTag("board-view-show")) { Text("Show · $shown") }
        }
    }
}

/** the panel's state survives a recreation of the screen: whether it is open, what the board shows and the draft */
internal val BoardPanelSaver: Saver<FilterPanel<BoardLook>, Any> = listSaver<FilterPanel<BoardLook>, Any?>(
    save = { panel -> listOf<Any?>(panel.open) + lookFields(panel.applied) + lookFields(panel.draft) },
    restore = { saved -> FilterPanel(lookOf(saved, 1), lookOf(saved, 6), saved[0] as Boolean, BoardLook()) })

private fun lookFields(look: BoardLook): List<Any?> =
    listOf(look.grouping.code, look.filter.search, look.filter.product, look.filter.chat, look.filter.mine)

private fun lookOf(saved: List<Any?>, at: Int) = BoardLook(BoardGrouping.parse(saved[at] as String?),
    BoardFilter(saved[at + 1] as String, saved[at + 2] as String?, saved[at + 3] as String?, saved[at + 4] as Boolean))

/** Display a tappable summary above the snapshot. */
@Composable
internal fun BoardSummaryRow(s: mcc.core.board.BoardSummary, onAll: () -> Unit, onWork: () -> Unit, onPaused: () -> Unit,
                             onWaits: () -> Unit, onUnsorted: () -> Unit, modifier: Modifier = Modifier) {
    // Use neutral totals, green for active, yellow for paused and red for pending replies.
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).testTag("board-summary"), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        SummaryTile("all", s.total, "Total", null, onAll, Modifier.weight(1f).fillMaxHeight())
        SummaryTile("work", s.inWork, "In progress", SUM_GREEN, onWork, Modifier.weight(1f).fillMaxHeight())
        SummaryTile("paused", s.paused, "Paused", SUM_YELLOW, onPaused, Modifier.weight(1f).fillMaxHeight())
        SummaryTile("waits", s.waits, "Waiting for you", SUM_CORAL, onWaits, Modifier.weight(1f).fillMaxHeight())
        SummaryTile("unsorted", s.unsorted, "Unsorted", SUM_RED, onUnsorted, Modifier.weight(1f).fillMaxHeight())
    }
}

/** the colours of the summary (from the board's own palette: green, amber, coral, and a red) */
internal val SUM_GREEN = Color(0xFF68A04C)
internal val SUM_YELLOW = Color(0xFFDF9A25)
internal val SUM_CORAL = Color(0xFFDE6B61)
internal val SUM_RED = Color(0xFFE0473C)

@Composable
private fun SummaryTile(id: String, n: Int, label: String, tone: Color?, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), shape)
        .border(1.dp, tone?.copy(alpha = 0.7f) ?: MaterialTheme.colorScheme.outlineVariant, shape).clickable(role = Role.Button, onClick = onClick)
        .testTag("board-sum-$id").padding(vertical = 6.dp, horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(n.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            color = tone ?: MaterialTheme.colorScheme.onSurface)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, maxLines = 2)
    }
}
