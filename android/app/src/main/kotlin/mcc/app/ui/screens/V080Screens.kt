@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import mcc.app.LocalApp
import mcc.app.service.MccService
import mcc.core.exec.Exec3111
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.RuText
import mcc.core.v080.Cloud
import mcc.core.v080.LedgerReceipt
import mcc.core.v080.Models
import mcc.app.ui.features.Screens
import mcc.core.v080.NoCall
import mcc.core.v080.PhoneVerdict

// Help-enabled hubs, model settings and execution panels.

@Composable
private fun T(text: String, muted: Boolean = true) = Text(RuText.clean(text), style = MaterialTheme.typography.bodySmall,
    color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)

private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.o() = this as? JsonObject
private fun JsonElement?.a() = (this as? JsonArray)?.toList().orEmpty()
private fun JsonElement?.txt(): String = when (this) { null -> ""; is JsonPrimitive -> contentOrNull ?: ""; else -> toString() }

/** Show progress and the outcome of an action. */
@Composable
fun ActionStatusLine(key: String) {
    val app = LocalApp.current
    val ops by app.v080.ops.collectAsState()
    val o = ops[key] ?: return
    if (o.running != null) { LinearProgressIndicator(Modifier.fillMaxWidth()); T(o.running) }
    o.message?.let { if (o.error) ErrorText(it) else T(it, muted = false) }
    o.detail?.let { T(it) }
}

// Contextual help.
/** the "?" next to a block title: opens the help card [id] (read-only) */
@Composable
fun HelpDot(id: String) {
    if (!LocalHelpDots.current) return
    val app = LocalApp.current
    val e = app.v080.help.byId(id)
    TextButton(onClick = { app.v080.openHelp(id) }, modifier = Modifier.semantics { contentDescription = "Help · " + (e?.title ?: id) }) { Text(stringResource(R.string.ui_4)) }
}

/** Disable help only for stateless previews without an app to display the card. */
val LocalHelpDots = androidx.compose.runtime.staticCompositionLocalOf { true }

/** a block title with its "?" */
@Composable
fun HelpTitle(title: String, id: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f)); HelpDot(id)
}

/** help id for a nav route (the "?" in the top bar) */
fun helpIdFor(app: mcc.app.MccApp, route: String?): String {
    val m = app.v080.help
    return route?.let { m.byRoute(it)?.id ?: m.byId(it)?.id } ?: "menu"
}

@Composable
fun HelpDialog(nav: NavHostController? = null) {
    val app = LocalApp.current
    val open by app.v080.helpOpen.collectAsState()
    val id = open ?: return
    val e = app.v080.help.byId(id)
    // Open the wiki section named in the help card.
    val sec = e?.let { app.exec.localWiki?.byTitle(it.wiki) }
    val openBtn: (@Composable () -> Unit)? = if (nav != null && sec != null) {
        { TextButton(onClick = { app.v080.closeHelp(); openWiki(nav, app, sec.id) }, modifier = Modifier.testTag("help.open")) { Text(mcc.app.programs.Language.text("Open")) } }
    } else null
    AlertDialog(
        onDismissRequest = { app.v080.closeHelp() },
        title = { Text(e?.title ?: "Help") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (e == null) T("No help card for “$id”") else {
                    Text(e.what); Text("How to " + e.how, style = MaterialTheme.typography.bodyMedium)
                    if (e.interactsWith.isNotEmpty()) {
                        T("Related")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            e.interactsWith.forEach { r -> val t = app.v080.help.byId(r)?.title ?: r
                                OutlinedButton(onClick = { app.v080.openHelp(r) }) { Text(t) } }
                        }
                    }
                    T("version ${e.appVersion ?: app.v080.help.appVersion} · wiki ${e.wiki}")
                }
            }
        },
        confirmButton = { TextButton(onClick = { app.v080.closeHelp() }) { Text(stringResource(R.string.ui_5)) } },
        // Navigate to the card’s screen and tab. Do not resolve routes requiring a runtime ID.
        dismissButton = openBtn,
    )
}

// ---- hubs ---------------------------------------------------------------------------------------------------------
/** A hub address uses route#tab to select the destination. */
object HubNav {
    val pending = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, String>?>(null)
    fun take(hub: String): String? = pending.value?.takeIf { it.first == hub }?.second?.also { pending.value = null }
}

/** Resolve a hub address. Return false for unresolved ID placeholders. */
const val MOVED_KEY = "mcc_moved"

/** Central entry point for task, card, result and idea detail navigation. */
fun push(nav: androidx.navigation.NavController, route: String, single: Boolean = false) {
    nav.navigate(route) { if (single) launchSingleTop = true }
    nav.currentBackStackEntry?.savedStateHandle?.set(MOVED_KEY, true)
}

/** Open the Help wiki tab at [sectionId]. */
fun openWiki(nav: NavHostController, app: mcc.app.MccApp, sectionId: String) {
    app.exec.refreshWiki(); app.exec.openWikiSection(sectionId); openRoute(nav, "help#wiki")
}

fun openRoute(nav: NavHostController, address: String): Boolean {
    val t = mcc.core.ui.RouteTab.resolve(address) ?: return false
    val h = t.hub; val tb = t.tab
    if (h != null && tb != null) HubNav.pending.value = h to tb
    if (nav.currentDestination?.route != t.route) {
        mcc.app.ui.screens.push(nav, t.route, single = true)
        // A linked screen shows Back in the top bar.
        nav.currentBackStackEntry?.savedStateHandle?.set(MOVED_KEY, true)
    }
    return true
}

/** Select the linked tab or the first tab. Reuse an existing hub on new links. */
@Composable
private fun hubTab(hub: String): androidx.compose.runtime.MutableState<String> {
    val tab = rememberSaveable(hub) { mutableStateOf(HubNav.take(hub) ?: mcc.core.ui.RouteTab.HUB_TABS.getValue(hub).first()) }
    val p by HubNav.pending.collectAsState()
    LaunchedEffect(p) { if (p?.first == hub) { tab.value = p!!.second; HubNav.pending.value = null } }
    return tab
}
/** hub tabs: one compact row; tapping the open tab says so (no silent button) */
@Composable
private fun Tabs(tabs: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    val app = LocalApp.current
    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tabs.forEach { (k, title) ->
            val t = mcc.app.programs.Language.text(title)
            ToneFilterChip(selected == k, {
                if (selected == k) app.exec.messages.tryEmit("Tab “$t” is already open") else onPick(k)
            }, t)
        }
    }
}

/** “Agenda”: Agenda / Task list / Handoffs - the tabs sit in the top bar (the strips keep their full height) */
val AGENDA_TABS = setOf("agenda", "tasks", "handoffs")

@Composable
fun AgendaTabs(current: String, nav: NavHostController) = Row(Modifier.horizontalScroll(rememberScrollState())) {
    Tabs(listOf("agenda" to "Agenda", "tasks" to "Task list", "handoffs" to "Handoffs"), current) {
        if (it != current) nav.navigate(it) { launchSingleTop = true; popUpTo("agenda") }
    }
}

@Composable
fun TrashHub() = Column(Modifier.fillMaxSize()) {
    var tab by hubTab("trash")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Tabs(listOf("tasks" to "Tasks", "exec" to "Execution", "files" to "Files"), tab) { tab = it } }
        HelpDot(when (tab) { "tasks" -> "trash.tasks"; "exec" -> "trash.exec"; else -> "trash.files" })
    }
    Box(Modifier.weight(1f)) { when (tab) { "tasks" -> TaskTrashScreen(); "exec" -> ExecTrashScreen(); else -> FileTrashPanel() } }
}

@Composable
private fun FileTrashPanel() {
    val app = LocalApp.current
    var tick by remember { mutableStateOf(0) }
    val files = remember(tick) { app.v080.fileTrash() }
    val journal = remember(tick) { app.v080.filesJournalLines() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FilesTrashNoAccess()   // Explain missing access before attempting trash cleanup.
        SectionCard("File trash (.MCC-Trash, ${mcc.core.v080.TrashPeriod.label()}, configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). Use Clear expired items in Settings → Trash cleanup to remove old files.") {
            T("File organization moves files, logs each move and supports rollback. Only files you discard appear here.")
            if (files.isEmpty()) T("empty") else files.take(100).forEach { T("• " + it.name, muted = false) }
            OutlinedButton(onClick = { tick++; app.exec.messages.tryEmit("File trash · ${files.size} items, organization log · ${journal.size} entries") }) { Text(stringResource(R.string.ui_6)) }
        }
        SectionCard("Organization log") {
            if (journal.isEmpty()) T("log empty") else journal.take(20).forEach { T(it.take(200)) }
            OutlinedButton(onClick = { app.v080.rollbackPlan() }) { Text(stringResource(R.string.ui_7)) }
            ActionStatusLine("files_rollback")
        }
    }
}

@Composable
fun FilesHub() = Column(Modifier.fillMaxSize()) {
    var tab by hubTab("files")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Tabs(listOf("files" to "Files", "sort" to "Organize", "storage" to "Storage"), tab) { tab = it } }
        HelpDot(when (tab) { "sort" -> "files.sort"; "storage" -> "files.storage"; else -> "files" })
    }
    Box(Modifier.weight(1f)) { when (tab) { "files" -> FilesScreen(); "sort" -> FilesSortPanel(); else -> StorageScreen() } }
}

@Composable
fun HelpHub() = Column(Modifier.fillMaxSize()) {
    var tab by hubTab("help")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Tabs(listOf("wiki" to "Wiki", "context" to "Context", "about" to "About", "map" to "Map"), tab) { tab = it } }
        HelpDot(when (tab) { "wiki" -> "help.wiki"; "context" -> "help.context"; "about" -> "help.about"; else -> "help.map" })
    }
    Box(Modifier.weight(1f)) { when (tab) { "wiki" -> WikiScreen(); "context" -> ContextScreen(); "about" -> AboutScreen(); else -> HelpMapPanel() } }
}

/** “Map”: every help card, read-only traversal (help-walk), export to MCC */
@Composable
private fun HelpMapPanel() {
    val app = LocalApp.current
    val map = app.v080.help
    val res by app.v080.results.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionCard("Help map") {
            T("Help cards · ${map.entries.size}")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { app.v080.exportHelpMap() }) { Text(stringResource(R.string.ui_8)) }
                OutlinedButton(onClick = { app.v080.call("help_check", "Checking help map via Termux…", { Exec3111("help-check") }) { o -> mcc.core.v080.HelpCheckView.summary(o) } }) { Text(stringResource(R.string.ui_9)) }
                OutlinedButton(onClick = { app.v080.call("help_walk", "Checking help links from menu…", { Exec3111("help-walk", "menu") }) { o ->
                    "reachable · ${o["walk"].o()?.get("cards").a().size.takeIf { it > 0 } ?: o["walk"].a().size} of ${map.entries.size} cards" } }) { Text(stringResource(R.string.ui_10)) }
            }
            ActionStatusLine("help_export"); ActionStatusLine("help_import"); ActionStatusLine("help_check"); ActionStatusLine("help_walk")
            res["help_check"]?.get("problems").a().take(10).forEach { T("• " + it.txt(), muted = false) }
            res["help_check"]?.let { mcc.core.v080.HelpCheckView.notOk(it).take(10).forEach { l -> T("• " + l, muted = false) } }
        }
        map.entries.forEach { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(e.title, style = MaterialTheme.typography.titleSmall) }
                HelpDot(e.id)
            }
        }
    }
}

/** “Settings”: General / Service / Cloud / Modes / Errors / Profile */
@Composable
fun SettingsHub(nav: NavHostController) = Column(Modifier.fillMaxSize()) {
    var tab by hubTab("settings")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Tabs(listOf("main" to "General", "service" to "Service", "cloud" to "Cloud", "modes" to "Modes",
            "errors" to "Errors", "profile" to "Profile"), tab) { tab = it } }
        HelpDot(when (tab) { "main" -> "settings"; "service" -> "settings.service"; "cloud" -> "settings.cloud"; "modes" -> "settings.modes"
            "errors" -> "settings.errors"; else -> "settings.profile" })
    }
    Box(Modifier.weight(1f)) { when (tab) { "main" -> SettingsScreen(openConnectors = { openRoute(nav, "connectors") }); "service" -> ServicePanel(); "cloud" -> CloudPanel(); "modes" -> ModesPanel()
        "errors" -> ErrorsPanel(); else -> ProfileScreen(nav) } }
}

// Automate everything
/** Keep the automation explanation visible below the switch and expose the local log. */
@Composable
fun AutomateAllCard() {
    val app = LocalApp.current
    var on by remember { mutableStateOf(app.settings.automateAll) }
    val rev by app.v080.automationRev.collectAsState()
    var showLog by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(on, { v -> on = v; app.v080.setAutomateAll(v) }, modifier = Modifier.testTag("automate_all"))
            Text(stringResource(R.string.automate_all), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            HelpDot("settings.automate_all")
        }
        Text(stringResource(R.string.automate_all_note), Modifier.testTag("automate_all_note"), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { showLog = !showLog }, modifier = Modifier.testTag("automate_all_log")) { Text(stringResource(R.string.automate_all_log)) }
        if (showLog) {
            val lines = remember(rev, showLog) { app.v080.automationLog.entries.takeLast(200).map { it.line() } }
            if (lines.isEmpty()) Text(stringResource(R.string.automate_all_log_empty), style = MaterialTheme.typography.bodySmall)
            lines.asReversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** Ask whether to remove expired items when automatic cleanup is disabled. */
@Composable
fun TrashPendingRequests() {
    val app = LocalApp.current
    val reqs by app.v080.pendingTrash.collectAsState()
    if (reqs.isNotEmpty()) HelpDot("settings.trash_pending") // Help card for the cleanup decision.
    reqs.forEach { r ->
        Text(r.text, Modifier.testTag("trash_pending_${r.kind}"), color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { app.v080.resolvePendingTrash(r, true, app.ideas) }, modifier = Modifier.testTag("trash_pending_clean_${r.kind}")) { Text(mcc.core.v080.TrashPending.cleanLabel(r.expired)) }
            OutlinedButton(onClick = { app.v080.resolvePendingTrash(r, false, app.ideas) }, modifier = Modifier.testTag("trash_pending_keep_${r.kind}")) { Text(stringResource(R.string.trash_pending_keep)) }
        }
    }
}

// Service and automatic startup.
/** “Remember auto-start”: the checkbox next to “Start all” (and on Settings / Service) */
@Composable
fun RememberAutostartRow() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val rev by app.settings.rev.collectAsState()
    val on = remember(rev) { app.settings.rememberAutostart }
    Row(Modifier.toggleable(on, role = Role.Checkbox) { v ->
        app.settings.rememberAutostart = v
        if (v) MccService.start(ctx) else MccService.stop(ctx)
        app.exec.messages.tryEmit(if (v) "Auto-start saved. The service keeps everything running and restarts after reboot" else "Auto-start off. Service stopped")
    }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, onCheckedChange = null)
        Text(mcc.app.programs.Language.text("Remember auto-start"), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        HelpDot("voice.autostart")
    }
}

@Composable
private fun ServicePanel() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val st by MccService.state.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard("Service and auto-start") {
            T("A foreground service starts and monitors the model and MCC (Start all). It retries after 15, 30, 60, 120 and 300 s. After three consecutive failures, it plays a sound and vibrates.")
            RememberAutostartRow()
            T("status · $st", muted = false)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { MccService.start(ctx); app.exec.messages.tryEmit("Service starting") }) { Text(stringResource(R.string.ui_11)) }
                OutlinedButton(onClick = { MccService.stop(ctx); app.exec.messages.tryEmit("Service stopped") }) { Text(stringResource(R.string.ui_12)) }
            }
        }
        SectionCard() {
            HelpTitle("Termux auto-start commands", "settings.termux_autostart")
            T("The app launches Termux via RUN_COMMAND (com.termux.permission.RUN_COMMAND). Complete these steps once in Termux.", muted = false)
            T("1. echo allow-external-apps=true >> ~/.termux/termux.properties")
            T("2. termux-setup-storage (shared Download/MCC folder)")
            T("3. With Remember auto-start on, the app restarts its own service after reboot without Termux:Boot.")
            T("4. Disable battery optimization for ${stringResource(R.string.app_name)} and Termux so Android can keep the service running.")
        }
    }
}

// ---- cloud gateway ---------------------------------------------------------------------------------------
@Composable
private fun CloudPanel() {
    val app = LocalApp.current
    val rev by app.settings.rev.collectAsState()
    var url by rememberSaveable { mutableStateOf(app.settings.cloudUrl) }
    var model by rememberSaveable { mutableStateOf(app.settings.cloudModel) }
    var key by remember { mutableStateOf("") }
    var askConsent by remember { mutableStateOf(false) }
    val cfg = remember(rev) { app.v080.cloudConfig() }
    val journal = remember(rev, app.v080.ops.collectAsState().value["cloud_test"]) { app.v080.cloudJournal(20) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard("Cloud (OpenAI-compatible endpoint)") {
            T("No default keys. The app encrypts your key with Android Keystore and hides it. Calls are logged without the key or text.")
            OutlinedTextField(url, { url = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_13)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(model, { model = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_14)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Cloud.checkUrl(url)?.takeIf { url.isNotBlank() }?.let { ErrorText(it) }
            OutlinedButton(onClick = { app.settings.cloudUrl = url; app.settings.cloudModel = model
                app.exec.messages.tryEmit("Cloud endpoint and model saved" + (Cloud.checkUrl(url)?.let { " (warning · $it)" } ?: "")) }) { Text(stringResource(R.string.ui_15)) }
            OutlinedTextField(key, { key = it }, label = { mcc.app.ui.screens.FieldLabel(if (cfg.hasKey) "Key saved (enter a new one)" else "API key") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { app.exec.messages.tryEmit(if (key.isBlank()) "Enter an API key" else app.v080.saveKey(key)); key = "" }) { Text(stringResource(R.string.ui_16)) }
                OutlinedButton(onClick = { app.exec.messages.tryEmit(app.v080.forgetKey()) }) { Text(stringResource(R.string.ui_17)) }
            }
        }
        // every card has its “?” saying what goes to the cloud; a stage the app does not send
        // anywhere says so under its name (Cloud.STAGE_NOTES)
        SectionCard("Cloud features") {
            Cloud.STAGES.forEach { (k, t) ->
                val on = k in cfg.stages
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).toggleable(on, role = Role.Checkbox) { v ->
                        app.settings.cloudStages = if (v) cfg.stages + k else cfg.stages - k
                        app.exec.messages.tryEmit("Cloud for “$t” · " + if (v) "on" else "off")
                        if (v && !cfg.consent) askConsent = true
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(on, onCheckedChange = null)
                        Column { Text(t); Cloud.STAGE_NOTES[k]?.let { T(it) } }
                    }
                    // Keep each help ID explicit so it can be matched to a help card.
                    HelpDot(when (k) { "card" -> "settings.cloud_card"; "files" -> "settings.cloud_files"
                        "vision" -> "settings.cloud_vision"; else -> "settings.cloud_help" })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).toggleable(cfg.consent, role = Role.Checkbox) { v -> if (v) askConsent = true else { app.settings.cloudConsent = false
                    app.exec.messages.tryEmit("Consent withdrawn. Cloud transfers stopped") } }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(cfg.consent, onCheckedChange = null); Text(stringResource(R.string.ui_18))
                }
                HelpDot("settings.cloud_consent")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { app.v080.cloudTest() }) { Text(stringResource(R.string.ui_19)) }
                HelpDot("settings.cloud_test")
            }
            ActionStatusLine("cloud_test")
        }
        SectionCard("Cloud log") { if (journal.isEmpty()) T("no calls yet") else journal.forEach { T(it.take(200)) } }
    }
    if (askConsent) ConfirmDialog("Cloud consent", "The app will send recording text or a file list to ${Cloud.provider(cfg.baseUrl)}. " +
        "Logs exclude keys and text. Withdraw consent here at any time.", "I agree",
        onConfirm = { app.settings.cloudConsent = true; app.exec.messages.tryEmit("Cloud consent granted") }, onDismiss = { askConsent = false },
        help = "settings.cloud_consent")
}

// Follow-up tone, context mode, task additions and language.
@Composable
private fun ModesPanel() {
    val app = LocalApp.current
    val rev by app.settings.rev.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard {
            HelpTitle("Follow-up tone without a wake word", "settings.nocall_tone")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NoCall.TONES.forEach { (k, t) -> ToneFilterChip(remember(rev) { app.settings.nocallTone } == k, {
                    app.settings.nocallTone = k
                    app.v080.call("tone", "Follow-up tone · $t…", { Exec3111("nocall-tone", k, byUser = true) }) { "tone · $t" } }, t) }
            }
            T("example · " + NoCall.question("buy bread", remember(rev) { app.settings.nocallTone }, 1))
            ActionStatusLine("tone")
        }
        SectionCard {
            HelpTitle("Context mode", "settings.context_mode")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("task" to "one context per task", "keep" to "keep context").forEach { (k, t) ->
                    ToneFilterChip(remember(rev) { app.settings.contextMode } == k, { app.settings.contextMode = k
                        app.v080.call("ctx", "Context mode · $t…", { Exec3111("context-mode", k, byUser = true) }) { "mode · $t" } }, t)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { app.v080.call("ctx", "Unloading model context…", { Exec3111("context-unload", byUser = true) }) { "context unloaded" } }) { Text(stringResource(R.string.ui_20)) }
                // the model retells what piled up, the counter gets the room back
                if (mcc.core.v080.ContextCompress.offered(remember(rev) { app.settings.contextMode }))
                    OutlinedButton(onClick = { app.v080.call("ctx", "Compressing context with a model summary…",
                        { Exec3111("context-compress", byUser = true) }) { mcc.core.v080.ContextCompress.okLine(it) } }) {
                        Text(stringResource(R.string.ui_165)) }
            }
            ActionStatusLine("ctx")
        }
        SectionCard {
            HelpTitle("Task additions", "settings.append_mode")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("ask" to "ask first", "auto" to "without asking").forEach { (k, t) ->
                    ToneFilterChip(remember(rev) { app.settings.appendMode } == k, { app.settings.appendMode = k
                        app.v080.call("amode", "Task additions · $t…", { Exec3111("append-mode", k, byUser = true) }) { "task additions · $t" } }, t)
                }
            }
            ActionStatusLine("amode")
        }
        SectionCard {
            // Validate trash retention against the configured range and display warnings by the field.
            HelpTitle("Trash retention", "settings.trash_days")
            var td by rememberSaveable { mutableStateOf(app.settings.trashDays.toString()) }
            T("Days before deleted tasks, execution items, files, ideas and MCC entries " +
                "expire. Current setting · " + mcc.core.v080.TrashPeriod.label(remember(rev) { app.settings.trashDays }) +
                ". Default ${mcc.core.v080.TrashPeriod.DEFAULT}, range ${mcc.core.v080.TrashPeriod.MIN} to ${mcc.core.v080.TrashPeriod.MAX}.")
            OutlinedTextField(td, { td = it.filter { c -> c.isDigit() }.take(5) }, label = { mcc.app.ui.screens.FieldLabel("Days in trash") },
                singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            Text(mcc.core.v080.TrashPeriod.WARNING, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val (n, err) = mcc.core.v080.TrashPeriod.parse(td)
                    // the storage period does not go below a basket's own period; refused with the reason
                    val refuse = n?.let { mcc.core.v080.TrashPeriod.storageCoversKinds(it, trashOwn(app)) }
                    if (n == null) app.exec.messages.tryEmit(err ?: "Could not save trash retention")
                    else if (refuse != null) app.exec.messages.tryEmit(refuse)
                    else {
                        app.settings.trashDays = n
                        app.exec.messages.tryEmit("Trash retention · " + mcc.core.v080.TrashPeriod.label(n) + " (saved on phone)")
                        app.v080.call("trashdays", "MCC trash retention · ${mcc.core.v080.TrashPeriod.label(n)}…",
                            { Exec3111("trash-days", n.toString(), byUser = true) }) { o -> "MCC trash · " + (o["trash_days"].o()?.s("days") ?: n.toString()) + " days" }
                    }
                }) { Text(mcc.app.programs.Language.text("Save")) }
                OutlinedButton(onClick = {
                    val refuse = mcc.core.v080.TrashPeriod.storageCoversKinds(mcc.core.v080.TrashPeriod.DEFAULT, trashOwn(app))
                    if (refuse != null) app.exec.messages.tryEmit(refuse)
                    else {
                        td = mcc.core.v080.TrashPeriod.DEFAULT.toString()
                        app.settings.trashDays = mcc.core.v080.TrashPeriod.DEFAULT
                        app.exec.messages.tryEmit("Default trash retention · ${mcc.core.v080.TrashPeriod.DEFAULT} days")
                        app.v080.call("trashdays", "Resetting MCC trash retention…",
                            { Exec3111("trash-days", mcc.core.v080.TrashPeriod.DEFAULT.toString(), byUser = true) }) { "MCC trash · ${mcc.core.v080.TrashPeriod.DEFAULT} days" }
                    }
                }) {
                    // “Default” on the button, the period in small letters under it
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(mcc.app.programs.Language.text("Default"))
                        Text(mcc.core.v080.TrashPeriod.label(mcc.core.v080.TrashPeriod.DEFAULT), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            ActionStatusLine("trashdays")
        }
        SectionCard {
            // Apply retention and cleanup independently per trash folder.
            HelpTitle("Trash cleanup", "settings.trash_clean")
            T("Each trash folder has a retention period (default ${mcc.core.v080.TrashPeriod.DEFAULT}, range ${mcc.core.v080.TrashPeriod.MIN} to ${mcc.core.v080.TrashPeriod.MAX}). " +
                "Clear expired items permanently deletes only entries older than that period. " +
                "Startup cleanup requires ${mcc.core.v080.TrashKinds.AUTO_CAVEAT} (off by default). In MCC it applies to ~/mcc/trash, execution, tasks and app recordings. In the app it applies to ideas and files. Other trash requires manual cleanup.")
            Text(mcc.core.v080.TrashPeriod.WARNING, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            val kinds = mcc.core.v080.TrashKinds.ALL
            var autoRev by remember { mutableStateOf(0) }
            val trashScope = androidx.compose.runtime.rememberCoroutineScope()
            TrashPendingRequests()
            LaunchedEffect(Unit) { app.v080.loadServerAuto().join(); autoRev++ }   // Load MCC cleanup flags from the server.
            kinds.forEach { (k, ru) ->
                var kd by rememberSaveable(k) { mutableStateOf(app.settings.trashKindDays(k).toString()) }
                HelpTitle(ru, when (k) { "mcc" -> "settings.trash_kind_mcc"; "exec" -> "settings.trash_kind_exec"; "task" -> "settings.trash_kind_task"; "app" -> "settings.trash_kind_app"; "revisions" -> "settings.trash_kind_revisions"; "agents" -> "settings.trash_kind_agents"; "vocab" -> "settings.trash_kind_vocab"; "ideas" -> "settings.trash_kind_ideas"; else -> "settings.trash_kind_files" })
                T("Retention · " + mcc.core.v080.TrashPeriod.label(remember(rev, k) { app.settings.trashKindDays(k) }), muted = false)
                // a period of its own set earlier above the storage period is said, not adjusted
                val own = remember(rev, k) { app.settings.trashKindOwn(k) }
                val storage = remember(rev) { app.settings.trashDays }
                own?.let { mcc.core.v080.TrashPeriod.kindWithinStorage(it, storage, ru) }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                if (k in mcc.core.v080.TrashPeriod.AUTO_KINDS) {   // Keep a separate switch for each automatic cleanup option.
                    var on by remember(k, autoRev) { mutableStateOf(app.settings.trashAuto(k)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(on, { v ->
                            if (k !in mcc.core.v080.TrashKinds.MCC) { on = v; app.settings.setTrashAuto(k, v)
                                app.exec.messages.tryEmit(ru + " · automatic cleanup · " + (if (v) "yes" else "no")) }
                            else { val old = on   // Revert the switch and report any failure to save it on MCC.
                                trashScope.launch { mcc.core.v080.ServerToggle.flip(old, v, { x -> on = x },
                                    { x -> app.v080.trashAutoOnServer(k, x) }, { m -> app.exec.messages.tryEmit("$ru: $m") })
                                    .let { r -> if (r == v) app.exec.messages.tryEmit(ru + " · automatic cleanup · " + (if (v) "yes" else "no")) } } } },
                            modifier = Modifier.testTag("trash_auto_$k"))
                        mcc.app.ui.screens.WordSafeText("Clean automatically", Modifier.weight(1f))   // Automatic trash cleanup.
                        HelpDot(when (k) { "mcc" -> "settings.trash_auto_mcc"; "exec" -> "settings.trash_auto_exec"; "task" -> "settings.trash_auto_task"; "app" -> "settings.trash_auto_app"; "ideas" -> "settings.trash_auto_ideas"; else -> "settings.trash_auto_files" })
                    }
                    if (k in mcc.core.v080.AppTrashAuto.NEEDS_STORAGE) FilesTrashNoAccess()   // Show missing storage access explicitly.
                }
                OutlinedTextField(kd, { kd = it.filter { c -> c.isDigit() }.take(5) }, label = { mcc.app.ui.screens.FieldLabel("Retention in days") },
                    singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val (n, err) = mcc.core.v080.TrashPeriod.parse(kd)
                        // the purge period is at most the storage period; refused with the reason, not adjusted
                        val refuse = n?.let { mcc.core.v080.TrashPeriod.kindWithinStorage(it, app.settings.trashDays, ru) }
                        if (n == null) app.exec.messages.tryEmit(err ?: "Could not save retention")
                        else if (refuse != null) app.exec.messages.tryEmit(refuse)
                        else {
                            app.settings.setTrashKindDays(k, n)
                            app.exec.messages.tryEmit(ru + ": " + mcc.core.v080.TrashPeriod.label(n) + " (saved on phone)")
                            if (k in mcc.core.v080.TrashKinds.MCC) app.v080.call("trashkind", ru + ": " + mcc.core.v080.TrashPeriod.label(n) + "...",
                                { if (k == "mcc") Exec3111("trash-days", n.toString(), byUser = true) else Exec3111("trash-kinds", n.toString(), mapOf("kind" to k), byUser = true) }) { ru + ": " + n + " days" }
                        }
                    }) { Text(mcc.app.programs.Language.text("Save retention")) }
                    OutlinedButton(onClick = {
                        if (k in mcc.core.v080.TrashKinds.MCC) app.v080.call("trashkind", ru + " · cleaning…",
                            { Exec3111("trash-clean", null, mapOf("kind" to k), byUser = true) }) { o -> ru + ": " + mcc.core.v080.TrashKinds.cleanedRu(o) }
                        else app.v080.purgeAppTrash(k, app.ideas)
                    }) { Text(mcc.app.programs.Language.text("Clear expired items")) }
                }
            }
            ActionStatusLine("trashkind")
        }
        SectionCard {
            HelpTitle("Language", "settings.language")
            T("English")
        }
        SectionCard {
            HelpTitle("Ledger key fingerprint", "settings.ledger_key")
            // Keep the option to remove an existing fingerprint. There is no signature verifier.
            T("The app cannot verify Ledger receipt signatures. Without a saved fingerprint, receipts show “signature unverified”.")
            var saved by remember { mutableStateOf(app.settings.ledgerFpr) }
            if (saved.isNotBlank()) {
                ErrorText("Saved fingerprint $saved. While set, all receipts show " +
                    "“${LedgerReceipt.Verification.FAILED.ru}”.")
                OutlinedButton(onClick = { app.settings.ledgerFpr = ""; saved = ""
                    app.exec.messages.tryEmit("Ledger fingerprint removed. Receipts show “signature unverified” again.") },
                    modifier = Modifier.testTag("ledger_fpr_remove")) { Text(mcc.app.programs.Language.text("Remove fingerprint")) }
            }
        }
    }
}

// Error log and monitoring.
@Composable
private fun ErrorsPanel() {
    val app = LocalApp.current
    val res by app.v080.results.collectAsState()
    val ops by app.v080.ops.collectAsState()
    val local = remember(ops) { app.v080.appErrors(50) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard("MCC error log") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { app.v080.call("errwatch", "Checking for new MCC errors…", { Exec3111("errwatch") }) { o -> "new · ${o["new"].a().size}" } }) { Text(stringResource(R.string.ui_23)) }
                OutlinedButton(onClick = { app.v080.call("errors", "Reading MCC error log…", { Exec3111("errors") }) { o -> "errors in log · ${o["errors"].a().size}" } }) { Text(stringResource(R.string.ui_24)) }
            }
            ActionStatusLine("errwatch"); ActionStatusLine("errors")
        }
        // Collect sanitized logs for the last hour. Require logs_upload for transmission.
        SectionCard("Logs") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { app.v080.sendLogs() }) { Text(mcc.app.programs.Language.text("Send logs")) }
                HelpDot("settings.logs")
            }
            // Configure GitHub and its upload switch under Connectors.
            T("The archive stays on this phone (~/mcc/logs-out and Download/MCC). Only the Send logs to my GitHub option in Connectors → GitHub allows upload to branch ${mcc.core.logs.GitHubLogs.BRANCH} in your GitHub.")
            ActionStatusLine("logs")
            (res["errors"] ?: res["errwatch"])?.get("errors").a().take(30).forEach { e -> val o = e.o()
                T((o?.s("at") ?: "") + " " + (o?.s("source") ?: o?.s("stage") ?: "") + ": " + (o?.s("error") ?: o?.s("text") ?: e.txt()), muted = false) }
        }
        SectionCard("App errors") { if (local.isEmpty()) T("no errors") else local.forEach { T((it.s("at") ?: "") + " " + (it.s("stage") ?: "") + ": " + (it.s("error") ?: ""), muted = false) } }
    }
}

// Model manager
private fun mem(ctx: Context): Pair<Long, Long> = runCatching {
    val mi = ActivityManager.MemoryInfo(); (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
    (mi.totalMem shr 20) to (mi.availMem shr 20) }.getOrDefault(0L to 0L)

@Composable
fun ModelsScreen() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val res by app.v080.results.collectAsState()
    val rev by app.settings.rev.collectAsState()
    val dl by app.v080.download.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    var own by remember { mutableStateOf(app.v080.ownGguf()) }
    val choice = remember(rev) { app.settings.modelChoice }
    val (ram, avail) = remember { mem(ctx) }
    val list = (res["models"]?.get("models").o())?.let { Models.parse(it) }.orEmpty()
    val found = (res["search"]?.get("search").o())?.let { Models.parse(it) }.orEmpty()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard {
            HelpTitle("Models by number", "models")
            T("Phone RAM · $ram MB, $avail MB free. A model may fit, fit with limits or be too large. Estimates use file size. Measurements use actual runs.")
            choice?.let { T("selected · $it", muted = false) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { app.v080.call("models", "Reading model list…", { Exec3111("models") }) { o -> "models · ${o["models"].o()?.get("models").a().size}" } }) { Text(stringResource(R.string.ui_25)) }
                OutlinedButton(onClick = { app.v080.call("models", "Checking the online catalog…", { Exec3111("models", opts = mapOf("online" to "1")) }) { o -> "models · ${o["models"].o()?.get("models").a().size}" } }) { Text(stringResource(R.string.ui_26)) }
            }
            ActionStatusLine("models"); ActionStatusLine("download"); ActionStatusLine("install")
            dl?.let { T("downloaded ${it.first} · ${it.second shr 20} MB", muted = false) }
            list.forEach { m -> ModelRowUi(m, choice) }
        }
        SectionCard {
            HelpTitle("Search Hugging Face", "models.search")
            OutlinedTextField(q, { q = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_27)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { if (q.isBlank()) app.exec.messages.tryEmit("Enter a search term") else
                app.v080.call("search", "Searching for “$q”…", { Exec3111("models-search", opts = mapOf("text" to q)) }) { o -> "found · ${o["search"].o()?.get("results").a().size}" } }) { Text(stringResource(R.string.ui_28)) }
            ActionStatusLine("search")
            found.forEach { m -> ModelRowUi(m, choice) }
        }
        SectionCard {
            HelpTitle("Local GGUF files (use in place)", "models.gguf")
            if (own.isEmpty()) T("No .gguf files in Download or Download/MCC/models")
            own.forEach { f -> val v = PhoneVerdict.of(f.length() shr 20, ram, avail)
                T("${f.name} · ${f.length() shr 20} MB · ${v.text} (${v.basis})", muted = false)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { app.settings.modelChoice = f.name
                        app.v080.call("install", "Setting ${f.name} as primary…", { Exec3111("model-install", opts = mapOf("slot" to "light", "file" to f.path), byUser = true) }) { "primary · ${f.name}" } }) { Text(stringResource(R.string.ui_29)) }
                    OutlinedButton(onClick = { app.v080.call("install", "Setting ${f.name} as assistant…", { Exec3111("model-install", opts = mapOf("slot" to "helper", "file" to f.path), byUser = true) }) { "assistant · ${f.name}" } }) { Text(stringResource(R.string.ui_30)) }
                }
            }
            OutlinedButton(onClick = { own = app.v080.ownGguf(); app.exec.messages.tryEmit("Local GGUF files · ${own.size}") }) { Text(stringResource(R.string.ui_31)) }
        }
        SectionCard {
            HelpTitle("Assistant and Ollama", "models.helper")
            T("The assistant is a lightweight 2–5B model for follow-up and word coverage questions. Connect on-device Ollama in Cloud using http://127.0.0.1:11434/v1.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { app.v080.call("slots", "Reading model slots…", { Exec3111("model-slots") }) { o -> "slots · " + (o["slots"].o()?.entries?.joinToString(", ") { "${it.key}=${it.value.o()?.s("file") ?: it.value.txt()}" } ?: "-") } }) { Text(stringResource(R.string.ui_32)) }
                OutlinedButton(onClick = { app.v080.ollamaTags() }) { Text(stringResource(R.string.ui_33)) }
            }
            ActionStatusLine("slots"); ActionStatusLine("ollama")
        }
        SectionCard {
            HelpTitle("Model licenses", "models.licenses")
            T("Model weights are separate downloads. Read the Gemma Terms of Use and Llama Community License before downloading those models. For Qwen, Phi and Mistral, see the license on each model card.")
        }
    }
}

@Composable
private fun ModelRowUi(m: mcc.core.v080.ModelRow, choice: String?) {
    val app = LocalApp.current
    val license = m.license + if (m.licenseSeparate) " (separate terms)" else ""
    Text("${m.n}. ${m.file}" + if (choice == m.file) "  ✓" else "", style = MaterialTheme.typography.titleSmall)
    T(listOfNotNull(m.repo, m.bytes?.let { "${it shr 20} MB" }, Models.clean(m.verdictRu) + " (${m.basis})", license, if (m.present) "on phone" else null).joinToString(" · "), muted = false)
    m.licenseNote?.let { T(it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { app.settings.modelChoice = m.file; app.exec.messages.tryEmit("Selection saved · ${m.n}. ${m.file}") }) { Text(stringResource(R.string.ui_34)) }
        if (!m.present) OutlinedButton(onClick = {
            // a name hfFileUrl refuses is said in the bar, not thrown out of the tap
            val url = m.url ?: m.repo?.let { r -> runCatching { mcc.core.v080.Download.hfFileUrl(r, m.file) }
                .getOrElse { e -> app.exec.messages.tryEmit("Download " + (e.message ?: "could not build URL")); return@OutlinedButton } }
            if (url == null) app.exec.messages.tryEmit("Missing model download URL") else
                app.v080.downloadModel(url, m.file, m.sha256, "light", m.repo, m.license)
        }) { Text(stringResource(R.string.ui_35)) }
    }
}

// ---- “Organize files” ----------------------------------------------------------------------------------
@Composable
fun FilesSortPanel() {
    val app = LocalApp.current
    val plan by app.v080.plan.collectAsState()
    var dir by rememberSaveable { mutableStateOf("/storage/emulated/0/Download") }
    var vision by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard {
            HelpTitle("Organize files", "files.sort")
            T("MCC suggests folders by type and date, using the model if available. Uncheck any files to skip, then tap Organize. Every move is logged and reversible. Nothing is deleted.")
            OutlinedTextField(dir, { dir = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_36)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(Modifier.toggleable(vision, role = Role.Checkbox) { v -> vision = v
                app.exec.messages.tryEmit(if (v) "Image descriptions unavailable in the app and MCC. The plan flags images only." else "Images by name and date only") },
                verticalAlignment = Alignment.CenterVertically) { Checkbox(vision, onCheckedChange = null); Text(stringResource(R.string.ui_37)) }
            OutlinedButton(onClick = {
                if (vision) Cloud.allowed(app.v080.cloudConfig(), "vision")?.let { app.exec.messages.tryEmit("Cloud image processing · $it"); return@OutlinedButton }
                app.v080.proposePlan(dir, vision) }) { Text(stringResource(R.string.ui_38)) }
            ActionStatusLine("files_plan")
        }
        plan?.let { p ->
            SectionCard("Plan ${p.planId.take(8)} · ${p.ops.count { it.checked }} of ${p.ops.size}") {
                T(p.basisRu); p.modelError?.let { ErrorText("model · $it") }
                if (p.dropped.isNotEmpty()) ErrorText("Server suggestions excluded · ${p.dropped.size}. " + p.dropped.first())
                p.ops.take(200).forEach { op ->
                    Row(Modifier.toggleable(op.checked, role = Role.Checkbox) { v ->
                        app.v080.plan.value = p.copy(ops = p.ops.map { if (it.i == op.i) it.copy(checked = v) else it })
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(op.checked, onCheckedChange = null)
                        // the whole path the file goes to, not only the folder name
                        T("${op.src.substringAfterLast('/')} -> ${op.dst} (${op.reason})", muted = false)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { confirm = true }) { Text(stringResource(R.string.ui_39)) }
                    OutlinedButton(onClick = { app.v080.rollbackPlan() }) { Text(stringResource(R.string.ui_40)) }
                    OutlinedButton(onClick = { app.v080.plan.value = null; app.exec.messages.tryEmit("Plan removed. Files unchanged") }) { Text(stringResource(R.string.ui_41)) }
                }
                ActionStatusLine("files_apply"); ActionStatusLine("files_rollback")
            }
        }
    }
    if (confirm) ConfirmDialog("Organize files", "Move selected files (${plan?.ops?.count { it.checked } ?: 0}). Nothing is deleted. Tap Roll back to undo.",
        "Organize", onConfirm = { app.v080.applyPlan() }, onDismiss = { confirm = false }, help = "files.sort_confirm")
}

// Card panels for additions, wake words, witness chain and cloud.
@Composable
fun CardV080Panels(id: String) {
    val app = LocalApp.current
    val res by app.v080.results.collectAsState()
    var text by rememberSaveable(id) { mutableStateOf("") }
    var target by rememberSaveable(id) { mutableStateOf("") }
    val pv = res["append_preview:$id"]?.get("preview").o()
    SectionCard {
        HelpTitle("Extend task", "card.append")
        T("Add subtasks to task #N. Preview, then tap Apply. Undoing a revision moves it to trash.")
        OutlinedTextField(target, { target = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_42)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(text, { text = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_43)) }, modifier = Modifier.fillMaxWidth())
        val tgt = target.trim().ifBlank { id }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { if (text.isBlank()) app.exec.messages.tryEmit("Describe what to add") else
                app.v080.call("append_preview:$id", "Previewing additions…", { Exec3111("append-preview", tgt, mapOf("text" to text, "source" to id)) }) { o ->
                    "subtasks in preview · ${o["preview"].o()?.get("add").a().size.takeIf { it > 0 } ?: o["preview"].o()?.get("subtasks").a().size}" } }) { Text(stringResource(R.string.ui_44)) }
            Button(onClick = { val sha = pv?.s("preview_sha256")
                if (sha == null) app.exec.messages.tryEmit("Preview first") else
                app.v080.call("append_apply:$id", "Applying additions…", { Exec3111("append-apply", tgt, mapOf("text" to text, "source" to id, "plan" to sha), byUser = true) }) { o ->
                    "updated · revision ${o["result"].o()?.s("rev") ?: "?"}" } }) { Text(stringResource(R.string.ui_45)) }
            OutlinedButton(onClick = { app.v080.call("append_hist:$id", "Reading revision history…", { Exec3111("append-history", tgt) }) { o ->
                "revisions · ${o["history"].a().size}, chain " + if (o.s("chain_ok") == "true") "intact" else "has issues" } }) { Text(stringResource(R.string.ui_46)) }
            OutlinedButton(onClick = { val last = res["append_hist:$id"]?.get("history").a().lastOrNull().o()?.s("rev")
                if (last == null) app.exec.messages.tryEmit("Open History first to get the revision number for undo") else
                app.v080.call("append_undo:$id", "Undoing revision $last…", { Exec3111("append-undo", tgt, mapOf("rev" to last), byUser = true) }) { "revision $last undone (in trash)" } }) { Text(stringResource(R.string.ui_47)) }
        }
        pv?.let { p -> T("preview for #${p.s("n") ?: "?"}: " + (p["add"] ?: p["subtasks"]).a().joinToString("; ") { it.o()?.s("title") ?: it.txt() }, muted = false) }
        ActionStatusLine("append_preview:$id"); ActionStatusLine("append_apply:$id"); ActionStatusLine("append_hist:$id"); ActionStatusLine("append_undo:$id")
        res["append_hist:$id"]?.get("history").a().takeLast(5).forEach { h -> T("• " + (h.o()?.s("rev") ?: "") + " " + (h.o()?.s("at") ?: "") + " " + (h.o()?.s("text") ?: "")) }
    }
    val ask = res["nocall:$id"]?.get("ask").o()
    SectionCard {
        HelpTitle("Without wake word", "card.nocall")
        OutlinedButton(onClick = { app.v080.call("nocall:$id", "Asking how to handle the recording…", { Exec3111("nocall-ask", id) }) { o -> o["ask"].o()?.s("question") ?: "question ready" } }) { Text(stringResource(R.string.ui_48)) }
        ask?.let { a ->
            T(a.s("question") ?: "", muted = false)
            OutlinedButton(onClick = { val q = a.s("question") ?: ""; app.speaker.speak(q)
                app.exec.messages.tryEmit("Reading question aloud with phone voice (" + app.speaker.status + ")") }) { Text(stringResource(R.string.ui_49)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NoCall.CHOICES.forEach { (k, t) -> OutlinedButton(onClick = {
                    if (k == "append" && target.isBlank()) app.exec.messages.tryEmit("Enter #N in the Task field above to add to that task") else
                    app.v080.call("nocall_choose:$id", "$t...", { Exec3111("nocall-choose", id, buildMap { put("choice", k); if (k == "append") put("target", target.trim()) }, byUser = true) }) { "done · $t" } }) { Text(t) } }
            }
        }
        ActionStatusLine("nocall:$id"); ActionStatusLine("nocall_choose:$id")
    }
    SectionCard {
        HelpTitle("Witness chain", "card.chain")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { app.v080.call("chain:$id", "Checking chain…", { Exec3111("chain", id) }) { o ->
                "links · ${o["chain"].o()?.get("links").a().size.takeIf { it > 0 } ?: o["chain"].a().size}, " + if (o.s("chain_ok") == "true") "chain intact" else "issues · " + o["problems"].a().joinToString("; ") { it.txt() } } }) { Text(stringResource(R.string.ui_50)) }
            OutlinedButton(onClick = { app.v080.call("chain_export:$id", "Exporting chain…", { Exec3111("chain-export", id) }) { o -> "exported · " + (o["chain"].o()?.s("file") ?: o["chain"].txt().take(80)) } }) { Text(stringResource(R.string.ui_51)) }
        }
        ActionStatusLine("chain:$id"); ActionStatusLine("chain_export:$id")
    }
    SectionCard {
        HelpTitle("Compose in the cloud", "settings.cloud")
        T("With cloud cards enabled and your consent, MCC sends a task to the cloud and checks word coverage in the response as usual.")
        OutlinedButton(onClick = { app.v080.cloudCard(id) }) { Text(stringResource(R.string.ui_52)) }
        ActionStatusLine("cloudcard:$id")
    }
}

// ---- task: Ledger receipt + why “Start execution” cannot run -------------------------------------------------
@Composable
fun LedgerPanel(item: CaptureItem, mccLabel: String?) {
    val app = LocalApp.current
    var paste by rememberSaveable(item.id) { mutableStateOf("") }
    var state by remember(item.id) { mutableStateOf<LedgerReceipt.State?>(null) }
    SectionCard {
        HelpTitle("Ledger receipt", "task.ledger")
        T("according to MCC · " + (mccLabel ?: "no receipt"), muted = false)
        T("A receipt without an outcome is incomplete and does not count as a Ledger entry.")
        OutlinedTextField(paste, { paste = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_53)) }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = {
            val o = runCatching { Json.parseToJsonElement(paste).jsonObject }.getOrNull()
            val s = LedgerReceipt.state(o, item.revision?.revision, app.settings.ledgerFpr.ifBlank { null })
            state = s; app.exec.messages.tryEmit("Ledger: ${s.label}")
        }) { Text(stringResource(R.string.ui_54)) }
        state?.let { T("phone check · ${it.label}", muted = false) }
    }
}

/** Show the failure reason and remedy from the MCC start check. */
@Composable
fun StartCheckLine(id: String) {
    val app = LocalApp.current
    val res by app.v080.results.collectAsState()
    res["start:$id"]?.get("check").o()?.let { c ->
        if (c.s("can_start") == "true") T("ready to run · ${c.s("reason") ?: ""}", muted = false)
        else { ErrorText("cannot run · ${c.s("reason") ?: "?"}"); c.s("fix")?.let { T("action · $it", muted = false) } }
    }
    ActionStatusLine("start:$id")
}

fun startCheck(app: mcc.app.MccApp, id: String) =
    app.v080.call("start:$id", "Checking whether this can run…", { Exec3111("start-check", id) }) { o ->
        o["check"].o()?.let { c -> if (c.s("can_start") == "true") "ready to run" else "cannot run · " + (c.s("reason") ?: "?") } ?: "No response from MCC" }

// Recording queue on the home screen.
@Composable
fun CardQueuePanel(nav: androidx.navigation.NavController) {
    val app = LocalApp.current
    val res by app.v080.results.collectAsState()
    val q = res["queue"]?.get("queue").o()
    SectionCard {
        HelpTitle("Card queue", "voice.queue")
        T("Recordings wait for the model to create a summary card. Follow the active recording, current stage and queue size.")
        OutlinedButton(onClick = { app.v080.cardQueue() }) { Text(stringResource(R.string.ui_55)) }
        ActionStatusLine("queue")
        ActionStatusLine("queue_retry")
        if (q != null) {
            val jobs = q["jobs"].a().mapNotNull { it.o() }
            if (jobs.isEmpty()) T("Queue empty. All cards ready.")
            jobs.forEach { j ->
                val id = j.s("id") ?: return@forEach
                val st = j.s("state_ru") ?: j.s("state") ?: "?"
                val stage = j.s("stage")?.let { " · stage · $it" } ?: ""
                val el = j.s("elapsed_s")?.let { " · ${it} s" } ?: ""
                T("$id: $st$stage$el", muted = false)
                j.s("error")?.let { T("error · $it" + (j.s("next_in_s")?.let { n -> " · retry in $n s" } ?: "")) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { mcc.app.ui.screens.push(nav, Screens.card(id)) }) { Text("Open card $id") }
                    if (j.s("state") in setOf("error", "failed")) TextButton(onClick = { app.v080.cardRetry(id) }) { Text("Retry $id") }
                }
            }
        }
    }
}

/** “Start all” help anchor on the main screen (voice.raise_all) */
@Composable
fun RaiseAllHelpRow() = HelpTitle("Start all · model, bridge and MCC", "voice.raise_all")

// ---- Agenda: recorded on the phone, not yet in the Agenda (agenda.phone_only) --------------------------------------
@Composable
fun PhoneOnlyPanel(inAgenda: Set<String>, items: List<mcc.core.mcc.CaptureItem>, nav: androidx.navigation.NavController) {
    val left = mcc.core.exec.Pipeline.phoneOnly(inAgenda, items)
    SectionCard {
        HelpTitle("Phone entries awaiting Agenda (${left.size})", "agenda.phone_only")
        if (left.isEmpty()) T("All phone entries are already in Agenda.")
        left.take(20).forEachIndexed { i, it0 ->
            if (i > 0) androidx.compose.material3.HorizontalDivider()
            T("${it0.id}: " + (it0.summary ?: it0.text.take(80)) + (it0.status?.let { s -> " · $s" } ?: ""), muted = false)
            TextButton(onClick = { mcc.app.ui.screens.push(nav, Screens.card(it0.id)) }) { Text("Open ${it0.id}") }
        }
        if (left.size > 20) T("and ${left.size - 20} more. See Tasks.")
    }
}


/** the baskets that have a period of their own, by name; the others follow the storage period */
private fun trashOwn(app: mcc.app.MccApp): Map<String, Int> =
    mcc.core.v080.TrashKinds.ALL.mapNotNull { (k, ru) -> app.settings.trashKindOwn(k)?.let { ru to it } }.toMap()

// Connectors.
/** the connectors this version can connect, each in its own tab; the list grows with the next connectors */
private val CONNECTORS = listOf("github" to "GitHub")

/** Give each external service its own tab and list supported types under Add connector. */
@Composable
fun ConnectorsScreen() = Column(Modifier.fillMaxSize()) {
    val app = LocalApp.current
    var tab by rememberSaveable { mutableStateOf(CONNECTORS.first().first) }
    var adding by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Tabs(CONNECTORS, tab) { tab = it } }
        HelpDot("connectors")
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (tab) {
            "github" -> SectionCard("GitHub") {
                val repo = app.v080.github.repo
                T(if (repo.isBlank()) "No repository selected. MCC in Termux sends logs to the capture repository." else "Repository · $repo")
                GitHubLogsSetup(app)
            }
        }
        OutlinedButton(onClick = { adding = true }, modifier = Modifier.testTag("connectors_add")) { Text(mcc.app.programs.Language.text("Add connector")) }
    }
    if (adding) AlertDialog(onDismissRequest = { adding = false },
        title = { HelpTitle("Add connector", "connectors") },
        text = { Column { T("Connectors supported by this MCC version", muted = false)
            CONNECTORS.forEach { (id, name) -> TextButton(onClick = { tab = id; adding = false }) { Text(name) } } } },
        confirmButton = { TextButton(onClick = { adding = false }) { Text(mcc.app.programs.Language.text("Close")) } })
}

/** Keep the repository and protected token on the phone. Never echo the token. */
@Composable
fun GitHubLogsSetup(app: mcc.app.MccApp) {
    val gh = app.v080.github
    var repo by rememberSaveable { mutableStateOf(gh.repo) }
    var tok by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(gh.hasToken) }
    var on by remember { mutableStateOf(gh.uploadOn) }
    var ask by remember { mutableStateOf(false) }
    OutlinedTextField(value = repo, onValueChange = { repo = it }, label = { mcc.app.ui.screens.FieldLabel("Log repository") },
        placeholder = { Text(mcc.core.logs.GitHubLogs.REPO_PLACEHOLDER) }, singleLine = true)
    T("If blank, MCC in Termux uses the capture repository (~/mcc/capture/repo.conf) and its existing token. Prefer a private repository.")
    OutlinedTextField(value = tok, onValueChange = { tok = it }, label = { mcc.app.ui.screens.FieldLabel(if (saved) "Token saved (enter a new one)" else "GitHub token") },
        singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = {
            gh.repo = repo; if (tok.isNotBlank()) { gh.saveToken(tok); tok = ""; saved = true }
            app.v080.emit(if (mcc.core.logs.GitHubLogs.ownerRepo(repo) == null && repo.isNotBlank()) "Enter owner/repo" else "GitHub log settings saved on phone")
        }) { Text(mcc.app.programs.Language.text("Connect your GitHub")) }
        HelpDot("settings.github")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = on, onCheckedChange = { if (it) ask = true else { on = false; gh.uploadOn = false } })
        Text(mcc.app.programs.Language.text("Send logs to my GitHub"))
    }
    if (ask) AlertDialog(onDismissRequest = { ask = false },
        title = { HelpTitle("Send logs to cloud", "settings.github") },
        text = { Text("You take responsibility for cloud uploads. The archive goes to branch ${mcc.core.logs.GitHubLogs.BRANCH} in your GitHub repository. Secrets are removed, but transcripts and error text remain. MCC cannot check who has access or retract uploads. MCC in Termux does not send these logs.") },
        confirmButton = { TextButton(onClick = { on = true; gh.uploadOn = true; ask = false }) { Text(mcc.app.programs.Language.text("Enable")) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text(mcc.app.programs.Language.text("Cancel")) } })
}


/** Recheck All files access on return and show why file trash may be unavailable. */
@androidx.compose.runtime.Composable
fun FilesTrashNoAccess() {
    val app = LocalApp.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var granted by remember { mutableStateOf(app.v080.trashAccess("files")) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) granted = app.v080.trashAccess("files") }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    if (granted) return
    val appName = stringResource(R.string.app_name)
    Column(Modifier.fillMaxWidth().testTag("files_trash_no_access"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(mcc.core.v080.AppTrashAuto.NO_ACCESS.replaceFirstChar { it.uppercase() } + ". Enable All files access for $appName in phone settings.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = {
            val ok = mcc.app.files.FmEnv.start(ctx, mcc.app.files.FmEnv.allFilesIntent(ctx), mcc.app.files.FmEnv.allFilesFallbackIntent())
            app.v080.automationLog.decision("file trash · " + (if (ok) "opened access settings" else "could not open access settings"))
            app.exec.messages.tryEmit(if (ok) "In settings, enable All files access for $appName and return." else "Open phone settings → Apps → $appName manually.")
        }, modifier = Modifier.testTag("files_trash_grant")) { Text(stringResource(R.string.ui_60)) }
    }
}
