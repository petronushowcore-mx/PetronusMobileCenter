package mcc.app.ui.screens

import androidx.compose.runtime.saveable.rememberSaveable
import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import mcc.app.LocalApp
import mcc.app.data.Settings
import mcc.core.time.MccTime

// Display all times in the selected IANA zone. Default to Europe/Warsaw.

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TimeSettingsSection() {
    val app = LocalApp.current
    val rev by app.settings.rev.collectAsState()
    val zoneId = remember(rev) { app.settings.timezone }
    val stuck = remember(rev) { app.settings.stuckMinutes }
    var ownStuck by remember { mutableStateOf(false) }
    val boardCheck = remember(rev) { app.settings.boardCheckSeconds }
    val mccTz by app.exec.tz.collectAsState()
    var pick by remember { mutableStateOf(false) }
    val zone = MccTime.zone(zoneId)
    val now = rememberNow()
    SectionCard("Time and time zone") {
        HelpTitle("Time zone", "settings.timezone")
        Text("Time zone · $zoneId (${MccTime.offset(zone, now)}) · now ${MccTime.display(now.toString(), zone, now)}",
            style = MaterialTheme.typography.bodyMedium)
        Text(mcc.app.programs.Language.text("This app displays times in your selected time zone. Termux stores times in UTC."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("In Termux · " + (mccTz?.let { (it.tz ?: "unspecified") + (it.source?.let { s -> " (source · $s)" } ?: "") +
            (it.problem?.let { p -> " - $p" } ?: "") } ?: "unchecked"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OpLine("tz")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { pick = true }) { Text(stringResource(R.string.ui_141)) }
            OutlinedButton(onClick = { app.exec.tzRead() }) { Text(stringResource(R.string.ui_9)) }
            if (zoneId != MccTime.DEFAULT_ZONE) TextButton(onClick = { app.settings.timezone = MccTime.DEFAULT_ZONE; app.exec.tzSet(MccTime.DEFAULT_ZONE) }) {
                Text(stringResource(R.string.ui_142)) }
        }
    }
    SectionCard("Agenda · stalled tasks") {
        HelpDot("settings.stuck") // Explain the stall threshold.
        Text("Agenda flags a task as stalled if it stays at one stage longer than ${mcc.core.exec.StuckThreshold.label(stuck)}.", style = MaterialTheme.typography.bodySmall)
        // ready choices for a quick pick, and the user's own hours and minutes
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            mcc.core.exec.StuckThreshold.PRESET_HOURS.forEach { h -> ToneFilterChip(stuck == h * 60, { app.settings.stuckMinutes = h * 60 }, "$h h") }
            val own = stuck !in mcc.core.exec.StuckThreshold.presetMinutes()
            ToneFilterChip(own, { ownStuck = true }, if (own) "Custom · ${mcc.core.exec.StuckThreshold.label(stuck)}" else "Custom…")
        }
    }
    if (ownStuck) StuckOwnDialog(stuck, onSave = { m -> ownStuck = false; app.settings.stuckMinutes = m
        app.exec.messages.tryEmit("Stall threshold · " + mcc.core.exec.StuckThreshold.label(m)) }, onDismiss = { ownStuck = false })
    SectionCard("Agenda · board refresh interval") {
        HelpDot("settings.board_check")
        Text("While Agenda is open, it checks the board every " +
            (if (boardCheck == 0) "manual" else if (boardCheck < 60) "$boardCheck s" else "${boardCheck / 60} min") +
            ". Choose 5 s for live updates. Delivery depends on publication on the computer and the connection.", style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Settings.BOARD_CHECK_CHOICES.forEach { s ->
                ToneFilterChip(boardCheck == s, { app.settings.boardCheckSeconds = s }, when {
                    s == 0 -> "Manual"; s < 60 -> "$s s"; else -> "${s / 60} min" })
            }
        }
    }
    if (pick) TzPickerDialog(zoneId, onPick = { z -> pick = false; app.settings.timezone = z; app.exec.tzSet(z) }, onDismiss = { pick = false })
}

/** searchable IANA list: type the English city or region (space = underscore) */
@Composable
fun TzPickerDialog(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.ui_143), "settings.timezone") },
        text = { TzPicker(current, onPick) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) } })
}

/** the picker body (also shown on its own in the previews: a text field inside a Dialog never idles in Robolectric) */
@Composable
fun TzPicker(current: String, onPick: (String) -> Unit, initial: String = "") {
    var q by rememberSaveable { mutableStateOf(initial) }
    val found = remember(q) { MccTime.searchZones(q) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(q, { q = it }, label = { mcc.app.ui.screens.FieldLabel(stringResource(R.string.ui_144)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("current · $current · found · ${found.size}", style = MaterialTheme.typography.labelSmall)
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            if (found.isEmpty()) Text(mcc.app.programs.Language.text("Unknown zone. Try Europe/Warsaw, America/New_York or Asia/Tokyo."), style = MaterialTheme.typography.bodySmall)
            found.take(80).forEach { z ->
                Text((if (z == current) "● " else "") + z + "  " + MccTime.offset(MccTime.zone(z), UiClock.now()),
                    modifier = Modifier.fillMaxWidth().clickable { onPick(z) }.padding(vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (found.size > 80) Text(mcc.app.programs.Language.text("Showing first 80. Refine your search."), style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Validate custom stall thresholds in hours and minutes without silently adjusting invalid input. */
@Composable
private fun StuckOwnDialog(current: Int, onSave: (Int) -> Unit, onDismiss: () -> Unit) {
    var h by remember { mutableStateOf((current / 60).toString()) }
    var m by remember { mutableStateOf((current % 60).toString()) }
    var why by remember { mutableStateOf<String?>(null) }
    val digits = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
    AlertDialog(onDismissRequest = onDismiss,
        title = { HelpTitle("Custom stall threshold", "settings.stuck") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(mcc.app.programs.Language.text("How long a task can stay at one stage before Agenda flags it as stalled."),
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(h, { h = it; why = null }, label = { FieldLabel("hours") }, singleLine = true, keyboardOptions = digits,
                        modifier = Modifier.weight(1f).testTag("stuck_own_hours"))
                    OutlinedTextField(m, { m = it; why = null }, label = { FieldLabel("minutes") }, singleLine = true, keyboardOptions = digits,
                        modifier = Modifier.weight(1f).testTag("stuck_own_minutes"))
                }
                why?.let { ErrorText(it) }
            }
        },
        confirmButton = { TextButton(onClick = {
            when (val r = mcc.core.exec.StuckThreshold.parse(h, m)) {
                is mcc.core.exec.StuckThreshold.Parsed.Ok -> onSave(r.minutes)
                is mcc.core.exec.StuckThreshold.Parsed.Bad -> why = r.why
            }
        }) { Text(mcc.app.programs.Language.text("Save")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) } })
}
