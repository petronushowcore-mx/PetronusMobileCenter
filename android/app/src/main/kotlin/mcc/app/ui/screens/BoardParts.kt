package mcc.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mcc.app.ui.theme.Tokens
import mcc.core.agenda.OurAgendaRequests

// Shared controls for the board, including switches, number pickers and single-choice rows.

/** a panel of the board with its title, and a line under the title; [help]: the card of the “?” next to the title */
@Composable
internal fun BoardTitledPanel(title: String, modifier: Modifier = Modifier, subtitle: String? = null, help: String? = null,
                              urgent: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    BoardPanel(modifier, urgent = urgent) {
        // Forward the caller's help ID to the button beside the title.
        if (help != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f)); HelpDot(help)
        } else Text(title, style = MaterialTheme.typography.titleSmall)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** a small line with an icon: who, when, how long. [tone]: the colour of both, the dim one when null */
@Composable
internal fun BoardMeta(icon: ImageVector, text: String, modifier: Modifier = Modifier, tone: Color? = null, lines: Int = 2) {
    val colour = tone ?: MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(16.dp), tint = colour)
        Text(text, style = MaterialTheme.typography.bodySmall, color = colour, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

/** a tick with its words and a line under them. A tick that is not [enabled] is shown and cannot be changed. */
@Composable
internal fun BoardCheck(text: String, checked: Boolean, tag: String, modifier: Modifier = Modifier, sub: String? = null,
                        enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
        .testTag(tag).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** a switch with its words and a line under them */
@Composable
internal fun BoardToggle(text: String, checked: Boolean, tag: String, sub: String? = null, enabled: Boolean = true,
                         onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).testTag(tag),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.titleSmall)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** a number between its limits with a button on either side; a button at its limit is off */
@Composable
internal fun BoardStepper(label: String, value: Int, range: IntRange, tag: String, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        IconButton(onClick = { onChange(value - 1) }, enabled = value > range.first, modifier = Modifier.testTag("$tag-minus")) {
            Icon(Icons.Filled.Remove, "Less")
        }
        Text(value.toString(), Modifier.testTag("$tag-value"), style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = { onChange(value + 1) }, enabled = value < range.last, modifier = Modifier.testTag("$tag-plus")) {
            Icon(Icons.Filled.Add, "More")
        }
    }
}

/** a choice of one value from named ones ([options]: the value and its words). Unlike [BoardSelect] it has no “All”
 *  and always holds a value; a value that is not among the options is shown as it is. */
@Composable
internal fun BoardChoice(label: String, value: String, options: List<Pair<String, String>>, tag: String, modifier: Modifier = Modifier,
                         enabled: Boolean = true, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            Row(Modifier.fillMaxWidth().height(40.dp).alpha(if (enabled) 1f else 0.45f).clip(shape)
                .border(1.dp, MaterialTheme.colorScheme.outline, shape)
                .clickable(enabled = enabled, role = Role.DropdownList, onClickLabel = label) { open = true }
                .padding(start = 12.dp, end = 4.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
                Text(options.firstOrNull { it.first == value }?.second ?: value, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 280.dp)) {
                options.forEach { (key, words) -> DropdownMenuItem(text = { Text(words) }, onClick = { onPick(key); open = false }) }
            }
        }
    }
}

/** a number of the automation with its name under it. A number the board did not measure is said so, never shown as
 *  zero; for a screen reader the tile is one phrase (“Markers · 2”). */
@Composable
internal fun BoardStat(label: String, value: Int?, tag: String, modifier: Modifier = Modifier, tone: Color? = null) {
    val shape = RoundedCornerShape(12.dp)
    val words = label + " · " + (value?.toString() ?: "unmeasured")
    Column(modifier.background(Tokens.panel(MaterialTheme.colorScheme.surfaceContainer), shape)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).padding(horizontal = 6.dp, vertical = 8.dp)
        .testTag(tag).clearAndSetSemantics { text = AnnotatedString(words) }, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value?.toString() ?: "?", style = MaterialTheme.typography.titleLarge, color = tone ?: MaterialTheme.colorScheme.onSurface,
            maxLines = 1)
        Text(label.lowercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, textAlign = TextAlign.Center)
    }
}

/** a thin bar filled to [part] of its width (from 0 to 1) */
@Composable
internal fun BoardBar(part: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).height(4.dp).background(MaterialTheme.colorScheme.primary))
    }
}

/** the line under a button of an action the computer does not apply yet */
@Composable
internal fun BoardUnsupported(modifier: Modifier = Modifier) = Text(OurAgendaRequests.UNSUPPORTED, modifier.testTag("board-unsupported"),
    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
