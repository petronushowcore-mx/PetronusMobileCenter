package mcc.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import mcc.app.LocalApp
import mcc.app.data.OurAgendaState
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.AutomationSettings
import mcc.core.agenda.OurAgendaAutomation
import mcc.core.agenda.OurAgendaRequests
import mcc.core.board.BoardText
import mcc.core.board.BoardView
import mcc.core.mcc.RuText

/** Automation settings show counts and configurable dispatch options. */
@Composable
internal fun BoardAutomationScreen(@Suppress("UNUSED_PARAMETER") nav: NavHostController) {
    val app = LocalApp.current
    val state by app.board.state.collectAsState()
    BoardAutoRefresh()
    BoardAutomationContent(state, dispatchMarked = { app.board.dispatch(it) }, save = { app.board.saveAutomation(it) },
        dispatch = { app.board.dispatch() })
}

/** the title of a group of settings: one the dispatch does not obey yet says so */
internal fun settingTitle(title: String, automation: OurAgendaAutomation, key: String): String =
    if (automation.enforces(key)) title else "$title · not running yet"

/** what a turn of the automation may do: the key of the permission, its words and what it means */
private val allowRows = listOf(
    Triple("take", "Start tasks", "Workers can start tasks without waiting for you"),
    Triple("move", "Move tasks between quadrants", "Can adjust importance and urgency"),
    Triple("close", "Close completed tasks", "Marks tasks done after verification"),
    Triple("delete", "Delete tasks", "Only with your approval in Decisions"),
    Triple("write", "Message other chats", "Can delegate part of the task to another worker"))

@Composable
internal fun BoardAutomationContent(state: OurAgendaState, dispatchMarked: (List<String>) -> Unit = {},
                                    save: (AutomationSettings) -> Unit = {}, dispatch: () -> Unit) {
    val snap = state.snapshot
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxSize().testTag("board-automation-screen").verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (snap == null) {
            Text(mcc.app.programs.Language.text("No shared Agenda snapshot yet."), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        val a = snap.automation
        // the automatic tasks that stand on the board: the ones a dispatch of marked tasks can name
        val waiting = snap.items.filter { it.kind == "auto" && !it.withheld && it.anchor != null && !it.anchorAmbiguous }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BoardStat("Markers", a.markerCount, "board-stat-markers", Modifier.weight(1f))
            BoardStat("Open tasks", a.autoOpen, "board-stat-open", Modifier.weight(1f))
            BoardStat("On board", waiting.size, "board-stat-board", Modifier.weight(1f), tone = Tokens.Amber.takeIf { waiting.isNotEmpty() })
        }
        a.markerError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        val request = state.requests.lastOrNull { it.action == "dispatch" }
        val busy = request?.state in inTransitBoardStates
        val byList = waiting.isNotEmpty() && state.supports(OurAgendaRequests.DISPATCH_MARKED)
        val anchors = waiting.mapNotNull { it.anchor }
        // every task is ticked at first: the user takes off what must not go
        val marked = remember(anchors) { mutableStateListOf<String>().apply { addAll(anchors) } }
        BoardTitledPanel("Waiting for assignment", Modifier.testTag("board-automation-now"),
            subtitle = if (byList) "Select items to assign" else null) {
            if (byList) {
                waiting.forEach { row ->
                    val anchor = row.anchor ?: return@forEach
                    BoardCheck(row.boardTitle(), anchor in marked, "board-auto-item-$anchor",
                        sub = listOfNotNull(BoardView.products(row).joinToString(" · ").ifBlank { "No product" }, row.quadrant).joinToString(" · ")) { on ->
                        if (on) { if (anchor !in marked) marked.add(anchor) } else marked.remove(anchor)
                    }
                }
                Row {
                    TextButton(onClick = { marked.clear(); marked.addAll(anchors) }, enabled = marked.size < anchors.size,
                        modifier = Modifier.testTag("board-auto-all")) { Text(mcc.app.programs.Language.text("Select all")) }
                    TextButton(onClick = { marked.clear() }, enabled = marked.isNotEmpty(),
                        modifier = Modifier.testTag("board-auto-none")) { Text(mcc.app.programs.Language.text("Clear all")) }
                }
                Button(onClick = { dispatchMarked(anchors.filter { it in marked }) }, enabled = !busy && marked.isNotEmpty() && a.markerCount != null,
                    modifier = Modifier.testTag("board-dispatch")) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text("Assign ${marked.size} " + RuText.plural(marked.size, "task", "tasks", "tasks"))
                }
            } else {
                Text(BoardText.automation(a.markerCount, a.autoOpen), style = MaterialTheme.typography.bodySmall)
                Button(onClick = dispatch, enabled = !busy && BoardText.dispatchable(a.markerCount, a.autoOpen),
                    modifier = Modifier.testTag("board-dispatch")) { Text(mcc.app.programs.Language.text("Assign")) }
            }
            // the state of the last request to dispatch stands by the button it holds back
            request?.let { Text(boardRequestState(it.state, it.action) + (it.detail?.let { t -> " · $t" } ?: ""),
                Modifier.testTag("board-dispatch-state"), style = MaterialTheme.typography.bodySmall) }
            Text(mcc.app.programs.Language.text("Assignment is disabled when no tasks are available or a request is pending."), style = MaterialTheme.typography.bodySmall, color = dim)
        }
        BoardPanel(urgent = true) {
            BoardMeta(Icons.Filled.Tune, "Set it up once", tone = Tokens.Amber)
            Text("Choose how automation works for you and your tasks. After you " +
                "tap Save settings, these choices apply until you change them.", style = MaterialTheme.typography.bodySmall)
            Text(mcc.app.programs.Language.text("Models can make mistakes. You are responsible for automated actions under these settings."),
                style = MaterialTheme.typography.bodySmall, color = dim)
        }
        // the set as the computer holds it; a computer that never saved one gives the board's own mode and chat
        val base = a.settings ?: AutomationSettings(a.mode?.takeIf { it in AutomationSettings.MODES } ?: "executor", a.execChat, "batch", true,
            AutomationSettings.ALLOW.associateWith { it == "take" || it == "move" }, 5)
        var draft by remember(a.settings, a.mode, a.execChat) { mutableStateOf(base) }
        BoardTitledPanel(settingTitle("Execution mode", a, "mode"), Modifier.testTag("board-auto-where"), help = "our_agenda.automation") {
            BoardSegments(listOf("executor" to "Assigned chat", "exec_chat" to "Execution chat"), draft.mode, "board-auto-mode") {
                draft = draft.copy(mode = it)
            }
            Text("Assigned chat sends each task to its owner. Execution chat sends all automated work to " +
                "one chat. This makes tracking easier, but that chat handles everything.", style = MaterialTheme.typography.bodySmall, color = dim)
            BoardSelect(settingTitle("Execution chat", a, "exec_chat"), draft.execChat, snap.chatChoices, "board-auto-chat", none = "None selected") {
                draft = draft.copy(execChat = it)
            }
        }
        BoardTitledPanel(settingTitle("Dispatch method", a, "how"), Modifier.testTag("board-auto-how-panel")) {
            BoardSegments(listOf("batch" to "One request", "single" to "One task at a time"), draft.how, "board-auto-how") {
                draft = draft.copy(how = it)
            }
            Text("One request sends the whole batch to the assignee. Sending tasks separately lets you " +
                "cancel any task without affecting the others.", style = MaterialTheme.typography.bodySmall, color = dim)
            BoardCheck(settingTitle("Show me the dispatch plan first", a, "plan_first"), draft.planFirst, "board-auto-plan",
                sub = "Review destinations and confirm the plan in Decisions before sending") { draft = draft.copy(planFirst = it) }
        }
        BoardTitledPanel(settingTitle("Limits per cycle", a, "allow"), Modifier.testTag("board-auto-allow"),
            subtitle = "A cycle is one round of automation between your reviews") {
            allowRows.forEach { (key, words, meaning) ->
                BoardCheck(words, draft.allow[key] == true, "board-auto-allow-$key", sub = meaning) { on ->
                    draft = draft.copy(allow = draft.allow + (key to on))
                }
            }
            BoardStepper(settingTitle("Maximum tasks per cycle", a, "limit"), draft.limit, AutomationSettings.LIMIT_MIN..AutomationSettings.LIMIT_TOP,
                "board-auto-limit") { draft = draft.copy(limit = it) }
            Text(mcc.app.programs.Language.text("A higher limit is faster but makes mistakes easier to miss."), style = MaterialTheme.typography.bodySmall, color = dim)
        }
        BoardTitledPanel("Last dispatch request") {
            Text(a.lastDispatch ?: "No requests yet.", style = MaterialTheme.typography.bodySmall, color = dim)
        }
        val saving = state.requests.lastOrNull { it.action == "settings" && it.state in pendingBoardStates }
        // Require a destination for execution chat mode before saving.
        val chatMissing = draft.mode == "exec_chat" && draft.execChat.isNullOrBlank()
        if (chatMissing) Text(mcc.app.programs.Language.text("Select an execution chat."), Modifier.testTag("board-auto-chat-missing"), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
        if (saving != null) Text(mcc.app.programs.Language.text("Settings sent. Waiting for the computer."), Modifier.testTag("board-auto-saving"), style = MaterialTheme.typography.bodySmall)
        Button(onClick = { save(draft) }, modifier = Modifier.fillMaxWidth().testTag("board-auto-save"),
            enabled = state.supports(OurAgendaRequests.SETTINGS) && draft != a.settings && saving == null && !chatMissing) {
            Icon(Icons.Filled.Save, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(mcc.app.programs.Language.text("Save settings"))
        }
        if (!state.supports(OurAgendaRequests.SETTINGS)) BoardUnsupported()
    }
}
