package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.layout.*
import mcc.app.ui.theme.Tokens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.LocalApp
import mcc.app.data.PersonalObservationVault.Status
import mcc.app.ui.features.Screens
import mcc.core.ideas.IdeaStore
import mcc.core.ideas.IdeaFilter
import mcc.core.ideas.IdeaHorizon
import mcc.core.ideas.IdeaView
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.Eisenhower
import mcc.core.mcc.Lists
import mcc.core.mcc.MccResult
import mcc.core.mcc.RuText

@Composable
private fun Chips(content: @Composable () -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) { content() }

/** Expand filters above the list. Require confirmation for destructive long presses. */
@Composable
fun IdeasScreen(nav: NavHostController) {
    mcc.app.ui.SecureScreen()   // Protect idea screens with FLAG_SECURE.
    val app = LocalApp.current
    val items by app.repo.items.collectAsState()
    val tick by app.capture.marksTick.collectAsState()
    LaunchedEffect(Unit) { app.repo.refreshItems() }
    var panel by remember { mutableStateOf(mcc.core.ui.FilterPanel.of(IdeaFilter())) }
    var write by remember { mutableStateOf(false) }
    var saveErr by remember { mutableStateOf<String?>(null) } // Report local failures on the Ideas screen even without Termux.
    var askDelete by remember { mutableStateOf<CaptureItem?>(null) }
    // Read phone-authored ideas from the encrypted app journal only.
    val localIdeas = remember(tick) { runCatching { app.ideas.localIdeaItems() }.getOrDefault(emptyList()) }
    val all = (localIdeas + Lists.ideas(items.value?.items.orEmpty())).filter { !it.isTrashed && !it.isSuperseded }
    val localTrash = remember(tick, all) { app.capture.localTrashIds(all.map { it.id }) }
    val raw = all.filter { it.id !in localTrash }
    val views = remember(tick, raw) { raw.map { IdeaView(it, runCatching { app.ideas.get(it.id) }.getOrElse { _ -> mcc.core.ideas.IdeaLocal(it.id) }) } }
    val types = remember(tick) { app.ideas.types() }
    val f = panel.applied
    val shown = f.apply(views)
    // an idea dictated right here, recognised by the phone itself (VaultVoice); its live
    // words, its failure and the reason it can not start are shown in the vault
    val st by app.capture.state.collectAsState()
    val dictating = (st as? mcc.app.capture.CaptureState.Listening)?.takeIf { it.vault }
    val dictateFailed = (st as? mcc.app.capture.CaptureState.Failed)?.takeIf { it.vault }
    var refuse by remember { mutableStateOf<mcc.core.speech.VaultVoice.Decision.Refuse?>(null) }
    var now by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(dictating != null) { while (dictating != null) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(500) } }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ListHeader("Ideas")
            Text(mcc.app.programs.Language.text("Ideas stay on this phone. Choose Start work to turn one into a task."),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilterBar(f.activeCount, f.summary(types), panel.open, onToggle = { panel = panel.toggle() },
                onReset = { panel = panel.reset() }, trailing = "${shown.size} · ${f.sort.ru}")
            FilterPanelHost(panel.open, onApply = { panel = panel.apply() }, onCancel = { panel = panel.cancel() },
                onResetDraft = { panel = panel.edit { IdeaFilter(sort = it.sort) } }, draftCount = panel.draft.activeCount,
                panel = { IdeaFilterPanel(panel.draft, types) { ch -> panel = panel.edit(ch) } }) {
                LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 168.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    dictating?.let { d -> item {
                        SectionCard(modifier = Modifier.testTag("idea_dictation")) {
                            Text("Listening ${mmss(now - d.startedAt)}. Pauses do not interrupt recording. Speech recognition runs on this phone. " +
                                "Nothing leaves the device. Tap Done to save the idea to your vault.", style = MaterialTheme.typography.bodyMedium)
                            d.partial.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                            TextButton(onClick = { app.capture.cancelRecording() }) { Text(stringResource(R.string.ui_137)) }
                        }
                    } }
                    dictateFailed?.let { e -> item {
                        SectionCard(modifier = Modifier.testTag("idea_dictation_failed")) {
                            ErrorText(e.message)
                            e.detail?.let { Text(RuText.clean(it), style = MaterialTheme.typography.bodySmall) }
                            e.retainedText?.let { original ->
                                mcc.app.ui.SensitiveSelection { Text(original) }
                                Text(mcc.app.programs.Language.text("Text not saved. Copy it before leaving this screen."))
                            }
                            TextButton(onClick = { app.capture.dismissResult() }) { Text(stringResource(R.string.ui_5)) }
                        }
                    } }
                    saveErr?.let { e -> item { Text(e, Modifier.testTag("idea_save_error"), color = MaterialTheme.colorScheme.error) } }
                    if (shown.isEmpty() && !items.loading) item {
                        Text(if (views.isEmpty()) "No ideas yet. Tap Write an idea or start your recording with “idea”." else "No matches for this filter.")
                    }
                    items(shown, key = { it.id }) { v ->
                        SwipeToDelete(onAsk = { askDelete = v.item }) {
                            IdeaCard(v, types, onLongPress = { askDelete = v.item }) { mcc.app.ui.screens.push(nav, Screens.idea(v.id)) }
                        }
                    }
                }
            }
        }
        if (!panel.open) Column(Modifier.align(Alignment.BottomEnd).padding(16.dp), horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // “Dictate” starts the phone's own recognizer; while it listens the same button is “Done”
            ExtendedFloatingActionButton(onClick = { app.capture.dictateIdea { refuse = it } },
                icon = { Icon(if (dictating != null) Icons.Filled.Stop else Icons.Filled.Mic, null) },
                text = { Text(if (dictating != null) "Done" else "Dictate") }, modifier = Modifier.testTag("idea_dictate"))
            ExtendedFloatingActionButton(onClick = { write = true }, icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(stringResource(R.string.ui_159)) })
        }
    }
    refuse?.let { r ->
        androidx.compose.material3.AlertDialog(onDismissRequest = { refuse = null },
            title = { HelpTitle("Dictation unavailable", "ideas.voice") }, text = { Text(r.reason) },
            confirmButton = {
                if (r.canDownload) TextButton(onClick = { app.capture.downloadEnglish(); refuse = null }) { Text(mcc.app.programs.Language.text("Download English speech pack")) }
                else TextButton(onClick = { refuse = null }) { Text(stringResource(R.string.ui_5)) }
            },
            dismissButton = if (r.canDownload) ({ TextButton(onClick = { refuse = null }) { Text(stringResource(R.string.ui_5)) } }) else null)
    }
    if (write) TextInputDialog("New idea", "idea text", confirm = "Save",
        hint = "MCC saves the text as typed (--text, keyboard). The idea stays on this phone.",
        onConfirm = { if (app.capture.submitIdea(it)) { saveErr = null; write = false; app.capture.messages.tryEmit(app.getString(mcc.app.R.string.idea_saved_local)) } else saveErr = app.capture.ideaSaveError ?: app.getString(mcc.app.R.string.idea_not_saved) }, onDismiss = { write = false }, help = "idea.edit", dismissOnConfirm = false, feedback = saveErr)
    askDelete?.let { it2 ->
        DeleteConfirm(it2, mcc.core.mcc.DeletePlan.choose(it2, app.settings.bridgeCmds),
            onConfirm = { app.capture.trash(it2) }, onDismiss = { askDelete = null })
    }
}

/** the content of the ideas filter panel (pure, used by the previews too) */
@Composable
fun IdeaFilterPanel(d: IdeaFilter, types: List<mcc.core.ideas.IdeaType>, onChange: ((IdeaFilter) -> IdeaFilter) -> Unit) {
    FilterGroup("Eisenhower") {
        ToneFilterChip(d.quadrant == null, { onChange { it.copy(quadrant = null) } }, "any")
        Eisenhower.ORDER.forEach { q -> ToneFilterChip(d.quadrant == q, { onChange { it.copy(quadrant = q) } }, Eisenhower.LABELS.getValue(q), Tokens.quadrant(q)) }
    }
    FilterGroup("Horizon") {
        ToneFilterChip(d.horizon == null, { onChange { it.copy(horizon = null) } }, "any")
        IdeaHorizon.entries.forEach { h -> ToneFilterChip(d.horizon == h.code, { onChange { it.copy(horizon = h.code) } }, h.ru, Tokens.horizon(h.code)) }
        ToneFilterChip(d.horizon == IdeaFilter.NOT_SET, { onChange { it.copy(horizon = IdeaFilter.NOT_SET) } }, "unspecified")
    }
    FilterGroup("Type") {
        ToneFilterChip(d.type == null, { onChange { it.copy(type = null) } }, "any")
        types.forEach { t -> ToneFilterChip(d.type == t.code, { onChange { it.copy(type = t.code) } }, t.ru, Tokens.ideaType(t.code)) }
        ToneFilterChip(d.type == IdeaFilter.NOT_SET, { onChange { it.copy(type = IdeaFilter.NOT_SET) } }, "unspecified")
    }
    FilterGroup("Order") {
        IdeaFilter.Sort.entries.forEach { srt -> ToneFilterChip(d.sort == srt, { onChange { it.copy(sort = srt) } }, srt.ru) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IdeaCard(v: IdeaView, types: List<mcc.core.ideas.IdeaType>, onLongPress: (() -> Unit)? = null, onOpen: () -> Unit) {
    MccCard(onClick = onOpen, onLongClick = onLongPress) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(RuText.clean(v.title), style = MaterialTheme.typography.titleMedium, maxLines = 3)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoChip(Eisenhower.LABELS[v.quadrantCode] ?: v.quadrantCode, tone = Tokens.quadrant(v.quadrantCode))
                v.local.horizon?.let { InfoChip(it.ru, tone = Tokens.horizon(it.code)) }
                v.local.type?.let { c -> InfoChip(types.firstOrNull { it.code == c }?.ru ?: c, tone = Tokens.ideaType(c)) }
                v.item.productLabel?.let { InfoChip(it) }
                if (v.local.source == IdeaStore.SOURCE_KEYBOARD) InfoChip("keyboard")
                if (v.local.source == IdeaStore.SOURCE_VOICE) InfoChip("voice")
            }
            Text(createdText(v.item.created), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline)
        }
    }
}

/** the pure classification block of an idea (pills with the token icons); also used by the previews */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IdeaClassifyChips(item: CaptureItem, local: mcc.core.ideas.IdeaLocal, types: List<mcc.core.ideas.IdeaType>,
                      onQuadrant: () -> Unit, onHorizon: (IdeaHorizon) -> Unit, onType: (String) -> Unit, onNewType: () -> Unit,
                      // the “?” next to “horizon” on the idea's screen (none in the previews)
                      horizonHelp: (@Composable () -> Unit)? = null) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        InfoChip(item.kind.ru)
        QuadrantPickChip(item, local.quadrant, onQuadrant)
        item.productLabel?.let { InfoChip(it) }
        (item.deadlineRaw ?: item.deadline)?.let { InfoChip("due $it") }
        if (!item.classified) InfoChip("no model analysis")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(mcc.app.programs.Language.text("horizon"), style = MaterialTheme.typography.labelLarge)
        horizonHelp?.invoke()
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IdeaHorizon.entries.forEach { h -> ToneFilterChip(local.horizon == h, { onHorizon(h) }, h.ru, Tokens.horizon(h.code)) }
    }
    Text(mcc.app.programs.Language.text("type"), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        types.forEach { t -> ToneFilterChip(local.type == t.code, { onType(t.code) }, t.ru, Tokens.ideaType(t.code)) }
        AssistChip(onClick = onNewType, label = { Text(stringResource(R.string.ui_160)) }, shape = MaterialTheme.shapes.small)
    }
}

/** the folded “Analysis” in one line, in the order of its chips: the kind by MCC, the
 *  quadrant, the product and the deadline from MCC, the model's mark, and the user's own horizon and type */
internal fun analysisLine(item: CaptureItem, local: mcc.core.ideas.IdeaLocal, types: List<mcc.core.ideas.IdeaType>): String =
    listOfNotNull(item.kind.ru,
        (mcc.core.mcc.Eisenhower.LABELS[mcc.core.mcc.Eisenhower.effective(item, local.quadrant)] ?: "unsorted") +
            (if (local.quadrant != null) " (on this phone)" else ""),
        item.productLabel,
        (item.deadlineRaw ?: item.deadline)?.let { "due $it" },
        "no model analysis".takeIf { !item.classified },
        local.horizon?.let { "horizon · " + it.ru },
        local.type?.let { c -> "type · " + (types.firstOrNull { it.code == c }?.ru ?: c) }).joinToString(" · ")

/** Show the original text, classification, ID and time. Save title and text edits as revisions. Support undo after deletion. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IdeaDetailScreen(id: String, nav: NavHostController) {
    mcc.app.ui.SecureScreen()   // Protect idea screens with FLAG_SECURE.
    val app = LocalApp.current
    val items by app.repo.items.collectAsState()
    val tick by app.capture.marksTick.collectAsState()
    val isLocalIdea = app.capture.isLocalIdea(id)
    val item = items.value?.items?.firstOrNull { it.id == id }
        ?: remember(tick, id) { if (isLocalIdea) app.ideas.localIdeaItems().firstOrNull { it.id == id } else null }   // Look up local ideas in the vault.
    var full by remember(id) { mutableStateOf<CaptureItem?>(null) }
    var fullErr by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id, item?.id) {
        if (item != null && !isLocalIdea) when (val r = app.capture.fullItem(item)) {
            is MccResult.Ok -> full = r.value
            is MccResult.Fail -> fullErr = r.message
        }
    }
    var editTitle by remember { mutableStateOf(false) }
    var newType by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (item == null) { Text(stringResource(R.string.ui_161)); return@Column }
        val local = remember(tick, id) { runCatching { app.ideas.get(id) }.getOrElse { mcc.core.ideas.IdeaLocal(id) } }
        val types = remember(tick) { app.ideas.types() }
        fun log(block: () -> Unit): Boolean {
            return runCatching { app.withTypedWrite(block) }.fold(
                onSuccess = { bumpLocal(app); true },
                onFailure = { app.capture.messages.tryEmit(mcc.core.ideas.PasswordLayer.OPEN_FOR_CAPTURE); false })
        }
        SectionCard {
            Text(RuText.clean(local.title ?: item.summary ?: item.text), style = MaterialTheme.typography.titleLarge)
            Row { TextButton(onClick = { editTitle = true }) { Text(stringResource(R.string.ui_162)) } }
            item.supersededBy?.let { nid -> TextButton(onClick = { mcc.app.ui.screens.push(nav, Screens.idea(nid)) }) { Text(stringResource(R.string.ui_163)) } }
        }
        SectionCard("Original text (as recorded)") {
            val originalText = if (isLocalIdea) local.revisions.firstOrNull { it.field == "text" }?.value else full?.rawText
            mcc.app.ui.SensitiveSelection { Text(originalText ?: item.text, style = MaterialTheme.typography.bodyLarge) }   // a copy is marked sensitive
            if (!isLocalIdea && originalText == null) Text(fullErr?.let { "Full text unavailable · ${RuText.clean(it)}" } ?: "showing text from the MCC list",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
        if (remember(tick, id) { app.ideaAudio.has(id) }) SectionCard("Idea recording (encrypted in vault)") {
            // Decrypt on demand in memory without temporary files. Report the result of each action.
            val vaultText = remember(tick, id) { app.ideaAudio.rawText(id) }
            Row {
                TextButton(onClick = { app.capture.messages.tryEmit(mcc.app.vault.IdeaPlayer.play(app.ideaAudio, id, app.vault)) }) { Text(mcc.app.programs.Language.text("Listen")) }
                TextButton(onClick = { mcc.app.vault.IdeaPlayer.stop(); app.capture.messages.tryEmit("Stopped") }) { Text(mcc.app.programs.Language.text("Stop")) }
            }
            vaultText?.let { mcc.app.ui.SensitiveSelection { Text(it, style = MaterialTheme.typography.bodyMedium) } }
            if (isLocalIdea && local.source == IdeaStore.SOURCE_VOICE &&
                !local.inLocalTrash && !item.isTrashed && !item.isSuperseded
            ) {
                IdeaVoiceLink(id)
            }
        }
        // “Analysis” is folded to one line by default and opens on a tap; its “?” says
        // what the line means
        var analysisOpen by rememberSaveable(id) { mutableStateOf(false) }
        SectionCard {
            Row(Modifier.fillMaxWidth().clickable { analysisOpen = !analysisOpen }.testTag("idea_analysis_toggle"),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(mcc.app.programs.Language.text("Analysis"), style = MaterialTheme.typography.titleSmall)
                    if (!analysisOpen) Text(analysisLine(item, local, types), style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.testTag("idea_analysis_line"))
                }
                HelpDot("idea.analysis")
                Icon(if (analysisOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (analysisOpen) "Collapse analysis" else "Expand analysis")
            }
            if (analysisOpen) {
                var askQ by remember { mutableStateOf(false) }
                IdeaClassifyChips(item, local, types, onQuadrant = { askQ = true },
                    onHorizon = { h -> log { app.ideas.setHorizon(id, if (local.horizon == h) null else h) } },
                    onType = { c -> log { app.ideas.setType(id, if (local.type == c) null else c) } },
                    onNewType = { newType = true }, horizonHelp = { HelpDot("idea.horizon") })
                if (askQ) QuadrantDialog(item, local.quadrant, onPick = { q -> log { app.ideas.setQuadrant(id, q) } }, onDismiss = { askQ = false })
                Text("id: ${item.id}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                Text(createdText(item.created) + " (" + LocalZone.current.id + ")" + (local.source?.let { " · source · $it" } ?: ""),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                item.supersedes?.let { Text("replaces · $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline) }
            }
        }
        SectionCard("Actions") {
            val editHint = if (isLocalIdea) "Edit saves a revision in the phone vault. The original stays in history."
            else "Edit saves a new revision in MCC and keeps the original. You can restore items from quarantine for 30 days."
            Text(editHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ItemActions(item, onTrashed = { nav.popBackStack() })
        }
        if (local.revisions.isNotEmpty()) SectionCard("Phone edits") {
            local.revisions.asReversed().take(20).forEach { r ->
                Text("${r.ts.take(16).replace('T', ' ')}  ${r.field}: ${r.value ?: "removed"}", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (editTitle) TextInputDialog("Idea title", "title", initial = local.title ?: item.summary ?: "", singleLine = true,
            hint = "The new title is a local revision on this phone. MCC text remains unchanged.",
            onConfirm = { t -> if (log { app.ideas.setTitle(id, t) }) editTitle = false }, onDismiss = { editTitle = false }, help = "idea.edit", dismissOnConfirm = false)
        if (newType) TextInputDialog("New idea type", "name", singleLine = true, help = "idea.edit", hint = "For example, research",
            onConfirm = { name ->
                val code = "t" + Integer.toHexString(name.lowercase().hashCode()).take(8)
                if (log { app.ideas.addType(code, name); app.ideas.setType(id, code) }) newType = false
            }, onDismiss = { newType = false }, dismissOnConfirm = false)
        OutlinedButton(onClick = { nav.popBackStack() }) { Text(stringResource(R.string.ui_164)) }
    }
}

@Composable
private fun IdeaVoiceLink(ideaId: String) {
    val app = LocalApp.current
    val session = app.vault
    val epoch = session.accessEpoch.collectAsState().value
    if (!session.isOpen) return
    val scope = rememberCoroutineScope()
    var saving by remember(ideaId, epoch) { mutableStateOf(false) }
    var result by remember(ideaId, epoch) { mutableStateOf<Status?>(null) }

    TextButton(
        modifier = Modifier.testTag("idea_voice_link"),
        enabled = !saving,
        onClick = {
            if (!saving && session.isOpen && session.accessEpoch.value == epoch) {
                saving = true
                result = null
                scope.launch {
                    val status = try {
                        withContext(Dispatchers.IO) { app.localVoiceThoughtJournal.save(ideaId, epoch) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Status.UNAVAILABLE
                    }
                    if (session.isOpen && session.accessEpoch.value == epoch) {
                        saving = false
                        result = status
                    }
                }
            }
        },
    ) { Text(mcc.app.programs.Language.text("To profile")) }
    result?.let { status ->
        val message = when (status) {
            Status.APPLIED, Status.UNCHANGED -> "Link saved"
            Status.CONFLICT -> "Saved link belongs to a different revision"
            Status.LOCKED -> "Open the vault to save a link"
            Status.WRONG_PROFILE -> "Vault owner changed"
            Status.INVALID -> "Original voice recording unavailable"
            Status.UNAVAILABLE -> "Could not save link"
        }
        Text(message, Modifier.testTag("idea_voice_link_result"), style = MaterialTheme.typography.bodySmall)
    }
}
