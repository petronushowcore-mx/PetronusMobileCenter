@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import mcc.core.termux.TermuxSetup.State as S

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import mcc.app.data.StackOp
import mcc.app.data.Status
import mcc.app.ui.theme.Tokens
import mcc.core.mcc.StackWords
import mcc.core.mcc.SvcState
import mcc.core.speech.Engine
import mcc.core.speech.RecognizerInfo
import mcc.core.speech.RuPack
import mcc.core.speech.SpeechMode
import mcc.core.speech.SpeechPlan

/** pure UI blocks shared by Home, Settings and the previews (no LocalApp inside). */
object Speak {
    fun engineRu(e: Engine): String = when (e) {
        Engine.ANDROID_ON_DEVICE -> "Android on device"
        Engine.ANDROID_CLOUD -> "Android cloud (enabled in settings)"
        Engine.WHISPER_AUDIO -> "Whisper (Opus recording)"
        Engine.NONE -> "unavailable"
    }

    fun title(mode: SpeechMode, info: RecognizerInfo?, cloud: Boolean): String =
        "Speech recognition · " + if (info == null && mode != SpeechMode.WHISPER) "checking…" else engineRu(SpeechPlan.choose(mode, info, cloud))

    fun detail(info: RecognizerInfo?): String = when {
        info == null -> "Android recognizer not checked yet"
        !info.available -> "No Android recognizer on this phone"
        info.onDevice -> "On-device Android recognizer available. English pack · ${info.ruPack.ru}"
        else -> "Android cloud only (internet required)"
    }

    fun state(mode: SpeechMode, info: RecognizerInfo?, cloud: Boolean): SvcState? = when (SpeechPlan.choose(mode, info, cloud)) {
        Engine.ANDROID_ON_DEVICE -> if (info?.ruPack == RuPack.DOWNLOADING) SvcState.BUSY else SvcState.UP
        Engine.ANDROID_CLOUD, Engine.WHISPER_AUDIO -> if (info == null && mode != SpeechMode.WHISPER) null else SvcState.OTHER
        Engine.NONE -> SvcState.DOWN
    }
}

/** Home status: model 8080, Termux and the recognizer (8765 is only in Settings). */
@Composable
fun HomeStatusCard(status: Status, termuxOk: Boolean?, termuxText: String, mode: SpeechMode, info: RecognizerInfo?, cloud: Boolean,
                   modelHint: String? = null) {
    SectionCard {
        HelpTitle("Phone status", "voice.status")
        SvcRow(status.llm, StackWords.LLM_TITLE + ": " + StackWords.llm(status.llm))
        StatusDot(termuxOk, "Termux: $termuxText")
        SvcRow(Speak.state(mode, info, cloud), Speak.title(mode, info, cloud), sub = Speak.detail(info))
        modelHint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
/** "Start all": user tap only; model via mcc-model.sh start if 8080 is down, 8765 only when ticked. */
@Composable
fun StackUpCard(status: Status, op: StackOp, withMcp: Boolean, onWithMcp: (Boolean) -> Unit, enabled: Boolean,
                onUp: () -> Unit, onStopModel: () -> Unit, onStopMcp: () -> Unit, showMcpRow: Boolean) {
    SectionCard(StackWords.UP_ALL, tone = Tokens.StackUp) {
        Text(StackWords.UP_ALL_HINT, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (showMcpRow) SvcRow(status.mcp, StackWords.MCP_TITLE + ": " + StackWords.mcp(status.mcp, op.mcpByApp), optional = true)
        Row(Modifier.toggleable(withMcp, enabled = op.running == null, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = onWithMcp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(withMcp, onCheckedChange = null, enabled = op.running == null)
            Text(StackWords.WITH_MCP, style = MaterialTheme.typography.bodyMedium)
        }
        op.running?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
        op.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = if (op.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // never silently disabled; a missing bridge or Termux setup is explained after the tap
            Button(onClick = onUp, enabled = op.running == null) { Text(StackWords.UP_ALL) }
            if (status.llm?.running == true) OutlinedButton(onClick = onStopModel, enabled = op.running == null) { Text(stringResource(R.string.ui_113)) }
            if (status.mcp?.running == true) OutlinedButton(onClick = onStopMcp, enabled = op.running == null) { Text(stringResource(R.string.ui_114)) }
        }
        if (!enabled) Text(mcc.app.programs.Language.text("Bridge missing or outdated. The app will run mcc-model.sh and mcc_mcp.py directly from ~/mcc and check ports."), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Settings/Diagnostics: the neutral optional 8765 service with its own start/stop and the explanation. */
@Composable
fun McpServiceCard(status: Status, op: StackOp, enabled: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    SectionCard {
        HelpTitle("MCC server on 8765", "settings.mcp")
        SvcRow(status.mcp, StackWords.MCP_TITLE + ": " + StackWords.mcp(status.mcp, op.mcpByApp), optional = true,
            sub = StackWords.MCP_EXPLAIN)
        // Start/Stop always react; progress and the real reason (bridge error, log line, Termux fix) show here
        op.running?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
        op.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = if (op.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (status.mcp?.running == true) OutlinedButton(onClick = onStop, enabled = op.running == null) { Text(stringResource(R.string.ui_115)) }
            else OutlinedButton(onClick = onStart, enabled = op.running == null) { Text(stringResource(R.string.ui_116)) }
        }
    }
}

/** Offer Auto, Android and Whisper, opt-in cloud recognition and English pack status. */
@Composable
fun SpeechSettingsCard(mode: SpeechMode, onMode: (SpeechMode) -> Unit, cloud: Boolean, onCloud: (Boolean) -> Unit,
                       info: RecognizerInfo?, onDownload: () -> Unit, onRecheck: () -> Unit,
                       whisperOp: mcc.app.data.StackOp = mcc.app.data.StackOp(), onInstallWhisper: () -> Unit = {}) {
    SectionCard(tone = Tokens.Speech) {
        HelpTitle("Speech recognition", "settings.speech")
        // a segmented selector with a clear check mark
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SpeechMode.entries.forEachIndexed { i, m ->
                SegmentedButton(selected = mode == m, onClick = { onMode(m) },
                    shape = SegmentedButtonDefaults.itemShape(i, SpeechMode.entries.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = Tokens.Steel, activeContentColor = Tokens.Graphite,
                        inactiveContainerColor = Tokens.GraphiteHigh, inactiveContentColor = Tokens.TextMain)) { Text(m.ru) }
            }
        }
        Text("Selected · ${mode.ru}", style = MaterialTheme.typography.labelLarge)
        Text(when (mode) {
            SpeechMode.AUTO -> "Auto uses on-device Android recognition if English is available. Otherwise it uses Whisper in Termux. " +
                "If Android fails before speech starts, recording switches to Whisper immediately."
            SpeechMode.ANDROID -> "Android only. Recording requires Android recognition."
            SpeechMode.WHISPER -> "Whisper only. Records Opus and transcribes in Termux."
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SvcRow(Speak.state(mode, info, cloud), Speak.title(mode, info, cloud), sub = Speak.detail(info))
        LabeledSwitch("Allow cloud recognition", cloud,
            sub = "Off by default. When enabled, the recognizer may send your voice to its servers (Google).", onChange = onCloud)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (info?.onDevice == true && info.ruPack == RuPack.AVAILABLE) Button(onClick = onDownload) { Text(stringResource(R.string.ui_117)) }
            OutlinedButton(onClick = onRecheck) { Text(stringResource(R.string.ui_118)) }
        }
        // Use mcc-whisper-setup.sh in Termux for Whisper and Auto fallback.
        Text("Whisper (whisper.cpp in Termux) installs packages, builds whisper-cli and downloads the small model. " +
            "Keep Termux running for up to 30 minutes.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        whisperOp.running?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
        whisperOp.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = if (whisperOp.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Button(onClick = onInstallWhisper, enabled = whisperOp.running == null) { Text(stringResource(R.string.ui_119)) }
    }
}


/**
 * the Termux self-check. Green "Termux connected" when the echo probe came back; otherwise the exact
 * reason, the fix in English and (only where it helps) the one-time Termux line with a copy button.
 */
@Composable
fun TermuxSetupCard(st: mcc.core.termux.TermuxSetup.Status, onGrant: () -> Unit, onOpenSettings: () -> Unit,
                    onCheck: () -> Unit, onCopy: (String) -> Unit) {
    SectionCard() {
        HelpTitle("Termux", "settings.termux")
        when {
            st.ok -> StatusDot(true, st.title)
            st.state == S.CHECKING -> Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp)); Text(st.title)
            }
            else -> {
                StatusDot(if (st.state == S.UNKNOWN) null else false, st.title)
                st.fix?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                st.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (st.showLine) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(mcc.core.termux.TermuxSetup.ONE_TIME_LINE, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = { onCopy(mcc.core.termux.TermuxSetup.ONE_TIME_LINE) }) { Text(stringResource(R.string.ui_120)) }
                    Text(mcc.app.programs.Language.text("One-time setup. App updates keep it."), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(mcc.core.termux.TermuxSetup.REINSTALL_NOTE, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (st.state == S.NO_PERMISSION) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onGrant) { Text(stringResource(R.string.ui_121)) }
                    OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.ui_122)) }
                }
            }
        }
        if (st.state != S.CHECKING) OutlinedButton(onClick = onCheck) { Text(stringResource(R.string.ui_123)) }
    }
}

/** bridge status + "Install bridge" with progress/result; shows "Update bridge" when older than the APK's */
@Composable
fun BridgeCard(installed: String?, known: Boolean, op: StackOp, onInstall: () -> Unit, onDoctor: () -> Unit) {
    val outdated = known && mcc.core.mcc.MccClient.bridgeOutdated(installed)
    SectionCard() {
        HelpTitle("App bridge", "settings.bridge")
        StatusDot(if (!known) null else !outdated, when {
            !known -> "Bridge unchecked"
            installed == null -> "Bridge not installed"
            outdated -> "Bridge $installed outdated (app bundles ${mcc.core.mcc.MccClient.BUNDLED_BRIDGE})"
            else -> "Bridge $installed"
        })
        op.running?.let { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(it, style = MaterialTheme.typography.bodyMedium) }
        op.message?.let { Text(it, style = MaterialTheme.typography.bodySmall,
            color = if (op.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onInstall, enabled = op.running == null) { Text(if (outdated && installed != null) "Update bridge" else "Install bridge") }
            OutlinedButton(onClick = onDoctor) { Text(stringResource(R.string.ui_124)) }
        }
    }
}
