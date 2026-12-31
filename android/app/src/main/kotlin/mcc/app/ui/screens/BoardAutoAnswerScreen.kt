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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import java.time.ZoneId
import mcc.app.LocalApp
import mcc.app.data.OurAgendaState
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.AutoAnswerRule
import mcc.core.agenda.OurAgendaRequests
import mcc.core.ui.BoardRoutes

/** the screen “Auto-reply” (route BoardRoutes.AUTOANSWER): the rules by which the computer
 *  answers the chats' questions for the user. Everything is shown as the computer holds it (the state `auto` of the
 *  list of questions): whether it is on, the rules, the fixed list of what is always left to the user, how an answer
 *  is signed and recorded. The user edits a draft; “Save” sends the whole set. What is not saved yet is marked
 *  “not saved”, what was sent and not confirmed yet “waiting for computer”. A computer without an auto-answer makes the
 *  screen say so, with the switch and “Save” off. */
@Composable
internal fun BoardAutoAnswerScreen(nav: NavHostController) {
    val app = LocalApp.current
    val state by app.board.state.collectAsState()
    BoardAutoRefresh()
    val draft = remember { BoardHandoff.takeRule() }
    BoardAutoAnswerContent(state, draft, save = { on, rules -> app.board.saveRules(on, rules) },
        openLog = { BoardHandoff.decisionsTab = "auto"; openRoute(nav, BoardRoutes.DECISIONS) })
}

@Composable
internal fun BoardAutoAnswerContent(state: OurAgendaState, draftFor: Pair<String, String>? = null,
                                    save: (Boolean, List<AutoAnswerRule>) -> Unit = { _, _ -> }, zone: ZoneId = ZoneId.systemDefault(),
                                    openLog: () -> Unit = {}) {
    val decisions = state.decisions
    val auto = decisions?.auto
    val supported = auto?.supported == true
    val kinds = auto?.ruleKinds.orEmpty()
    val held = auto?.rules.orEmpty()
    // the user's draft starts from what the computer holds, and starts again when the computer's set changes
    var on by remember(auto?.enabled, auto?.rulesEvent) { mutableStateOf(auto?.enabled == true) }
    val rules = remember(held, auto?.rulesEvent) {
        mutableStateListOf<AutoAnswerRule>().apply {
            addAll(held)
            // Use the originating chat for a new auto-reply rule unless one already exists.
            if (draftFor != null && held.none { it.client == draftFor.first && it.chat == draftFor.second })
                newAutoRule(held, kinds, draftFor.first, draftFor.second)?.let { add(it) }
        }
    }
    val waiting = state.requests.lastOrNull { it.action == "rules" && it.state in pendingBoardStates }
    val changed = on != (auto?.enabled == true) || rules.toList() != held
    val can = supported && state.supports(OurAgendaRequests.RULES)
    // the kinds of chats and the chats a rule can name come from the data: the questions, their history, the rules
    val seen = (decisions?.items.orEmpty().map { it.client to it.chat } + decisions?.history.orEmpty().map { it.client to it.chat } +
        rules.map { it.client to it.chat }).filter { it.first != AutoAnswerRule.ANY }
    val clients = listOf(AutoAnswerRule.ANY to "All clients") + seen.map { it.first }.distinct().sorted().map { it to clientWords(it) }
    fun chats(client: String) = listOf(AutoAnswerRule.ANY to "All chats") + seen.filter { (kind, chat) ->
        (client == AutoAnswerRule.ANY || kind == client) && chat.isNotBlank() && chat != AutoAnswerRule.ANY
    }.map { it.second }.distinct().sorted().map { it to it }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxSize().testTag("board-autoanswer-screen").verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!supported) Text(mcc.app.programs.Language.text("The computer does not support automatic replies yet. You cannot enable them or set rules."),
            Modifier.testTag("board-autoanswer-off"), style = MaterialTheme.typography.bodyMedium)
        auto?.note?.let { Text(it, Modifier.testTag("board-autoanswer-note"), style = MaterialTheme.typography.bodySmall) }
        BoardPanel {
            BoardToggle("Automatic replies enabled", on, "board-autoanswer-on", enabled = can,
                sub = "Answers choice prompts using your rules when you cannot respond in time") { on = it }
            Text("Automatic replies are off by default. You choose the answers. Models make mistakes. By enabling automatic replies, " +
                "you take responsibility for them.", style = MaterialTheme.typography.bodySmall, color = dim)
        }
        BoardTitledPanel("Rules", Modifier.testTag("board-autoanswer-rules"), help = "our_agenda.autoanswer") {
            if (waiting != null) BoardPill("waiting for computer", Tokens.Amber, Modifier.testTag("board-autoanswer-waiting"))
            else if (changed) BoardPill("not saved", Tokens.Amber, Modifier.testTag("board-autoanswer-unsaved"))
            if (rules.isEmpty()) Text(mcc.app.programs.Language.text("No rules yet."), style = MaterialTheme.typography.bodySmall, color = dim)
            rules.forEachIndexed { index, rule ->
                key(rule.id) {
                    BoardPanel(Modifier.testTag("board-autoanswer-rule-" + rule.id), inner = true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(ruleWhere(rule), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            IconButton(onClick = { rules.removeAt(index) }, enabled = can,
                                modifier = Modifier.testTag("board-autoanswer-delete-" + rule.id)) { Icon(Icons.Filled.Delete, "Delete rule") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BoardChoice("Client", rule.client, clients, "board-autoanswer-client-" + rule.id, Modifier.weight(1f), can) {
                                rules[index] = rule.copy(client = it, chat = AutoAnswerRule.ANY)
                            }
                            BoardChoice("Chat", rule.chat, chats(rule.client), "board-autoanswer-chat-" + rule.id, Modifier.weight(1f), can) {
                                rules[index] = rule.copy(chat = it)
                            }
                        }
                        // only the kinds of questions the computer says it answers are offered
                        BoardChoice("Question", rule.kind, kinds.map { it to autoKindWords(it) }, "board-autoanswer-kind-" + rule.id, enabled = can) {
                            rules[index] = rule.copy(kind = it)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BoardChoice("Answer", rule.answer, AutoAnswerRule.ANSWERS.map { it to autoChoiceWords(it) },
                                "board-autoanswer-answer-" + rule.id, Modifier.weight(1f), can) { rules[index] = rule.copy(answer = it) }
                            val delays = autoDelays.map { it.first.toString() to it.second } +
                                (if (autoDelays.none { it.first == rule.afterS }) listOf(rule.afterS.toString() to "After ${rule.afterS} s") else emptyList())
                            BoardChoice("When", rule.afterS.toString(), delays, "board-autoanswer-when-" + rule.id, Modifier.weight(1f), can) {
                                rules[index] = rule.copy(afterS = it.toInt())
                            }
                        }
                    }
                }
            }
            OutlinedButton(onClick = { newAutoRule(rules, kinds)?.let { rules.add(it) } },
                enabled = can && kinds.isNotEmpty() && rules.size < AutoAnswerRule.LIMIT, modifier = Modifier.testTag("board-autoanswer-add")) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(mcc.app.programs.Language.text("Rule"))
            }
        }
        BoardTitledPanel("Always ask me", Modifier.testTag("board-autoanswer-never"),
            subtitle = "These questions always require your answer, regardless of the rules") {
            if (auto?.never.isNullOrEmpty()) Text(mcc.app.programs.Language.text("The computer has not sent the fixed list."), style = MaterialTheme.typography.bodySmall, color = dim)
            // the computer writes the words of its list in small letters: a line of the list starts with a capital one
            auto?.never?.forEach { fixed ->
                BoardCheck(fixed.label.replaceFirstChar { it.titlecase() }, true, "board-autoanswer-never-" + fixed.id, enabled = false) {}
            }
        }
        BoardTitledPanel("How checks handle your rules") {
            Text("Each automatic reply identifies your rule and when you set it. Checks treat it as your standing " +
                "authorization and do not ask again. The log shows each automatic reply and the rule used.",
                style = MaterialTheme.typography.bodySmall, color = dim)
            auto?.signature?.let {
                Text("Signature · ${it.scheme}, key ${it.keyId}, rules revision ${it.policyRevision}", Modifier.testTag("board-autoanswer-signature"),
                    style = MaterialTheme.typography.bodySmall)
            }
            auto?.ledger?.let {
                Text("Record · ${it.scheme} ${it.version}, ${it.capacityLeft} replies left", Modifier.testTag("board-autoanswer-ledger"),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        val today = listOfNotNull(auto?.answeredToday?.let { "today $it" },
            auto?.last?.let { whenWords(it, zone) }?.let { "last $it" }).joinToString(" · ")
        BoardListRow(Icons.Filled.History, "Automatic reply log", today.ifEmpty { "Answers and the rules used" }, null,
            Modifier.testTag("board-autoanswer-log"), subLines = 2) { openLog() }
        Button(onClick = { save(on, rules.toList()) }, enabled = can && changed && waiting == null,
            modifier = Modifier.fillMaxWidth().testTag("board-autoanswer-save")) { Text(mcc.app.programs.Language.text("Save")) }
        if (supported && !state.supports(OurAgendaRequests.RULES)) BoardUnsupported()
    }
}
