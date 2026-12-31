package mcc.app.ui.screens

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.LocalApp
import mcc.app.data.Settings
import mcc.app.ui.theme.Look
import mcc.app.ui.theme.Tokens
import mcc.core.ui.ThemeFiles
import mcc.core.ui.ThemeMode
import mcc.core.ui.ThemeShelf
import mcc.core.ui.ThemeSpec

// Appearance and Agenda settings.
// “Appearance”: the mode (light, dark, as the system), the list of themes, “Custom theme” (a theme file opened with the
// system's file picker), “Live background”, “Reduce motion”. “Agenda”: the stepper of the requests' threshold.

/** what “Custom theme” answered last; it stays under the button until the next try */
data class LookNote(val text: String, val bad: Boolean = false)

/** “Appearance” wired to the app: the look is kept (LookStore), “Custom theme” opens the system's file picker */
@Composable
fun LookCard() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<LookNote?>(null) }
    var deleting by remember { mutableStateOf<ThemeSpec?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) { note = LookNote("No theme file selected"); return@rememberLauncherForActivityResult }
        scope.launch {
            // a file over the limit is not read to its end; the strict check and the copy into the app's folder follow
            val bytes = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.use { ThemeFiles.readCapped(it) } }.getOrNull()
            }
            note = if (bytes == null) LookNote("Could not open theme file", bad = true) else when (val r = app.look.add(bytes)) {
                is ThemeShelf.Added.Ok -> LookNote("Theme “${r.theme.name}” " + if (r.replaced) "updated" else "added to list")
                is ThemeShelf.Added.Refused -> LookNote("Theme not added. " + r.reason, bad = true)
            }
        }
    }
    LookPanel(Look.themes, Look.themeId, Look.mode, Look.live, Look.calm, app.look::own, note,
        onMode = { m -> if (m == Look.mode) app.capture.messages.tryEmit("Mode “${m.ru}” is already selected") else app.look.mode(m) },
        onTheme = { t -> if (t.id == Look.themeId) app.capture.messages.tryEmit("Theme “${t.name}” is already selected") else app.look.pick(t.id) },
        onNew = {
            note = LookNote("Choose a theme file. The app copies it and leaves the original in place.")
            try { picker.launch(arrayOf("application/json", "text/plain", "*/*")) }
            catch (e: ActivityNotFoundException) { note = LookNote("No file picker on this phone", bad = true) }
        },
        onDelete = { deleting = it }, onLive = { app.look.live(it) }, onCalm = { app.look.calm(it) })
    deleting?.let { t ->
        ConfirmDialog("Delete theme?", "Removes “${t.name}” from the theme list. The original file stays in place.", "Delete",
            onConfirm = { app.look.remove(t.id); note = LookNote("Deleted theme “${t.name}”") }, onDismiss = { deleting = null }, help = "settings.look")
    }
}

/** the panel itself, no app inside (the previews draw it too) */
@Composable
fun LookPanel(themes: List<ThemeSpec>, themeId: String, mode: ThemeMode, live: Boolean, calm: Boolean, own: (String) -> Boolean, note: LookNote?,
              onMode: (ThemeMode) -> Unit, onTheme: (ThemeSpec) -> Unit, onNew: () -> Unit, onDelete: (ThemeSpec) -> Unit,
              onLive: (Boolean) -> Unit, onCalm: (Boolean) -> Unit) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    SectionCard(modifier = Modifier.testTag("look_card")) {
        HelpTitle("Appearance", "settings.look")
        Text(mcc.app.programs.Language.text("Light or dark"), style = MaterialTheme.typography.labelMedium, color = dim)
        ModeSegments(mode, onMode)
        Text(mcc.app.programs.Language.text("Theme"), style = MaterialTheme.typography.labelMedium, color = dim)
        themes.forEach { t -> ThemeRow(t, t.id == themeId, own(t.id), { onTheme(t) }, { onDelete(t) }) }
        OutlinedButton(onClick = onNew, modifier = Modifier.testTag("look_new")) {
            Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(mcc.app.programs.Language.text("Custom theme"))
        }
        Text(mcc.app.programs.Language.text("Ask an agent to create a theme file, then open it here."),
            style = MaterialTheme.typography.bodySmall, color = dim)
        note?.let { n ->
            Text(n.text, Modifier.testTag("look_note"), style = MaterialTheme.typography.bodySmall,
                color = if (n.bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        // the two switches act on the theme's background; a theme without one has nothing for them to switch
        val waves = themes.firstOrNull { it.id == themeId }?.background?.echo == true
        LabeledSwitch("Live background", live, sub = if (waves) "Waves move slowly and respond to touch" else "No background for this theme",
            enabled = waves, onChange = onLive)
        LabeledSwitch("Reduce motion", calm, sub = "Freeze the background to reduce eye strain and save battery", enabled = waves && live, onChange = onCalm)
    }
}

/** Highlight the selected light, dark or system appearance. */
@Composable
private fun ModeSegments(mode: ThemeMode, onMode: (ThemeMode) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(shape).border(1.dp, MaterialTheme.colorScheme.outline, shape)) {
        ThemeMode.entries.forEachIndexed { i, m ->
            val on = m == mode
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
            Box(Modifier.weight(1f).fillMaxHeight().heightIn(min = 40.dp)
                .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .selectable(selected = on, role = Role.RadioButton, onClick = { onMode(m) })
                .padding(horizontal = 6.dp, vertical = 4.dp).testTag("look_mode_" + m.code), contentAlignment = Alignment.Center) {
                Text(m.ru, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (on) Tokens.SteelBright else Tokens.TextDim)
            }
        }
    }
}

/** one theme of the list: its swatch, name and description, “Selected” on the chosen one; the user's own theme can be deleted */
@Composable
private fun ThemeRow(t: ThemeSpec, selected: Boolean, own: Boolean, onPick: () -> Unit, onDelete: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Surface(Modifier.fillMaxWidth(), shape = shape, color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, if (selected) Tokens.Sage.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).selectable(selected = selected, role = Role.RadioButton, onClick = onPick)
                .heightIn(min = 52.dp).padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 8.dp).testTag("look_theme_" + t.id),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clip(shape).background(swatch(t)).border(1.dp, MaterialTheme.colorScheme.outline, shape))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.name, style = MaterialTheme.typography.titleSmall)
                    if (t.description.isNotEmpty()) Text(t.description, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (selected) Text(mcc.app.programs.Language.text("Selected"), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = Tokens.Sage)
            }
            if (own) IconButton(onClick = onDelete, modifier = Modifier.testTag("look_delete_" + t.id)) {
                Icon(Icons.Filled.DeleteOutline, "Delete theme “${t.name}”")
            }
        }
    }
}

/** Show a solid color or a gradient from the upper left to the lower right. */
private fun swatch(t: ThemeSpec): Brush = t.swatch.map { Color(it) }.let { if (it.size == 1) SolidColor(it[0]) else Brush.linearGradient(it) }

/** “Agenda” wired to the app's settings */
@Composable
fun AgendaFreshCard() {
    val app = LocalApp.current
    val rev by app.settings.rev.collectAsState()
    val minutes = remember(rev) { app.settings.requestFreshMinutes }
    AgendaFreshPanel(minutes) { app.settings.requestFreshMinutes = it }
}

/** the panel itself: how old a request may be before the Agenda checks the task's stamp instead of applying it blindly */
@Composable
fun AgendaFreshPanel(minutes: Int, onChange: (Int) -> Unit) {
    SectionCard(modifier = Modifier.testTag("agenda_fresh_card")) {
        HelpTitle("Agenda", "settings.agenda_fresh")
        Stepper("Request age threshold, min", minutes, Settings.REQUEST_FRESH_MIN..Settings.REQUEST_FRESH_MAX, "agenda_fresh", onChange)
        Text(mcc.app.programs.Language.text("For older requests, Agenda checks the task seal before applying changes."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Disable increment and decrement at the bounds of [range]. */
@Composable
fun Stepper(label: String, value: Int, range: IntRange, tag: String, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        OutlinedIconButton(onClick = { onChange(value - 1) }, enabled = value > range.first, modifier = Modifier.size(36.dp).testTag(tag + "_minus")) {
            Icon(Icons.Filled.Remove, "Decrease $label", Modifier.size(18.dp))
        }
        Text(value.toString(), Modifier.widthIn(min = 40.dp).testTag(tag + "_value"), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        OutlinedIconButton(onClick = { onChange(value + 1) }, enabled = value < range.last, modifier = Modifier.size(36.dp).testTag(tag + "_plus")) {
            Icon(Icons.Filled.Add, "Increase $label", Modifier.size(18.dp))
        }
    }
}
