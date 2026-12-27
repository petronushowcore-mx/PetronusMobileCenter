@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package mcc.app.ui.screens

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import mcc.app.R
import androidx.compose.material.icons.filled.Check

import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Help
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import mcc.app.ui.theme.Tokens
import mcc.app.ui.theme.Tone
import mcc.core.mcc.SvcState
import mcc.app.ui.theme.Bad
import mcc.app.ui.theme.Ok
import mcc.app.ui.theme.Unknown
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.CouraStatus
import mcc.core.mcc.CouraWords
import mcc.core.mcc.TaskRevision
import mcc.core.mcc.RuText

@Composable
fun StatusDot(state: Boolean?, label: String, modifier: Modifier = Modifier) = ToneRow(Tokens.ok(state), label, modifier)

/** icon + label in the token colour (statuses, services); the colour change is animated unless "remove animations" */
@Composable
fun ToneRow(tone: Tone, label: String, modifier: Modifier = Modifier, sub: String? = null) {
    val reduce = Tokens.LocalReduceMotion.current
    val col by animateColorAsState(tone.color, Tokens.anim(reduce), label = "tone")
    Row(modifier, verticalAlignment = if (sub == null) Alignment.CenterVertically else Alignment.Top) {
        Icon(tone.icon, contentDescription = null, tint = col, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** service row: 8080 / 8765 / recognizer; [optional] = an off optional service is a neutral grey dot */
@Composable
fun SvcRow(state: SvcState?, label: String, optional: Boolean = false, sub: String? = null) =
    ToneRow(Tokens.svc(state, optional), label, sub = sub)

/** card: graphite container, 18dp corners, 1dp border. over a theme's living background the card is
 *  frosted - its fill lets the background show through (Tokens.panel), the thin border and the text stay as they are */
@Composable
fun MccCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null,
            content: @Composable ColumnScope.() -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = Tokens.panel(MaterialTheme.colorScheme.surfaceContainer),
        contentColor = MaterialTheme.colorScheme.onSurface)
    val border = BorderStroke(Tokens.CardBorder, MaterialTheme.colorScheme.outlineVariant)
    // long-press (delete with a confirm) on list cards
    if (onClick != null && onLongClick != null) Card(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Delete"),
        shape = MaterialTheme.shapes.medium, colors = colors, border = border) { content() }
    else if (onClick != null) Card(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        colors = colors, border = border) { content() }
    else Card(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, colors = colors, border = border) { content() }
}

@Composable
fun SectionCard(title: String? = null, modifier: Modifier = Modifier, tone: Tone? = null, help: String? = null, content: @Composable () -> Unit) {
    MccCard(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Row(verticalAlignment = Alignment.CenterVertically) {
                tone?.let { Icon(it.icon, null, tint = it.color, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (help != null) HelpDot(help)
            }
            content()
        }
    }
}

/** A read-only pill chip (no ripple, not clickable); with a [tone] it shows the token icon and a tinted border. */
@Composable
fun InfoChip(text: String, modifier: Modifier = Modifier, tone: Tone? = null) {
    androidx.compose.material3.Surface(modifier, shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, tone?.color?.copy(alpha = 0.45f) ?: MaterialTheme.colorScheme.outlineVariant),
        color = tone?.color?.copy(alpha = 0.10f) ?: MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            tone?.let { Icon(it.icon, null, tint = it.color, modifier = Modifier.size(15.dp)); Spacer(Modifier.width(5.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** a selectable pill with the token icon (filters, horizon/type pickers) */
@Composable
fun ToneFilterChip(selected: Boolean, onClick: () -> Unit, text: String, tone: Tone? = null) {
    // Use a check mark, a steel fill and a stronger border for the selected chip.
    val c = tone?.color ?: Tokens.Steel
    androidx.compose.material3.FilterChip(selected, onClick, label = { Text(text) }, shape = MaterialTheme.shapes.small,
        leadingIcon = if (selected) { { Icon(androidx.compose.material.icons.Icons.Filled.Check, "selected", tint = Tokens.Graphite, modifier = Modifier.size(16.dp)) } }
            else tone?.let { t -> { Icon(t.icon, null, tint = t.color, modifier = Modifier.size(16.dp)) } },
        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
            selectedContainerColor = c, selectedLabelColor = Tokens.Graphite, selectedLeadingIconColor = Tokens.Graphite),
        border = androidx.compose.material3.FilterChipDefaults.filterChipBorder(true, selected,
            borderColor = MaterialTheme.colorScheme.outlineVariant, selectedBorderColor = c, selectedBorderWidth = 1.5.dp),
        modifier = Modifier.semantics { this.selected = selected })
}

/** Show the quadrant from MCC as a read-only chip. */
@Composable
fun QuadrantChip(item: CaptureItem) {
    RuText.quadrant(item.quadrant)?.let { InfoChip(it, tone = Tokens.quadrant(RuText.quadrantCode(item.quadrant))) }
}

/** Label a local choice explicitly. The chip leaves the quadrant stored in MCC unchanged. */
@Composable
fun QuadrantPickChip(item: CaptureItem, local: String?, onClick: () -> Unit) {
    val code = mcc.core.mcc.Eisenhower.effective(item, local)
    val label = mcc.core.mcc.Eisenhower.LABELS[code] ?: code
    val t = Tokens.quadrant(code)
    androidx.compose.material3.AssistChip(onClick = onClick, label = { Text(label + if (local != null) " (on this phone)" else "") },
        shape = MaterialTheme.shapes.small, leadingIcon = { Icon(t.icon, null, tint = t.color, modifier = Modifier.size(16.dp)) },
        modifier = Modifier.semantics { contentDescription = "Quadrant · $label. Change" })
}

@Composable
fun QuadrantDialog(item: CaptureItem, local: String?, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    val cur = mcc.core.mcc.Eisenhower.effective(item, local)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.ui_111), "task.quadrant") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Recording quadrant · ${RuText.quadrant(item.quadrant) ?: "unsorted"}. This phone stores your choice.",
                    style = MaterialTheme.typography.bodySmall)
                mcc.core.mcc.Eisenhower.ORDER.forEach { q ->
                    Row(Modifier.fillMaxWidth().clickable { onDismiss(); onPick(q) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(selected = q == cur, onClick = { onDismiss(); onPick(q) })
                        Tokens.quadrant(q).let { Icon(it.icon, null, tint = it.color, modifier = Modifier.size(18.dp)) }
                        Spacer(Modifier.width(8.dp))
                        Text(mcc.core.mcc.Eisenhower.LABELS.getValue(q))
                    }
                }
            }
        },
        confirmButton = { if (local != null) TextButton(onClick = { onDismiss(); onPick(null) }) { Text(stringResource(R.string.ui_112)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemHeader(item: CaptureItem, title: String? = null, localQuadrant: String? = null, onQuadrant: (() -> Unit)? = null,
               showTaskStatus: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(RuText.clean(title ?: item.summary ?: item.text), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            InfoChip(item.kind.ru)
            if (showTaskStatus && item.isTask) item.taskStatus?.let { InfoChip(it.ru, tone = Tokens.status(it)) }
            if (onQuadrant != null) QuadrantPickChip(item, localQuadrant, onQuadrant) else QuadrantChip(item)
            item.productLabel?.let { InfoChip(it) }  // Hide missing products.
            (item.deadlineRaw ?: item.deadline)?.let { InfoChip("due $it") }
        }
        val st = buildList {
            add(RuText.status(item.status))
            // Task status appears in the chip above.
            if (!item.classified) add("no model analysis")
        }.joinToString(" · ")
        Text(st, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (item.summary != null && item.summary != item.text) {
            Text(RuText.clean(item.text), style = MaterialTheme.typography.bodyMedium)
        }
        if (item.tasks.isNotEmpty()) {
            item.tasks.forEach { t -> Text("• " + RuText.clean(t.title), style = MaterialTheme.typography.bodyMedium) }
        }
        item.classifyError?.let { Text("model · ${RuText.clean(it)}", style = MaterialTheme.typography.bodySmall, color = Bad) }
        item.revision?.let { CouraBlock(it) }
        // when the record was made, in the chosen zone (MCC keeps UTC); no time -> 'time unknown'
        Text(createdText(item.created), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(item.id, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
    }
}

/** MCC 3.1.5 revision + Coura receipt, read-only, in MCC's own honest words. Coura = local inbox on the phone. */
@Composable
fun CouraBlock(t: TaskRevision) {
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        CouraWords.revisionLine(t)?.let { Text(RuText.clean(it), style = small, color = if (t.revisionHanded == false) Bad else muted) }
        t.receipt?.let { r ->
            Text("Coura: " + RuText.clean(CouraWords.status(r)), style = small,
                color = if (r.held && r.status != CouraStatus.OUTCOME_UNKNOWN && r.heldStatus != CouraStatus.OUTCOME_UNKNOWN) muted else Bad)
            Text(CouraWords.unmeasuredLine(r), style = small, color = muted)
            Text("In the Coura inbox on this phone. Nothing sent." + (if (t.historyCount > 1) " · attempts · ${t.historyCount}" else ""),
                style = small, color = muted)
        }
        t.couraKey?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline) }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit,
                  help: String) {   // Require a help action on each dialog.
    AlertDialog(
        onDismissRequest = onDismiss,
        // Show the help action in the dialog title.
        title = { DialogTitle(title, help) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) } },
    )
}

/** Dialog title with help link. */
@Composable
fun DialogTitle(title: String, help: String, maxLines: Int = Int.MAX_VALUE,
                overflow: androidx.compose.ui.text.style.TextOverflow = androidx.compose.ui.text.style.TextOverflow.Clip) =
    Row(verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), maxLines = maxLines, overflow = overflow); HelpDot(help)
}

@Composable
fun TextInputDialog(
    title: String, label: String, initial: String = "", confirm: String = "Done", singleLine: Boolean = false,
    hint: String? = null, onConfirm: (String) -> Unit, onDismiss: () -> Unit, help: String,   // Required help card.
    dismissOnConfirm: Boolean = true, feedback: String? = null,
    /** the dialog is its own window; FLAG_SECURE on it when the typed text is an idea */
    secure: Boolean = false,
) {
    var v by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(securePolicy =
            if (secure) androidx.compose.ui.window.SecureFlagPolicy.SecureOn else androidx.compose.ui.window.SecureFlagPolicy.Inherit),
        title = { DialogTitle(title, help) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                hint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                feedback?.let { ErrorText(it) }
                OutlinedTextField(v, { v = it }, label = { mcc.app.ui.screens.FieldLabel(label) }, singleLine = singleLine, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(enabled = v.isNotBlank(), onClick = { if (dismissOnConfirm) onDismiss(); onConfirm(v.trim()) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_66)) } },
    )
}

@Composable
fun ErrorText(msg: String) = Text(RuText.clean(msg), color = Bad, style = MaterialTheme.typography.bodyMedium)

/** Ellipsize the field label and show long names above the field. */
@Composable
fun FieldLabel(text: String) = Text(text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)

/** Allow checkboxes to wrap at spaces without splitting words at larger font sizes. */
@Composable
fun WordSafeText(text: String, modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
                 onLayout: (androidx.compose.ui.text.TextLayoutResult) -> Unit = {}) {
    val base = androidx.compose.material3.LocalTextStyle.current
    var scale by androidx.compose.runtime.remember(text) { androidx.compose.runtime.mutableStateOf(1f) }
    // Use the default 14 sp when fontSize is unspecified to avoid invalid multiplication.
    val size = if (base.fontSize.isSpecified) base.fontSize else 14.sp
    Text(text, modifier, style = if (scale == 1f) base else base.copy(fontSize = size * scale), onTextLayout = { r ->
        onLayout(r); val ends = (0 until r.lineCount).map { r.getLineEnd(it) }
        if (mcc.core.ui.WordBreak.midWord(text, ends)) mcc.core.ui.WordBreak.next(scale)?.let { scale = it }
    })
}
