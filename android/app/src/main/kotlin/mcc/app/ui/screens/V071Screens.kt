package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import mcc.app.LocalApp
import mcc.app.ui.theme.Tokens
import mcc.core.exec.AgentRegistry
import mcc.core.exec.AgentRow
import mcc.core.exec.CardSuggestion
import mcc.core.exec.MeaningCard
import mcc.core.mcc.RuText

// Expose agents, suggestions, help, wiki and read-only context. MCC validates and logs changes.

@Composable
private fun S(text: String, muted: Boolean = true) = Text(RuText.clean(text), style = MaterialTheme.typography.bodySmall,
    color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)

// ---- “Agents” (Settings) -----------------------------------------------------------------------------------------
private data class AgentEdit(val isNew: Boolean, val row: AgentRow)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentsSection() {
    val app = LocalApp.current
    val reg by app.exec.agents.collectAsState()
    LaunchedEffect(Unit) { if (reg.value == null) app.exec.refreshAgents() }
    var edit by remember { mutableStateOf<AgentEdit?>(null) }
    var askRemove by remember { mutableStateOf<AgentRow?>(null) }
    var showTrash by rememberSaveable { mutableStateOf(false) }
    val r = reg.value
    val rolesRu = r?.rolesRu ?: AgentRegistry.ROLES_RU
    val channelsRu = r?.channelsRu ?: AgentRegistry.CHANNELS_RU
    SectionCard("Agents") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                // how to connect is under this “?”; an entry in the list is not yet a connection
                S("Your own systems that receive tasks from MCC. None are connected by default. A listed name does not establish a connection. " +
                    "See “?” for setup. MCC manages the registry (~/mcc/agents.json).")
            }
            IconButton(onClick = { app.exec.refreshAgentsByUser() }) { Icon(Icons.Filled.Refresh, "Refresh agents") }
            HelpDot("settings.agents")
        }
        // each role in plain words, and why different systems on different roles
        HelpTitle("Roles for parsing, execution, review, witnessing and reconciliation", "settings.agent_roles")
        if (reg.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        reg.error?.let { ErrorText(it) }
        OpLine("agents")
        if (r == null && !reg.loading && reg.error == null) S("Agents not loaded yet. Tap Refresh agents.")
        r?.agents?.forEach { a ->
            HorizontalDivider()
            Text(RuText.clean(a.name) + "  (" + a.id + ")", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoChip("channel · " + (channelsRu[a.channel] ?: a.channel) + (a.channelPath?.let { " ($it)" } ?: ""))
                (a.rolesRu.ifEmpty { a.roles.map { rolesRu[it] ?: it } }).forEach { InfoChip(it) }
            }
            a.notes?.let { S(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { edit = AgentEdit(false, a) }) { Text(stringResource(R.string.ui_97)) }
                TextButton(onClick = { askRemove = a }) { Text(stringResource(R.string.ui_98)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { edit = AgentEdit(true, AgentRow("", "", "manual", null, listOf("executor"), emptyList(), null)) }) { Text(stringResource(R.string.ui_99)) }
            TextButton(onClick = { showTrash = !showTrash }) {
                Text((if (showTrash) "Hide agent trash" else "Agent trash") + " (${r?.trash?.size ?: 0})") }
        }
        if (showTrash) {
            S("Deleted agents stay for ${mcc.core.v080.TrashPeriod.label(r?.trashDays ?: mcc.core.v080.TrashPeriod.days)} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). Tap Restore to return them to the registry.")
            if (r?.trash.isNullOrEmpty()) S("Agent trash is empty.")
            r?.trash?.forEach { t ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { S(t.name + " (" + t.id + ")" + (t.until?.let { ", kept until " + timeText(it) } ?: ""), muted = false) }
                    OutlinedButton(onClick = { mcc.app.ui.RestoreGate.request("agent “${t.name}”") { app.exec.restoreAgent(t.file, t.name) } }) { Text(stringResource(R.string.ui_70)) }
                }
            }
        }
    }
    askRemove?.let { a ->
        AlertDialog(onDismissRequest = { askRemove = null },
            title = { DialogTitle(stringResource(R.string.ui_100), "settings.agent_edit") },
            text = { Text("Move “${RuText.clean(a.name)}” to agent trash for ${mcc.core.v080.TrashPeriod.label()} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). You can restore it later.") },
            confirmButton = { Button(onClick = { app.exec.removeAgent(a.id, a.name); askRemove = null }) { Text(stringResource(R.string.ui_98)) } },
            dismissButton = { TextButton(onClick = { askRemove = null; app.exec.messages.tryEmit("Agent deletion canceled") }) { Text(stringResource(R.string.ui_66)) } })
    }
    edit?.let { e -> AgentDialog(e, rolesRu, channelsRu) { edit = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentDialog(e: AgentEdit, rolesRu: Map<String, String>, channelsRu: Map<String, String>, close: () -> Unit) {
    val app = LocalApp.current
    var id by rememberSaveable(e) { mutableStateOf(e.row.id) }
    var name by rememberSaveable(e) { mutableStateOf(e.row.name) }
    var channel by rememberSaveable(e) { mutableStateOf(e.row.channel) }
    var path by rememberSaveable(e) { mutableStateOf(e.row.channelPath ?: "") }
    var roles by remember(e) { mutableStateOf(e.row.roles.toSet()) }
    var notes by rememberSaveable(e) { mutableStateOf(e.row.notes ?: "") }
    val idOk = AgentRegistry.ID_RX.matches(id.trim().lowercase())
    val ok = idOk && name.isNotBlank() && name.length <= 60 && roles.isNotEmpty()
    AlertDialog(onDismissRequest = close,
        title = { DialogTitle(if (e.isNew) "New agent" else "Edit agent", "settings.agent_edit") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (e.isNew) OutlinedTextField(id, { id = it.take(40) }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_101)) }, singleLine = true,
                    isError = id.isNotEmpty() && !idOk, modifier = Modifier.fillMaxWidth())
                else S("id: ${e.row.id}")
                OutlinedTextField(name, { name = it.replace("\n", " ").take(60) }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_102)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text(mcc.app.programs.Language.text("Channel"), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AgentRegistry.CHANNELS.forEach { c -> FilterChip(channel == c, { channel = c }, { Text(channelsRu[c] ?: c) }) }
                }
                OutlinedTextField(path, { path = it.replace("\n", " ").take(200) }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_103)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {   // what each role means
                    Text(mcc.app.programs.Language.text("Roles"), style = MaterialTheme.typography.labelLarge); HelpDot("settings.agent_roles")
                }
                AgentRegistry.ROLES.forEach { ro ->
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = rolesRu[ro] ?: ro) { roles = if (ro in roles) roles - ro else roles + ro },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(ro in roles, { roles = if (it) roles + ro else roles - ro })
                        Text(rolesRu[ro] ?: ro)
                    }
                }
                OutlinedTextField(notes, { notes = it.take(500) }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_104)) }, modifier = Modifier.fillMaxWidth())
                if (roles.isEmpty()) S("Choose at least one role.")
            }
        },
        confirmButton = {
            Button(enabled = ok, onClick = {
                val row = AgentRow(if (e.isNew) id.trim().lowercase() else e.row.id, name.trim(), channel, path.trim().ifBlank { null },
                    AgentRegistry.ROLES.filter { it in roles }, emptyList(), notes.trim().ifBlank { null })
                app.exec.saveAgent(row, e.isNew); close()
            }) { Text(stringResource(R.string.ui_105)) }
        },
        dismissButton = { TextButton(onClick = { close(); app.exec.messages.tryEmit("Agent changes not saved") }) { Text(stringResource(R.string.ui_66)) } })
}

// ---- “Suggest tasks” (Settings) ------------------------------------------------------------------------------
@Composable
fun SuggestSection() {
    val app = LocalApp.current
    val v by app.exec.suggest.collectAsState()
    LaunchedEffect(Unit) { app.exec.refreshSuggest() }
    SectionCard() {
        HelpTitle("Tasks from recordings", "settings.suggest")
        LabeledSwitch("Suggest tasks", v != "off",
            sub = "When enabled, cards show Suggestions. Tap Make task to turn a suggestion into a task. " +
                "When disabled, only your explicit instructions become tasks." +
                (if (v == null) " (MCC setting not loaded yet)" else "")) { app.exec.setSuggest(it) }
        OpLine("suggest")
    }
}

// Suggestions on the summary card.
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SuggestionsBlock(captureId: String, card: MeaningCard) {
    val app = LocalApp.current
    if (card.suggestions.isEmpty()) return
    SectionCard(tone = Tokens.quadrant("q2")) {
        HelpTitle("Suggestions (${card.suggestions.size})", "card.suggestions")
        S("Tap Make task to turn a suggestion into a task. Tap Reject to dismiss it.")
        fun srcName(id: String?): String? = id?.let { i -> card.groups.firstOrNull { it.id == i }?.name
            ?: card.buckets.firstOrNull { it.id == i }?.nameRu ?: card.tasks.firstOrNull { it.id == i }?.let { "task ${it.n ?: ""} ${it.title}".trim() } ?: i }
        card.suggestions.forEach { s: CardSuggestion ->
            HorizontalDivider()
            Text(RuText.clean(s.text), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (srcName(s.from) ?: s.fromName)?.let { InfoChip("from " + RuText.clean(it)) }
                s.alsoFrom.forEach { a -> srcName(a)?.let { InfoChip("also from " + RuText.clean(it)) } }
                if (s.accepted) InfoChip("already a task" + (s.taskId?.let { " $it" } ?: ""), tone = Tokens.quadrant("q2"))
                if (s.rejected) InfoChip("rejected")
            }
            s.spans.filter { it.quote.isNotBlank() }.joinToString(" · ") { "“${it.quote}”" }.takeIf { it.isNotEmpty() }?.let { S("from recording · $it") }
            s.because?.takeIf { it.isNotBlank() }?.let { S("reason · " + RuText.clean(it)) }
            if (!s.accepted) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { app.exec.acceptSuggestion(captureId, s.id) }) { Text(stringResource(R.string.ui_106)) }
                if (s.open) TextButton(onClick = { app.exec.rejectSuggestion(captureId, s.id) }) { Text(stringResource(R.string.ui_76)) }
            }
        }
    }
}

// ---- “Help / Wiki” ------------------------------------------------------------------------------------------
@Composable
fun WikiScreen() {
    val app = LocalApp.current
    val idx by app.exec.wiki.collectAsState()
    val sec by app.exec.wikiSection.collectAsState()
    val ans by app.exec.wikiAnswer.collectAsState()
    LaunchedEffect(Unit) { if (idx.value == null) app.exec.refreshWiki() }
    var q by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf("") }
    // an opened section is shown in the card at the top, but its title is tapped far down the index, so the tap
    // looked dead (the screen stayed the same). Now the screen goes up to the section card: at once on the tap, so the
    // progress line is seen, and again when the section has arrived.
    val scroll = rememberScrollState()
    val ui = rememberCoroutineScope()
    LaunchedEffect(sec?.id) { if (sec != null) scroll.animateScrollTo(0) }
    fun openSection(id: String) { app.exec.openWikiSection(id); ui.launch { scroll.animateScrollTo(0) } }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Help / Wiki"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.exec.refreshWikiByUser() }) { Icon(Icons.Filled.Refresh, "Refresh help") }
        }
        S("Petronus Mobile Center help. A lightweight model looks up answers and cites the relevant section.")
        SectionCard() {
            HelpTitle("Ask", "help.wiki_ask")
            OutlinedTextField(q, { q = it.take(500) }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_107)) }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { app.exec.askWiki(q.trim()) }, enabled = q.isNotBlank()) { Text(stringResource(R.string.ui_108)) }
            OpLine("wiki_ask")
            ans?.let { a ->
                InfoChip(a.routeRu)
                S(a.answer ?: "no answer", muted = false)
                a.why?.let { S(it) }
                a.cite?.let { c -> TextButton(onClick = { openSection(c) }) { Text("Open section · $c") } }
            }
        }
        OpLine("wiki")
        sec?.let { s ->
            SectionCard(s.title, modifier = Modifier.testTag("wiki_open_section")) {
                S(s.id)
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(RuText.clean(s.text), style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(onClick = { app.exec.closeWikiSection() }) { Text(stringResource(R.string.ui_109)) }
            }
        }
        if (idx.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        idx.error?.let { ErrorText(it) }
        idx.value?.let { w ->
            S("Pages · ${w.pages.size} · Sections · ${w.sectionCount}" + (w.release?.let { " · MCC $it" } ?: ""))
            w.pages.forEach { p ->
                SectionCard {
                    TextButton(onClick = { open = if (open == p.file) "" else p.file }) { Text((if (open == p.file) "▾ " else "▸ ") + p.title) }
                    if (open == p.file) p.sections.forEach { r ->
                        TextButton(onClick = { openSection(r.id) }, modifier = Modifier.testTag("wiki_section_" + r.id)) { Text(r.title) }
                    }
                }
            }
        }
        if (idx.value == null && !idx.loading && idx.error == null) S("Contents not loaded yet. Tap Refresh help.")
    }
}

// ---- “Context” -----------------------------------------------------------------------------------------------
@Composable
fun ContextScreen() {
    val app = LocalApp.current
    val ctx by app.exec.context.collectAsState()
    LaunchedEffect(Unit) { app.exec.refreshContext() }
    var showSliding by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Context"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.exec.refreshContextByUser() }) { Icon(Icons.Filled.Refresh, "Refresh context") }
        }
        S("Read-only view of what MCC passes to a new model. Models propose edits and MCC records them. " +
            "Unpinning requires your confirmation.")
        if (ctx.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        ctx.error?.let { ErrorText(it) }
        OpLine("context")
        val c = ctx.value
        if (c == null && !ctx.loading && ctx.error == null) S("Context not loaded yet. Tap Refresh context.")
        if (c != null) {
            SectionCard() {
                HelpTitle("Status", "help.context")
                S("model · " + (c.model ?: "unspecified") + (c.modelSince?.let { " (since " + timeText(it) + ")" } ?: ""), muted = false)
                S("usage · ${(c.fill * 100).toInt()}% of ${c.cap} tokens (soft limit ${(c.soft * 100).toInt()}%, hard limit ${(c.hard * 100).toInt()}%)", muted = false)
                S("version ${c.version}" + " · verbatim entries evicted · ${c.evictedCount}")
                S("compression · " + (c.compressor ?: "?") + (c.compressNote?.let { " - $it" } ?: ""))
                c.warnings.forEach { S("warning · $it", muted = false) }
            }
            if (c.pending.isNotEmpty()) SectionCard(tone = Tokens.quadrant("q3")) {
                HelpTitle("Awaiting decision (${c.pending.size})", "help.context_pending")
                c.pending.forEach { p ->
                    HorizontalDivider()
                    S("unpin “" + (c.textOf(p.target) ?: p.target ?: "?") + "”", muted = false)
                    S("proposed by " + (p.by ?: "?") + (p.at?.let { " · " + timeText(it) } ?: ""))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { app.exec.decideContext(p.id, true) }) { Text(stringResource(R.string.ui_75)) }
                        OutlinedButton(onClick = { app.exec.decideContext(p.id, false) }) { Text(stringResource(R.string.ui_76)) }
                    }
                }
            }
            SectionCard() {
                HelpTitle("Pinned (${c.pinned.size}, ${c.pinnedTokens} tokens)", "help.context_pinned")
                if (c.pinned.isEmpty()) S("Nothing pinned.")
                c.pinned.forEach { S("• " + it.text, muted = false) }
            }
            SectionCard() {
                HelpTitle("Sliding window (${c.sliding.size})", "help.context_sliding")
                TextButton(onClick = { showSliding = !showSliding }) { Text(if (showSliding) "Hide sliding window" else "Show sliding window") }
                if (showSliding) c.sliding.forEach { S("• " + it.text + (if (it.kind == "summary") " (summary)" else ""), muted = false) }
            }
        }
    }
}
