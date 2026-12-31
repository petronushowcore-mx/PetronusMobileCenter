package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import kotlinx.coroutines.delay
import mcc.app.LocalActions
import mcc.app.LocalApp
import mcc.app.capture.CaptureState
import mcc.core.mcc.Lists
import mcc.core.mcc.RuText
import java.time.ZoneId
import java.time.ZonedDateTime

@Composable
fun HomeScreen(nav: NavHostController) {
    val app = LocalApp.current
    val actions = LocalActions.current
    val st by app.capture.state.collectAsState()
    val level by app.capture.level.collectAsState()
    val status by app.repo.status.collectAsState()
    val items by app.repo.items.collectAsState()
    val recognizer by app.capture.recognizer.collectAsState()
    val op by app.repo.stackOp.collectAsState()
    var withMcp by remember { mutableStateOf(app.settings.mcpWithStack) }
    val last by app.capture.last.collectAsState()
    var askText by remember { mutableStateOf(false) }
    // the “New task” window, closed when the screen opens
    var newTask by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // Capture the displayed mode when the dialog opens. RecordRouter.text compares it with the current setting at submission.
    var textMode by remember { mutableStateOf<mcc.core.mcc.RecordMode?>(null) }
    var thoughtOpenedAt by remember { mutableStateOf<ZonedDateTime?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val thoughtMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) app.capture.startIdeaRecording()
        else app.capture.messages.tryEmit("You can type your thought without microphone access")
    }
    LaunchedEffect(st) { while (st is CaptureState.Recording || st is CaptureState.Listening || st is CaptureState.Processing) { now = System.currentTimeMillis(); delay(500) } }
    LaunchedEffect(Unit) { if (items.value == null && !items.loading) app.repo.refreshItems() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // “Vault” and “DoT” moved to the menu under the divider (ModuleRegistry.PRODUCTS);
            // the vault still asks its password in VaultGateScreen
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { app.repo.refreshStatus(); app.repo.refreshItemsByUser() }) { Icon(Icons.Filled.Refresh, "Refresh") }
        }
        val termux by app.repo.termux.collectAsState()
        val rev by app.settings.rev.collectAsState()

        val recording = st is CaptureState.Recording || st is CaptureState.Listening
        val processing = st is CaptureState.Processing || st == CaptureState.Saving
        // Capture mode is fixed throughout a recording.
        val mode = remember(rev) { app.settings.recordMode }
        if (ideaTextOnScreen(mode, st, askText, textMode)) mcc.app.ui.SecureScreen()
        // on top one button “New task”; it opens the window with the modes, the rings
        // (“Tap and speak”, the voice) and “Enter text” (the keyboard). While a record runs or is handled the
        // window stays open: its stop and its progress are there.
        val busy = recording || processing
        SectionCard(modifier = Modifier.testTag("thought_capture")) {
            Text(mcc.app.programs.Language.text("Thought"), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        app.capture.startIdeaRecording()
                    } else {
                        thoughtMic.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }, modifier = Modifier.weight(1f).testTag("thought_voice"), enabled = !busy) {
                    Icon(Icons.Filled.Mic, null)
                    Spacer(Modifier.size(6.dp))
                    Text(mcc.app.programs.Language.text("Voice"))
                }
                OutlinedButton(onClick = {
                    textMode = mcc.core.mcc.RecordMode.IDEA
                    thoughtOpenedAt = UiClock.now().atZone(ZoneId.systemDefault())
                    askText = true
                }, modifier = Modifier.weight(1f).testTag("thought_text"), enabled = !busy) {
                    Icon(Icons.Filled.Keyboard, null)
                    Spacer(Modifier.size(6.dp))
                    Text(mcc.app.programs.Language.text("Text"))
                }
            }
        }
        val displayMode = (st as? CaptureState.Recording)?.mode ?: mode
        val windowOpen = newTaskWindowOpen(newTask, st)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { newTask = !newTask }, enabled = !busy, modifier = Modifier.weight(1f).testTag("new_task")) {
                Icon(Icons.Filled.Add, null); Spacer(Modifier.size(8.dp))
                Text(mcc.app.programs.Language.text("New task"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Icon(if (windowOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (windowOpen) "Collapse new task dialog" else "Open new task dialog")
            }
            HelpDot("voice.new_task")
        }
        val reduce = mcc.app.ui.theme.Tokens.LocalReduceMotion.current
        androidx.compose.animation.AnimatedVisibility(windowOpen,
            enter = if (reduce) androidx.compose.animation.fadeIn(androidx.compose.animation.core.snap())
                else androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(260), expandFrom = Alignment.Top) +
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)),
            exit = if (reduce) androidx.compose.animation.fadeOut(androidx.compose.animation.core.snap())
                else androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(200), shrinkTowards = Alignment.Top) +
                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))) {
        SectionCard(modifier = Modifier.testTag("new_task_window")) {
        // Keep both modes bright. Fill the selected mode and expose the selection through the icon and stateDescription.
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            for (b in mcc.core.mcc.ModeChoice.states(displayMode, busy = recording || processing)) {
                val sem = Modifier.testTag("mode_" + b.mode.raw).semantics { selected = b.selected; role = Role.RadioButton; stateDescription = b.stateDescription }
                val click = { if (b.clickable) { app.settings.recordMode = b.mode } }
                // the chosen mode is green with a check, the other stays neutral; the chosen one
                // has nothing to press (it is already chosen)
                if (b.selected) androidx.compose.material3.Surface(shape = androidx.compose.material3.ButtonDefaults.shape,
                        color = mcc.app.ui.theme.Tokens.Sage, contentColor = mcc.app.ui.theme.Tokens.Graphite, modifier = sem) {
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Check, contentDescription = null); Spacer(Modifier.size(6.dp)); Text(b.label, style = MaterialTheme.typography.titleMedium)
                    }
                } else OutlinedButton(onClick = click, enabled = b.clickable, modifier = sem,
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
                    Text(b.label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            // Explain where Vault and Execution store each recording.
            HelpDot("voice.mode")
        }
        Text(if (displayMode == mcc.core.mcc.RecordMode.IDEA) "Vault mode saves recordings to Ideas in the vault, without sending to MCC"
             else "Execution mode sends recordings to MCC", Modifier.fillMaxWidth(),
             style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            RingsButton(recording, processing, level, haptics = app.settings.haptics, onTap = { actions.record() })
        }
        val line = when (val s = st) {
            is CaptureState.Recording -> "Recording ${mmss(now - s.startedAt)}" + (if (s.autoStop) " of ${mmss(s.limitMs)}" else "") + ". Tap to finish"
            is CaptureState.Listening -> "Listening ${mmss(now - s.startedAt)}" + (if (s.autoStop) " of ${mmss(s.limitMs)}" else "") + ". Recording continues during pauses. Tap to finish"
            CaptureState.Saving -> "Saving recording…"
            is CaptureState.Processing -> "${s.stage ?: s.what} · ${(now - s.startedAt) / 1000} s"
            else -> "Tap and speak"
        }
        Text(line, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        (st as? CaptureState.Listening)?.partial?.takeIf { it.isNotBlank() }?.let {
            Text(it, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            if (recording) TextButton(onClick = { app.capture.cancelRecording() }) { Text(stringResource(R.string.ui_137)) }
            else TextButton(enabled = st !is CaptureState.Processing, onClick = {
                textMode = mode
                thoughtOpenedAt = null
                askText = true
            }) {
                Icon(Icons.Filled.Keyboard, null); Spacer(Modifier.size(6.dp)); Text(stringResource(R.string.ui_138))
            }
        }
        }   // the window
        }   // its opening
        HomeStatusCard(status, if (termux.state == mcc.core.termux.TermuxSetup.State.UNKNOWN || termux.state == mcc.core.termux.TermuxSetup.State.CHECKING) null else termux.ok,
            if (termux.ok) "connected" else termux.title.replaceFirstChar { it.lowercase() },
            mcc.core.speech.SpeechMode.parse(app.settings.speechMode), recognizer, app.settings.speechCloud,
            modelHint = if (status.llm == mcc.core.mcc.SvcState.DOWN && !app.settings.autostartModel)
                "Model offline. The recording will be saved without analysis. Tap Start all below or enable auto-start in settings." else null)

        when (val s = st) {
            is CaptureState.Failed -> SectionCard() {
                HelpTitle("Something went wrong", "voice.failed")
                ErrorText(s.message)
                s.detail?.let { Text(RuText.clean(it), style = MaterialTheme.typography.bodySmall) }
                s.retainedText?.let { original ->
                    mcc.app.ui.SensitiveSelection { Text(original) }   // the copy is marked sensitive
                    Text(mcc.app.programs.Language.text("Text not saved. Copy it before leaving this screen."))
                }
                TextButton(onClick = { app.capture.dismissResult() }) { Text(stringResource(R.string.ui_5)) }
            }
            is CaptureState.Done -> CaptureResultContent(s.outcome, onClose = { app.capture.dismissResult() },
                onOpenVault = { mcc.app.ui.screens.push(nav, vaultRouteFor(s.outcome)) })
            else -> last?.let { o ->
                // Display only the vault marker for the last idea on Home.
                if (mcc.core.mcc.CaptureGate.locked(o)) SectionCard() {
                    HelpTitle("Last recording", "result")
                    Text(mcc.core.mcc.CaptureGate.LOCKED_TEXT, Modifier.testTag("home_last_locked"))
                    TextButton(onClick = { mcc.app.ui.screens.push(nav, vaultRouteFor(o)) }) { Text(mcc.app.programs.Language.text("Open in vault")) }
                } else o.item?.let { item ->
                    SectionCard() {
                        HelpTitle("Last recording", "result")
                        ItemHeader(item)
                        TextButton(onClick = { mcc.app.ui.screens.push(nav, mcc.app.ui.features.Screens.RESULT_ROUTE) }) { Text(stringResource(R.string.ui_139)) }
                    }
                }
            }
        }

        val waiting = items.value?.items?.let { Lists.needsAnswer(it) }.orEmpty()
        if (waiting.isNotEmpty()) SectionCard {
            Text("Awaiting your reply · ${waiting.size}", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { openRoute(nav, "agenda#tasks") }) { Text(stringResource(R.string.ui_140)) }
        }
        RaiseAllHelpRow()
        StackUpCard(status, op, withMcp, { withMcp = it; app.settings.mcpWithStack = it }, enabled = rev >= 0 && "stack-up" in app.settings.bridgeCmds,
            onUp = { app.repo.raiseAll(withMcp, langs = { app.exec.raiseLangs() }) { app.bridgeScript() } },   // everything at once, with a summary
            onStopModel = { app.repo.stack(mcc.core.mcc.MccCommand.ModelStop, "Stopping model") },
            onStopMcp = { app.repo.stack(mcc.core.mcc.MccCommand.McpStop, "Stopping 8765") },
            showMcpRow = false)
        RememberAutostartRow()
        CardQueuePanel(nav)
        Spacer(Modifier.height(24.dp))
    }

    if (askText) {
        var saveError by remember { mutableStateOf<String?>(null) }
        val mode = textMode   // null (never opened via the button) -> idea, fail-closed
        TextInputDialog("Enter text", "What to record", confirm = "Record",
            hint = mcc.core.mcc.RecordRouter.textHint(mode), onConfirm = {
                if (app.capture.submitText(it, mode, thoughtOpenedAt)) {
                    thoughtOpenedAt = null
                    askText = false
                } else saveError = app.capture.ideaSaveError
            }, onDismiss = {
                thoughtOpenedAt = null
                askText = false
            }, help = "voice.text", dismissOnConfirm = false, feedback = saveError,
            secure = mode != mcc.core.mcc.RecordMode.EXEC)
    }
}

/** the “New task” window is open when the user opened it, and always while a record runs or is
 *  handled (its stop, its words and its progress are in the window) */
internal fun newTaskWindowOpen(opened: Boolean, st: CaptureState): Boolean =
    opened || st is CaptureState.Recording || st is CaptureState.Listening || st is CaptureState.Processing || st == CaptureState.Saving

/** Show live idea text only during dictation. Keep saved idea text within the protected screen. */
internal fun ideaTextOnScreen(mode: mcc.core.mcc.RecordMode, st: CaptureState, askText: Boolean, textMode: mcc.core.mcc.RecordMode?): Boolean =
    // a dictation started in the vault stays a vault idea on this screen too, whatever the mode
    (st is CaptureState.Listening && (mode == mcc.core.mcc.RecordMode.IDEA || st.vault)) ||
        (st as? CaptureState.Failed)?.retainedText != null ||
        (askText && textMode != mcc.core.mcc.RecordMode.EXEC)

/** The idle record button is static. Rings react to recording activity and vibration follows settings. */
@Composable
fun RingsButton(recording: Boolean, processing: Boolean, level: Float, haptics: Boolean, onTap: () -> Unit,
                modifier: Modifier = Modifier) {
    val view = androidx.compose.ui.platform.LocalView.current
    val smoother = remember { mcc.core.ui.LevelSmoother() }
    val history = remember { mcc.core.ui.LevelHistory() }
    var frames by remember { mutableStateOf(mcc.core.ui.RingsMotion.IDLE) }
    var wasRecording by remember { mutableStateOf(recording) }
    val latest by androidx.compose.runtime.rememberUpdatedState(level)
    val reduce = mcc.app.ui.theme.Tokens.LocalReduceMotion.current
    LaunchedEffect(recording, reduce) {
        if (recording != wasRecording && haptics) {
            view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30)
                (if (recording) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
            else HapticFeedbackConstants.VIRTUAL_KEY)
        }
        wasRecording = recording
        if (!recording || reduce) { smoother.reset(); history.clear(); frames = mcc.core.ui.RingsMotion.IDLE; return@LaunchedEffect }
        while (true) {
            androidx.compose.runtime.withFrameMillis { t ->
                // a breathing floor so the logo keeps pulsing through pauses in manual recording
                val floor = 0.12f + 0.08f * kotlin.math.sin(t / 600.0).toFloat()
                history.add(t, smoother.push(maxOf(latest, floor)))
                frames = mcc.core.ui.RingsMotion.frames(true, history, t)
            }
        }
    }
    Box(modifier.size(240.dp)
        .clickable(enabled = !processing, onClickLabel = if (recording) "Stop recording" else "Start recording") { onTap() }
        .semantics { contentDescription = if (recording) "Stop recording" else "Start recording" },
        contentAlignment = Alignment.Center) {
        mcc.app.ui.components.RingsLogo(Modifier.fillMaxSize(), frames)
        // "remove animations": the rings stay still; recording is shown by a steady steel ring instead
        if (recording && reduce) Box(Modifier.size(228.dp).border(3.dp, mcc.app.ui.theme.Tokens.Steel, CircleShape))
        if (processing) CircularProgressIndicator(Modifier.size(56.dp), color = MaterialTheme.colorScheme.primary)
    }
}


/** 75 s -> "1:15" */
internal fun mmss(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }
