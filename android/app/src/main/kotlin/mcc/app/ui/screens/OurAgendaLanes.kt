package mcc.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import mcc.core.agenda.OurAgendaItem
import mcc.core.agenda.QuadrantNames

internal const val OUR_AGENDA_ROUTE = mcc.app.ui.features.Screens.OUR_AGENDA_ROUTE
// Preserve the order and labels of the shared quadrant definitions.
internal val boardQuadrants = LinkedHashMap(QuadrantNames.CANON)
internal val boardPalette = linkedMapOf(
    "Coral" to Color(0xFFDE6B61), "Amber" to Color(0xFFDF9A25),
    "Green" to Color(0xFF68A04C), "Turquoise" to Color(0xFF388D89),
    "Blue" to Color(0xFF648CDD), "Purple" to Color(0xFF9D77C2), "Pink" to Color(0xFFD378A4),
)

internal fun OurAgendaItem.boardTitle(): String = if (withheld) "Hidden on phone" else title

/** Preview six cards and open the full lane on demand. */
internal const val BOARD_LANE_LIMIT = 6

/** [group]: the group the card stands under in its window (a product, a chat); null: the cards are not grouped */
internal data class AgendaCard(val item: OurAgendaItem, val group: String?, val colour: Color?, val pending: String?, val canMove: Boolean, val canClassify: Boolean = false, val change: BoardRowNotice? = null)

/** the lists the summary row opens as pages of their own; they are not quadrants */
internal const val LANE_WORK = "work"
internal const val LANE_PAUSED = "paused"
internal const val LANE_OVERDUE = "overdue"
internal val boardLists = mapOf(LANE_WORK to "In progress", LANE_PAUSED to "Paused", LANE_OVERDUE to "Overdue tasks")

/** the window a card stands in: a card to clarify waits in “Unsorted” even when it carries a quadrant */
internal fun AgendaCard.lane(): String = if (item.clarify) "none" else item.quadrant ?: "none"

/** the newest first, as the windows always showed them */
private fun List<AgendaCard>.newestFirst() = sortedByDescending { it.item.changedAt.orEmpty() }

private class BoardDrag {
    val targets = mutableMapOf<String, Rect>()
    var card by mutableStateOf<AgendaCard?>(null)
    var pointer by mutableStateOf(Offset.Zero)
    var target by mutableStateOf<String?>(null)
    fun at(p: Offset) {
        pointer = p
        target = targets.entries.firstOrNull { it.value.contains(p) }?.key
    }
    fun clear() { card = null; target = null }
}

/** The pointer and all drop zones share root coordinates, including a board that scrolls as a whole.
 *  every window has its natural height (up to [BOARD_LANE_LIMIT] cards), so nothing above the board can squeeze
 *  a window into a strip; a tap on a window opens it on the whole screen ([onOpenLane]).
 *  the quadrants stand first, two by two; “Unsorted” is the last window, and [between] is
 *  what the board puts between them (the row “Automation”). A card is dragged across all of it as before. */
@Composable
internal fun AgendaLanes(cards: List<AgendaCard>, onOpen: (AgendaCard) -> Unit, onMove: (OurAgendaItem, String) -> Unit,
                        modifier: Modifier = Modifier, onClassify: (OurAgendaItem, String) -> Unit, onOpenLane: (String) -> Unit = {},
                        between: @Composable () -> Unit = {}, unsorted: Modifier = Modifier) {
    val drag = remember { BoardDrag() }
    var boardOrigin by remember { mutableStateOf(Offset.Zero) }
    val onDrop by rememberUpdatedState(onMove)
    Box(modifier.clip(RoundedCornerShape(10.dp)).onGloballyPositioned { boardOrigin = it.positionInRoot() }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val lanes = remember(cards) { cards.groupBy { it.lane() } }
            val move: (AgendaCard, String) -> Unit = { card, target ->
                if (card.canMove && target != (card.item.quadrant ?: "none")) onDrop(card.item, target)
            }
            for (pair in boardQuadrants.keys.chunked(2)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (id in pair) AgendaLane(id, lanes[id].orEmpty(), drag, Modifier.weight(1f).fillMaxHeight(), onOpen, move, onClassify, onOpenLane)
                }
            }
            between()
            AgendaLane("none", lanes["none"].orEmpty(), drag, Modifier.fillMaxWidth().then(unsorted), onOpen, move, onClassify, onOpenLane)
        }
        drag.card?.let { card ->
            val local = drag.pointer - boardOrigin
            Surface(
                modifier = Modifier.offset { IntOffset((local.x - 48.dp.toPx()).roundToInt().coerceAtLeast(0),
                    (local.y - 45.dp.toPx()).roundToInt().coerceAtLeast(0)) }.widthIn(max = 190.dp),
                color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(8.dp), shadowElevation = 5.dp,
            ) { Text(card.item.boardTitle(), Modifier.padding(8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium) }
        }
    }
}

@Composable
private fun laneAccent(id: String): Color = when (id) {
    "Q1" -> Color(0xFFB55A45)
    "Q2" -> Color(0xFF387F77)
    "Q3" -> Color(0xFFA16D25)
    "Q4" -> Color(0xFF696C95)
    else -> MaterialTheme.colorScheme.outline
}

@Composable
private fun LaneHeader(id: String, count: Int, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        // only a quadrant carries its letter; “Unsorted” and the lists of the summary row do not
        if (id in boardQuadrants) Text(id, Modifier.padding(end = 5.dp), style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        Text(boardQuadrants[id] ?: boardLists[id] ?: "Unsorted", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        // Preserve a gap between the lane name and count.
        Text(count.toString(), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

/** Preview the newest BOARD_LANE_LIMIT cards, show the remaining count and open the full list. */
@Composable
private fun AgendaLane(id: String, cards: List<AgendaCard>, drag: BoardDrag, modifier: Modifier,
                       onOpen: (AgendaCard) -> Unit, onDrop: (AgendaCard, String) -> Unit,
                       onClassify: (OurAgendaItem, String) -> Unit, onOpenLane: (String) -> Unit) {
    val accent = laneAccent(id)
    val active = drag.card != null && drag.target == id
    val shown = remember(cards) { cards.newestFirst().take(BOARD_LANE_LIMIT) }
    val more = cards.size - shown.size
    val open by rememberUpdatedState(onOpenLane)
    DisposableEffect(id) { onDispose { drag.targets.remove(id) } }
    Surface(
        modifier = modifier.heightIn(min = 72.dp).testTag("board-lane-$id").onGloballyPositioned { drag.targets[id] = it.boundsInRoot() }
            .pointerInput(id) { detectTapGestures(onTap = { open(id) }) },
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(if (active) 2.dp else 1.dp, if (active) MaterialTheme.colorScheme.primary else accent.copy(alpha = 0.42f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            LaneHeader(id, cards.size, Modifier.clickable(role = Role.Button, onClickLabel = "Open window") { open(id) }
                .testTag("board-lane-open-$id"))
            mcc.core.board.BoardView.grouped(shown) { it.group }.forEach { (group, rows) ->
                if (group != null) BoardLaneGroup(group)
                rows.forEach { card -> BoardRow(card, drag, onOpen, onDrop, onClassify) }
            }
            if (more > 0) Text("$more more · open", Modifier.fillMaxWidth().clickable(role = Role.Button) { open(id) }
                .padding(horizontal = 3.dp, vertical = 4.dp).testTag("board-lane-more-$id"),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** one window on the whole screen - the full list, grouped as before; “Back” (the button or the system back)
 *  returns to the board. Moving a card from here goes through its window (the quadrant buttons), as there is no other
 *  window on the screen to drop it on. */
@Composable
internal fun AgendaLaneFull(id: String, cards: List<AgendaCard>, onOpen: (AgendaCard) -> Unit,
                            onClassify: (OurAgendaItem, String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val strip = id == "none"
    val expanded = remember(id) { mutableStateMapOf<String, Boolean>() }
    val grouped = remember(cards) { cards.newestFirst().groupBy { if (strip && it.item.clarify) "Clarify" else it.group } }
    val idle = remember { BoardDrag() }
    Column(modifier.testTag("board-lane-full-$id"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, modifier = Modifier.testTag("board-lane-back")) { Text(mcc.app.programs.Language.text("← Back")) }
            LaneHeader(id, cards.size, Modifier.weight(1f))
        }
        Surface(Modifier.fillMaxWidth().weight(1f), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, laneAccent(id).copy(alpha = 0.42f))) {
            if (cards.isEmpty()) Text(mcc.app.programs.Language.text("Nothing here."), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                grouped.forEach { (group, rows) ->
                    // Ungrouped lists have no collapsible heading.
                    val open = group == null || (expanded[group] ?: !strip)
                    if (group != null) item(key = "g:$group") {
                        Text((if (open) "▾ " else "▸ ") + group + " · " + rows.size,
                            Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded[group] = !open }
                                .padding(horizontal = 3.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (open) items(rows) { card ->
                        BoardRow(card.copy(canMove = false), idle, onOpen, { _, _ -> }, onClassify)
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardRow(card: AgendaCard, drag: BoardDrag, onOpen: (AgendaCard) -> Unit,
                     onDrop: (AgendaCard, String) -> Unit, onClassify: (OurAgendaItem, String) -> Unit) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val drop by rememberUpdatedState(onDrop)
    val rowDrag = if (!card.canMove) Modifier else Modifier.pointerInput(card.item.anchor, card.item.sha256) {
        detectDragGesturesAfterLongPress(
            onDragStart = { p -> drag.card = card; drag.at(origin + p) },
            onDrag = { change, _ -> change.consume(); drag.at(origin + change.position) },
            onDragCancel = { drag.clear() },
            onDragEnd = { val to = drag.target; drag.clear(); if (to != null) drop(card, to) },
        )
    }
    Surface(Modifier.fillMaxWidth().onGloballyPositioned { origin = it.positionInRoot() }
        .alpha(if (drag.card == card) 0.45f else 1f).then(rowDrag)
        .clickable(role = Role.Button) { onOpen(card) }.testTag("board-card-" + card.item.anchor),
        // over a living background a row lets a little of it through; the window around it is see-through already
        color = mcc.app.ui.theme.Tokens.row(MaterialTheme.colorScheme.surface), contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(6.dp)) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!card.item.withheld && !card.item.anchor.isNullOrBlank() && !card.item.anchorAmbiguous) {
                Box(Modifier.size(11.dp).background(card.colour ?: MaterialTheme.colorScheme.outlineVariant, CircleShape))
            }
            Column(Modifier.padding(start = 5.dp)) {
                Text(card.item.boardTitle(), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                BoardRowBadge(card.change)
                if (!card.item.withheld) ManagementPreview(card.item)
                card.pending?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
                if (card.item.clarify && !card.item.withheld) Row {
                    TextButton(onClick = { onClassify(card.item, "user") }, enabled = card.canClassify) { Text(mcc.app.programs.Language.text("Manual")) }
                    TextButton(onClick = { onClassify(card.item, "auto") }, enabled = card.canClassify) { Text(mcc.app.programs.Language.text("Automatic")) }
                }
                // the board says of this task that it waits for the user's own choice
                if (card.item.waitsForMe == true && !card.item.withheld) BoardPill("Waiting for your choice",
                    mcc.app.ui.theme.Tokens.Amber, Modifier.padding(top = 2.dp).testTag("board-card-waits"))
                // the conditions of the task were changed while an executor worked on it
                if (card.item.seal?.changed == true && !card.item.withheld) BoardPill("Changed while in progress",
                    MaterialTheme.colorScheme.error, Modifier.padding(top = 2.dp).testTag("board-seal-alert"))
                card.item.suggestedQuadrant?.takeIf { !card.item.withheld && card.item.quadrant == null }?.let {
                    Text("Tip · $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                card.item.deadlineLine()?.takeIf { !card.item.withheld }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (card.item.feasibilityVerdict in setOf("infeasible", "overdue")) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
