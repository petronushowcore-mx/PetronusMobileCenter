package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mcc.app.BuildConfig
import mcc.app.LocalActions
import mcc.app.LocalApp
import mcc.app.audio.OpusRecorder
import mcc.app.vault.AgendaMessageEnrollment
import mcc.app.vault.AgendaMessageScope
import mcc.core.agenda.SignedAgendaMessage
import mcc.core.mcc.MccResult

internal data class AgendaMessagePublicDetails(
    val deviceId: String,
    val key: AgendaMessageEnrollment.PublicDetails,
    val localScope: AgendaMessageScope?,
)

@Composable
internal fun AgendaMessageEnrollmentSection(
    readPublic: () -> AgendaMessagePublicDetails,
    confirm: (String, String) -> AgendaMessageScope,
    onConfirmed: () -> Unit = {},
    signChallenge: ((ByteArray) -> ByteArray)? = null,
) {
    val clipboardContext = LocalContext.current
    val scope = rememberCoroutineScope()
    var publicDetails by remember { mutableStateOf<AgendaMessagePublicDetails?>(null) }
    var localPair by remember { mutableStateOf<AgendaMessageScope?>(null) }
    var audience by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var challenge by remember { mutableStateOf("") }
    var proof by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun perform(failure: String? = null, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (invalid: IllegalArgumentException) {
                error = failure ?: invalid.message ?: "Check UUID and fingerprint"
            } catch (_: Exception) {
                error = failure ?: "Message key operation failed"
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(mcc.app.programs.Language.text("Agenda command signing"), style = MaterialTheme.typography.titleSmall)
        Text(mcc.app.programs.Language.text("The computer confirms permission for commands on each task."), style = MaterialTheme.typography.bodySmall)
        val pair = localPair
        Text(when {
            pair != null -> "Pairing saved on phone"
            publicDetails != null -> "Phone pairing unconfirmed"
            else -> "Phone pairing unchecked"
        }, Modifier.testTag("agenda-message-local-status"), style = MaterialTheme.typography.bodySmall)
        pair?.let {
            SelectionContainer {
                Text(it.audience + "\n" + it.keyId, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }

        OutlinedButton(enabled = !busy, modifier = Modifier.testTag("agenda-message-public"), onClick = {
            perform {
                proof = null
                val details = withContext(Dispatchers.IO) { readPublic() }
                publicDetails = details
                localPair = details.localScope
            }
        }) { Text(mcc.app.programs.Language.text("Create or show public key")) }
        publicDetails?.let { details ->
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(mcc.app.programs.Language.text("MCC installation ID"), style = MaterialTheme.typography.bodySmall)
                    Text(details.deviceId, Modifier.testTag("agenda-message-device"), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                    Text(mcc.app.programs.Language.text("Public key (SEC1)"), style = MaterialTheme.typography.bodySmall)
                    Text(details.key.sec1Hex, Modifier.testTag("agenda-message-sec1"), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                    Text(mcc.app.programs.Language.text("SHA-256 fingerprint"), style = MaterialTheme.typography.bodySmall)
                    Text(details.key.keyId, Modifier.testTag("agenda-message-key-id"), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Text(mcc.app.programs.Language.text("Enter the computer UUID and the key fingerprint you checked there."), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(audience, { audience = it }, Modifier.fillMaxWidth().testTag("agenda-message-audience"),
            enabled = !busy, singleLine = true, label = { Text(mcc.app.programs.Language.text("Computer UUID")) })
        OutlinedTextField(fingerprint, { fingerprint = it }, Modifier.fillMaxWidth().testTag("agenda-message-fingerprint"),
            enabled = !busy, singleLine = true, label = { Text(mcc.app.programs.Language.text("Verified SHA-256 fingerprint")) })
        OutlinedButton(
            enabled = !busy && SignedAgendaMessage.validAudience(audience) && SignedAgendaMessage.validKeyId(fingerprint),
            modifier = Modifier.testTag("agenda-message-confirm"),
            onClick = {
                val enteredAudience = audience
                val enteredFingerprint = fingerprint
                perform {
                    localPair = withContext(Dispatchers.IO) { confirm(enteredAudience, enteredFingerprint) }
                    audience = ""
                    fingerprint = ""
                    challenge = ""
                    proof = null
                    onConfirmed()
                }
            },
        ) { Text(mcc.app.programs.Language.text("Save pairing on phone")) }
        if (signChallenge != null) {
            Text(mcc.app.programs.Language.text("Proof of key ownership"), style = MaterialTheme.typography.titleSmall)
            Text(mcc.app.programs.Language.text("Paste the full challenge from your computer. Sign it using the saved key."),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = challenge,
                onValueChange = {
                    challenge = it
                    proof = null
                },
                modifier = Modifier.fillMaxWidth().testTag("agenda-message-challenge"),
                enabled = !busy,
                minLines = 2,
                maxLines = 5,
                label = { Text(mcc.app.programs.Language.text("Computer challenge")) },
            )
            OutlinedButton(
                enabled = !busy && challenge.isNotBlank(),
                modifier = Modifier.testTag("agenda-message-sign-challenge"),
                onClick = {
                    val entered = challenge
                    proof = null
                    perform("Check the computer challenge and saved pairing") {
                        proof = withContext(Dispatchers.IO) {
                            signChallenge(messageChallengeBytes(entered)).decodeToString(throwOnInvalidSequence = true)
                        }
                    }
                },
            ) { Text(mcc.app.programs.Language.text("Sign challenge")) }
            proof?.let { response ->
                Text(mcc.app.programs.Language.text("Response ready"), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(
                    enabled = !busy,
                    modifier = Modifier.testTag("agenda-message-copy-proof"),
                    onClick = {
                        clipboardContext.getSystemService(android.content.ClipboardManager::class.java)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("Key verification response", response))
                    },
                ) { Text(mcc.app.programs.Language.text("Copy response")) }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun messageChallengeBytes(entered: String): ByteArray {
    require(entered.length <= 4096)
    val wrapped = Json.parseToJsonElement(entered) as? JsonObject
    if (wrapped == null || ("status" !in wrapped && "challenge" !in wrapped)) {
        return entered.encodeToByteArray()
    }
    require(wrapped.keys == setOf("status", "challenge") && wrapped["status"] == JsonPrimitive("challenge"))
    val challenge = wrapped["challenge"] as? JsonPrimitive
    require(challenge != null && challenge.isString)
    return challenge.content.encodeToByteArray()
}

val SETUP_COMMANDS = """
pkg install -y python
termux-setup-storage
mkdir -p ~/.termux
grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties
termux-reload-settings
""".trimIndent()

@Composable
fun SettingsScreen(openConnectors: () -> Unit = {}) {
    val app = LocalApp.current
    val actions = LocalActions.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val doctor by app.repo.doctor.collectAsState()
    val status by app.repo.status.collectAsState()
    val op by app.repo.stackOp.collectAsState()
    val whisperOp by app.repo.whisperOp.collectAsState()
    val recognizer by app.capture.recognizer.collectAsState()
    var speechMode by remember { mutableStateOf(mcc.core.speech.SpeechMode.parse(app.settings.speechMode)) }
    var speechCloud by remember { mutableStateOf(app.settings.speechCloud) }
    var withMcp by remember { mutableStateOf(app.settings.mcpWithStack) }
    var askInstall by remember { mutableStateOf(false) }
    var askTrash by remember { mutableStateOf(false) }
    var recTrashTick by remember { mutableIntStateOf(0) }
    var autostart by remember { mutableStateOf(app.settings.autostartModel) }
    var speak by remember { mutableStateOf(app.settings.speakReadback) }
    var maxSec by remember { mutableIntStateOf(app.settings.maxSeconds) }
    var tick by remember { mutableIntStateOf(0) }   // re-read permissions after returning
    // coming back from the system's permission window re-reads every switch at once
    val life = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(life) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++ }
        life.lifecycle.addObserver(o); onDispose { life.lifecycle.removeObserver(o) }
    }

    val installed = remember(tick) { app.runner.termuxInstalled() }
    val perm = remember(tick) { app.runner.permissionGranted() }
    val mic = remember(tick) { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val notif = remember(tick) { Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mcc.app.programs.Language.text("Settings"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { tick++; app.repo.refreshStatus(); app.repo.refreshStack(); app.capture.refreshRecognizer() }) { Text(stringResource(R.string.ui_6)) }
        }

        mcc.app.programs.Language.Picker()
        AutomateAllCard()   // Keep the explanation immediately visible at the top of General.
        // Appearance and the Agenda threshold.
        LookCard()
        AgendaFreshCard()

        // the app checks Termux itself (echo probe on every return); instructions only on failure
        val termux by app.repo.termux.collectAsState()
        val bridgeOp by app.repo.bridgeOp.collectAsState()
        TermuxSetupCard(termux,
            onGrant = { actions.requestRunCommandPermission(); tick++ },
            onOpenSettings = {
                ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            onCheck = {
                tick++
                when {
                    !installed -> app.repo.termux.value = mcc.core.termux.TermuxSetup.status(mcc.core.termux.TermuxSetup.State.NOT_INSTALLED)
                    !perm -> app.repo.termux.value = mcc.core.termux.TermuxSetup.status(mcc.core.termux.TermuxSetup.State.NO_PERMISSION)
                    else -> app.repo.probeTermux(withDoctor = true)
                }
            },
            onCopy = { line ->
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Termux", line))
                app.capture.messages.tryEmit("Line copied. Paste it in Termux and press Enter.")
            })
        if (!termux.ok && termux.showLine) SectionCard() {
            HelpTitle("New to Termux?", "settings.termux_new")
            Text(mcc.app.programs.Language.text("Install Python and allow storage access once before running the line above."), style = MaterialTheme.typography.bodySmall)
            SelectionContainer { Text(SETUP_COMMANDS, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(onClick = {
                ctx.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Termux", SETUP_COMMANDS))
                app.capture.messages.tryEmit("Commands copied")
            }) { Text(stringResource(R.string.ui_71)) }
        }

        val d = doctor.value
        BridgeCard(d?.bridgeVersion ?: app.settings.bridgeVersion, d != null || app.settings.bridgeVersion != null, bridgeOp,
            onInstall = { askInstall = true },
            onDoctor = { app.repo.refreshDoctor(); app.capture.messages.tryEmit("Diagnostic request sent to Termux") })
        if (doctor.loading) Text(mcc.app.programs.Language.text("Running diagnostics…"), style = MaterialTheme.typography.bodySmall)
        doctor.error?.let { ErrorText(it) }
        SectionCard() {
            HelpTitle("Phone check", "settings.phone_check")
            if (d != null) {
                StatusDot(d.captureSh, "MCC: ${d.mccRelease ?: "version unknown"} (${d.mccHome ?: "?"})")
                if (d.releaseOk != true) ErrorText("Task revisions and Coura receipts require MCC ${d.minRelease ?: mcc.core.mcc.MccMin.BRIDGE_BASELINE} or later")
                if ((d.bridgeProtocol ?: 1) < 2) ErrorText("Bridge outdated. Tap Install bridge.")
                d.coura?.let { k ->
                    StatusDot(k.modulePresent && k.enabled, "Coura (inbox on phone) · " + when {
                        !k.enabled -> "off (MCC_COURA=0)"
                        !k.modulePresent -> "module missing"
                        !k.configPresent -> "MCC will create the inbox with your first task"
                        else -> "available, stays on phone"
                    })
                    k.keyFormat?.let { Text("Key · $it · role · ${k.payloadRole ?: "?"}", style = MaterialTheme.typography.bodySmall) }
                }
                StatusDot(d.queueDir, "Recording queue")
                StatusDot(d.whisper?.let { it.bin && it.model }, "whisper.cpp" + (d.whisper?.missing?.takeIf { it.isNotEmpty() }?.let { "· missing " + it.joinToString(", ") } ?: ""))
                StatusDot(d.audioDirReadable, "Termux sees ${d.audioDir ?: "Download/MCC"}" + if (!d.audioDirReadable) " · run termux-setup-storage" else "")
                SvcRow(d.stack?.llm ?: status.llm, mcc.core.mcc.StackWords.LLM_TITLE + ": " + mcc.core.mcc.StackWords.llm(d.stack?.llm ?: status.llm))
                Text("MCC flags · " + d.flags.sorted().joinToString(" "), style = MaterialTheme.typography.bodySmall)
            } else Text(mcc.app.programs.Language.text("Run diagnostics for MCC details."), style = MaterialTheme.typography.bodySmall)
            StatusDot(mic, "Microphone")
            StatusDot(notif, "Notifications")
            if (!notif) TextButton(onClick = { actions.requestNotifications(); tick++ }) { Text(stringResource(R.string.ui_72)) }
        }

        SpeechSettingsCard(speechMode, {
                speechMode = it; app.settings.speechMode = it.code
                app.capture.refreshRecognizer()
                app.capture.messages.tryEmit("Speech recognition · ${it.ru}")
            }, speechCloud,
            { speechCloud = it; app.settings.speechCloud = it }, recognizer,
            onDownload = { app.capture.downloadEnglish() }, onRecheck = { app.capture.recheckRecognizerByUser() },
            whisperOp = whisperOp, onInstallWhisper = { app.repo.installWhisper() })

        val stackOk = "stack-up" in app.settings.bridgeCmds
        McpServiceCard(status, op, true,
            onStart = { app.repo.stack(mcc.core.mcc.MccCommand.McpStart, "Starting server on 8765") },
            onStop = { app.repo.stack(mcc.core.mcc.MccCommand.McpStop, "Stopping 8765") })
        StackUpCard(status, op, withMcp, { withMcp = it; app.settings.mcpWithStack = it }, enabled = stackOk,
            onUp = { app.repo.raiseAll(withMcp, langs = { app.exec.raiseLangs() }) { app.bridgeScript() } },   // the same button as on “Create”
            onStopModel = { app.repo.stack(mcc.core.mcc.MccCommand.ModelStop, "Stopping model") },
            onStopMcp = { app.repo.stack(mcc.core.mcc.MccCommand.McpStop, "Stopping 8765") },
            showMcpRow = false)

        SectionCard {
            AgendaVerdictEnrollmentSection(app.agendaVerdictEnrollment) { app.board.refresh() }
        }
        SectionCard {
            AgendaMessageEnrollmentSection(
                readPublic = {
                    val enrollment = app.agendaMessageEnrollment
                    val key = enrollment.publicDetails()
                    AgendaMessagePublicDetails(app.board.operatorMessageDeviceId(), key, enrollment.confirmed())
                },
                confirm = { audience, fingerprint -> app.agendaMessageEnrollment.confirm(audience, fingerprint) },
                onConfirmed = { app.board.refresh() },
                signChallenge = { app.agendaMessageEnrollment.answerKeyChallenge(it) },
            )
        }
        SectionCard {
            AgendaCloseEnrollmentSection(app.agendaCloseEnrollment) { app.board.refresh() }
        }
        TimeSettingsSection()
        SectionCard() {
            HelpTitle("Recording", "settings.recording")
            LabeledSwitch("Start model when recording", autostart,
                sub = "MCC starts llama-server if it is offline. Off by default.") { autostart = it; app.settings.autostartModel = it }
            LabeledSwitch("Read replies aloud (en-US)", speak) { speak = it; app.settings.speakReadback = it }
            var haptics by remember { mutableStateOf(app.settings.haptics) }
            LabeledSwitch("Vibrate when recording starts and stops", haptics) { haptics = it; app.settings.haptics = it }
            // recording is manual (only the stop tap ends it); auto-stop is an explicit opt-in
            Text(stringResource(R.string.ui_73))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                mcc.app.data.Settings.AUTO_STOP_CHOICES.forEach { sec ->
                    val label = if (sec == 0) "Off" else "${sec / 60} min"
                    ToneFilterChip(maxSec == sec, {
                        maxSec = sec; app.settings.maxSeconds = sec
                        app.capture.messages.tryEmit(if (sec == 0) "Auto-stop off. Recording continues until you tap Stop" else "Auto-stop · $label")
                    }, label)
                }
            }
            Text(if (maxSec == 0) "Recording continues through pauses until you tap Stop. Safety limit of 60 minutes."
                else "Recording stops automatically after ${maxSec / 60} min.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { askTrash = true }) { Text(stringResource(R.string.ui_74)) }
            RecordingTrashCard(recTrashTick)
            // Read recording format and bitrate from paths.json. Protect ideas in the encrypted app vault.
            Text("Recording format · " + runCatching { mcc.core.audio.RecordingFormat.label() }.getOrElse { "Could not read paths.json" },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(mcc.app.programs.Language.text("Idea recordings and raw transcripts stay in the encrypted app vault. Other recordings go to Download/MCC."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        CloseModesSection()
        SuggestSection()
        AgentsSection()

        // Show only external services in Connectors. Internal components are built in.
        SectionCard(modifier = Modifier.testTag("settings_connections")) {
            HelpTitle("Connections", "settings.connections")
            Text("Connect external services under Connectors. Built-in MCC components (Coura, Meta-Coura, Ledger) " +
                "are part of the app and do not appear in Connections.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = openConnectors, modifier = Modifier.testTag("settings_open_connectors")) { Text(mcc.app.programs.Language.text("Open Connectors")) }
        }
        Text("${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME} · status · ${if (status.at > 0) "updated" else "?"}", style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(24.dp))
    }

    if (askInstall) ConfirmDialog("Install bridge?",
        "Writes ~/mcc/app-bridge/mcc_app_bridge.py from the app. Moves any different previous version to ~/mcc/trash/app-bridge/. MCC code stays unchanged.",
        "Install", onConfirm = {
            app.repo.installBridge(app.bridgeScript())
        }, onDismiss = { askInstall = false }, help = "settings.bridge")
    if (askTrash) ConfirmDialog("Move recordings to trash?",
        mcc.app.audio.RecordingTrashAndroid.dialogText(), "Move to trash",
        onConfirm = {
            scope.launch {
                val n = withContext(Dispatchers.IO) { runCatching { mcc.app.audio.RecordingTrashAndroid.moveOld(ctx, 24L * 3600 * 1000) }.getOrElse { -2 } }
                app.capture.messages.tryEmit(when { n >= 0 -> "Recordings in trash · $n"; n == -1 -> "Requires Android 10 or later"; else -> "Something went wrong" })
                recTrashTick++
            }
        }, onDismiss = { askTrash = false }, help = "settings.recording")
}

/** the whole row toggles (bigger target, and the switch is announced with its label).
 *  [enabled] false - the switch has nothing to act on now (its line says why) and does not toggle */
@Composable
fun LabeledSwitch(title: String, checked: Boolean, sub: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange)
        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}


/** List local recording trash, usage, restore and permanent deletion. System trash is read-only. */
@Composable
fun RecordingTrashCard(tick: Int) {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val appName = stringResource(R.string.app_name)
    val scope = rememberCoroutineScope()
    var ver by remember { mutableIntStateOf(0) }
    val t = remember { mcc.app.audio.RecordingTrashAndroid.trash(ctx) }
    val items = remember(tick, ver) { t.list() }
    val used = remember(tick, ver) { t.usedBytes() }
    var askDelete by remember { mutableStateOf<String?>(null) }
    var sys by remember { mutableStateOf<String?>(null) }
    Text("Recordings in trash · ${items.size}, using ${"%.1f".format(used / 1_000_000.0)} MB (visible only in $appName, hidden in Files)",
        style = MaterialTheme.typography.bodySmall)
    items.forEach { e ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.name + " · until " + java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.US).format(java.util.Date(e.untilMs)),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { mcc.app.audio.RecordingTrashAndroid.restore(ctx, e.name) }.getOrNull() }
                app.capture.messages.tryEmit(if (r != null) "Restored to Download/MCC · $r" else "Restore failed. Recording still in trash"); ver++ } }) { Text(mcc.app.programs.Language.text("Restore")) }
            TextButton(onClick = { askDelete = e.name }) { Text(mcc.app.programs.Language.text("Delete permanently")) }
        }
    }
    TextButton(onClick = { scope.launch {
        val l = withContext(Dispatchers.IO) { runCatching { mcc.app.audio.RecordingTrashAndroid.listSystemTrashed(ctx) }.getOrElse { emptyList() } }
        sys = if (l.isEmpty()) "No $appName recordings in Android system trash" else l.joinToString("\n") { "${it.name} · ${it.size} bytes, until ${java.util.Date(it.expiresSec * 1000)}" } } }) {
        Text(mcc.app.programs.Language.text("Show Android system trash (read-only)")) }
    sys?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    askDelete?.let { n -> ConfirmDialog("Delete permanently?", "$n will be permanently deleted.", "Delete permanently",
        onConfirm = { t.deleteForever(n); askDelete = null; ver++ }, onDismiss = { askDelete = null }, help = "settings.recording") }
}
