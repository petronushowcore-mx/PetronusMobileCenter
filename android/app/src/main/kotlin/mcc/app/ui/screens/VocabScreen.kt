package mcc.app.ui.screens

import androidx.compose.runtime.saveable.rememberSaveable
import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mcc.app.LocalApp
import mcc.core.mcc.MccResult
import mcc.core.mcc.RuText
import mcc.core.vocab.VocabEditResult
import mcc.core.vocab.VocabRules
import mcc.core.vocab.VocabSearch
import mcc.core.vocab.VocabTerm

/**
 * MCC vocabulary. Tap a term to edit term / aliases / section; delete = MCC --vocab-del (to MCC's vocab trash);
 * add with a section. Edit: bridge `vocab-edit` (MCC's own functions, one save, old line to the trash) or, with an
 * old bridge, add-new-then-delete-old with rollback. Fuzzy search on top (local + MCC's own similar()).
 */
@Composable
fun VocabScreen() {
    val app = LocalApp.current
    val terms by app.repo.vocabTerms.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { app.repo.refreshVocab() }
    var q by rememberSaveable { mutableStateOf("") }
    var mccHits by remember { mutableStateOf<List<VocabTerm>>(emptyList()) }
    var edit by remember { mutableStateOf<VocabTerm?>(null) }
    var adding by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf<VocabTerm?>(null) }
    var busy by remember { mutableStateOf(false) }
    var lastError by remember { mutableStateOf<String?>(null) }
    val all = terms.value.orEmpty()
    LaunchedEffect(q) {
        mccHits = emptyList()
        if (q.isBlank() || "vocab-search" !in app.settings.bridgeCmds) return@LaunchedEffect
        delay(400)
        (app.client.vocabSearch(q.trim(), app.settings.bridgeCmds) as? MccResult.Ok)?.let { mccHits = it.value }
    }
    val shown = if (q.isBlank()) all else (VocabSearch.filter(all, q) + mccHits).distinctBy { it.key }

    fun cli(block: suspend () -> MccResult<mcc.core.mcc.CliReply>) {
        busy = true; lastError = null
        scope.launch {
            when (val r = block()) {
                is MccResult.Ok -> app.capture.messages.tryEmit(r.value.message.ifBlank { "Done" })
                is MccResult.Fail -> { lastError = r.message; app.capture.messages.tryEmit(r.message) }
            }
            busy = false; app.repo.refreshVocab()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(mcc.app.programs.Language.text("Dictionary"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = { app.repo.refreshVocabByUser() }) { Icon(Icons.Filled.Refresh, "Refresh") }
            }
            OutlinedTextField(q, { q = it.take(60) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null) }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_133)) },
                trailingIcon = { if (q.isNotEmpty()) IconButton(onClick = { q = "" }) { Icon(Icons.Filled.Clear, "Clear") } })
            if (terms.loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                terms.error?.let { item { ErrorText(it) } }
                lastError?.let { item { ErrorText(it) } }
                if (shown.isEmpty() && !terms.loading) item { Text(if (q.isBlank()) "Dictionary empty." else "No matches.") }
                if (q.isBlank()) {
                    VocabRules.SECTIONS.forEach { sec ->
                        val list = shown.filter { it.section == sec }
                        if (list.isNotEmpty()) {
                            item(key = "s_$sec") {
                                Text("${VocabRules.SECTION_RU[sec]} (${list.size})", style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary)
                            }
                            items(list, key = { it.key }) { t -> TermRow(t) { edit = t } }
                        }
                    }
                } else items(shown, key = { "f_" + it.key }) { t -> TermRow(t, showSection = true) { edit = t } }
                if (q.isBlank()) { item(key = "passport") { PassportSection() }; item(key = "langpacks") { LangPacksSection() } }
                item {
                    Text("Deleting or replacing an entry moves it to MCC dictionary trash (~/mcc/trash/vocab/). Retention defaults to ${mcc.core.v080.TrashPeriod.label(mcc.core.v080.TrashPeriod.DEFAULT)}, adjustable from ${mcc.core.v080.TrashPeriod.MIN} to ${mcc.core.v080.TrashPeriod.MAX}. To remove expired entries, tap Clear expired items in Settings → Trash cleanup or run trash-clean --kind=vocab --by=user.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text(stringResource(R.string.ui_134)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp))
    }

    edit?.let { old ->
        TermDialog("Edit term", old, onDelete = { edit = null; del = old }, onDismiss = { edit = null }) { new ->
            edit = null; busy = true; lastError = null
            scope.launch {
                when (val r = app.client.vocabEdit(old, new, app.settings.bridgeCmds)) {
                    is VocabEditResult.Done -> app.capture.messages.tryEmit("Saved" + (r.note?.let { ". $it" } ?: ""))
                    is VocabEditResult.Failed -> {
                        lastError = "Could not save · ${r.error}" + when {
                            r.rollbackError != null -> ". Rollback failed · ${r.rollbackError}. Check the dictionary."
                            r.rolledBack -> ". Changes rolled back. Dictionary unchanged."
                            else -> ""
                        }
                        app.capture.messages.tryEmit(lastError!!)
                    }
                }
                busy = false; app.repo.refreshVocab()
            }
        }
    }
    if (adding) TermDialog("New term", VocabTerm("misc", "", emptyList()), onDelete = null, onDismiss = { adding = false }) { new ->
        adding = false
        val heard = new.aliases.firstOrNull()?.removePrefix("~")
        cli { app.client.vocabAddIn(new.section, new.term, heard) }
        // extra aliases: one --vocab-add each (MCC stores them as "~" mishearings)
        new.aliases.drop(1).forEach { a -> cli { app.client.vocabAddIn(new.section, new.term, a.removePrefix("~")) } }
    }
    del?.let { t ->
        ConfirmDialog("Delete “${t.term}”?", "MCC moves the term to dictionary trash (--vocab-del).", "Delete",
            onConfirm = { cli { app.client.vocabDel(t.term) } }, onDismiss = { del = null }, help = "vocab.term")
    }
}

@Composable
private fun TermRow(t: VocabTerm, showSection: Boolean = false, onClick: () -> Unit) {
    MccCard(onClick = onClick) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            val tone = mcc.app.ui.theme.Tokens.vocab(t.section)
            Icon(tone.icon, null, tint = tone.color, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(t.term + if (showSection) "  · ${VocabRules.SECTION_RU[t.section] ?: t.section}" else "", style = MaterialTheme.typography.titleSmall)
                if (t.aliases.isNotEmpty()) Text(t.aliases.joinToString(", "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TermDialog(title: String, init: VocabTerm, onDelete: (() -> Unit)?, onDismiss: () -> Unit, onSave: (VocabTerm) -> Unit) {
    var term by remember { mutableStateOf(init.term) }
    var aliases by remember { mutableStateOf(init.aliases.joinToString(", ")) }
    var section by remember { mutableStateOf(init.section) }
    val problem = if (term.isBlank()) null else VocabRules.problem(term)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(title, "vocab.term") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(term, { term = it.take(VocabRules.TERM_MAX) }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_135)) }, singleLine = true,
                    isError = problem != null, modifier = Modifier.fillMaxWidth())
                problem?.let { ErrorText(it) }
                OutlinedTextField(aliases, { aliases = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_136)) }, modifier = Modifier.fillMaxWidth())
                Text(mcc.app.programs.Language.text("A leading “~” marks a recognition error. MCC saves new variants with “~” through the app."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(mcc.app.programs.Language.text("section"), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VocabRules.SECTIONS.forEach { s -> ToneFilterChip(section == s, { section = s }, VocabRules.SECTION_RU.getValue(s), mcc.app.ui.theme.Tokens.vocab(s)) }
                }
                if (onDelete != null) TextButton(onClick = onDelete) { Text(mcc.app.programs.Language.text("Move to trash"), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = term.isNotBlank() && problem == null, onClick = {
                val t = RuText.clean(term.trim())
                onSave(init.copy(term = t, aliases = VocabRules.aliases(aliases, t), section = section))
            }) { Text(stringResource(R.string.ui_105)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) } },
    )
}
