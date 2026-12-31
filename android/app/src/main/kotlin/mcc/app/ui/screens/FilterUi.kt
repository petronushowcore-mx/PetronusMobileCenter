package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import mcc.app.ui.theme.Tokens

/**
 * one compact filter row instead of the permanent chip block. "Filter" opens a panel that slides down
 * from the top; the active filters show as a count badge + short chips; "Reset" clears them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilterBar(activeCount: Int, summary: List<String>, open: Boolean, onToggle: () -> Unit, onReset: () -> Unit,
              trailing: String? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onToggle, modifier = Modifier.testTag("filter_toggle")
            .semantics { contentDescription = if (open) "Close filter" else "Open filter" + if (activeCount > 0) ", active · $activeCount" else "" }) {
            BadgedBox(badge = { if (activeCount > 0) Badge(containerColor = Tokens.Steel, contentColor = Tokens.Graphite) { Text("$activeCount") } }) {
                Icon(Icons.Filled.FilterList, null, tint = if (activeCount > 0) Tokens.SteelBright else Tokens.SteelDim)
            }
            Spacer(Modifier.width(10.dp))
            Text(if (open) "Filter ▲" else "Filter")
        }
        Row(Modifier.weight(1f).padding(start = 8.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (summary.isEmpty()) trailing?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            summary.forEach { InfoChip(it) }
        }
        if (activeCount > 0) TextButton(onClick = onReset, modifier = Modifier.testTag("filter_reset")) { Text(stringResource(R.string.ui_125)) }
    }
}

/**
 * The slide-down panel over the list ([content] = the list). Tapping the dim area cancels. Reduce-motion:
 * the panel appears without the slide.
 */
@Composable
fun FilterPanelHost(open: Boolean, onApply: () -> Unit, onCancel: () -> Unit, onResetDraft: () -> Unit, draftCount: Int,
                    panel: @Composable ColumnScope.() -> Unit, content: @Composable BoxScope.() -> Unit) {
    val reduce = Tokens.LocalReduceMotion.current
    Box(Modifier.fillMaxSize()) {
        content()
        AnimatedVisibility(open, enter = if (reduce) fadeIn(snap()) else fadeIn(tween(180)),
            exit = if (reduce) fadeOut(snap()) else fadeOut(tween(160))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
                .clickable(interactionSource = MutableInteractionSource(), indication = null, onClickLabel = "Close filter") { onCancel() })
        }
        AnimatedVisibility(open,
            enter = if (reduce) fadeIn(snap()) else expandVertically(tween(260), expandFrom = Alignment.Top) + fadeIn(tween(200)),
            exit = if (reduce) fadeOut(snap()) else shrinkVertically(tween(200), shrinkTowards = Alignment.Top) + fadeOut(tween(160))) {
            Surface(Modifier.fillMaxWidth().testTag("filter_panel"), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.large.copy(topStart = androidx.compose.foundation.shape.CornerSize(0.dp),
                    topEnd = androidx.compose.foundation.shape.CornerSize(0.dp)), shadowElevation = 6.dp) {
                Column(Modifier.padding(16.dp)) {
                    Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) { panel() }
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onResetDraft, enabled = draftCount > 0, modifier = Modifier.testTag("filter_draft_reset")) { Text(stringResource(R.string.ui_125)) }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onCancel, modifier = Modifier.testTag("filter_cancel")) { Text(stringResource(R.string.ui_66)) }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = onApply, modifier = Modifier.testTag("filter_apply")) { Text(stringResource(R.string.ui_45)) }
                    }
                }
            }
        }
    }
}

/** a labelled group of chips inside the panel */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilterGroup(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** swipe left on a list card asks "Delete?" (the card itself never disappears without the confirm) */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwipeToDelete(onAsk: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        if (v == SwipeToDismissBoxValue.EndToStart) onAsk()
        false   // never dismissed by the swipe alone
    })
    SwipeToDismissBox(state, enableDismissFromStartToEnd = false, backgroundContent = {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer, MaterialTheme.shapes.medium).padding(horizontal = 20.dp),
            contentAlignment = Alignment.CenterEnd) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(mcc.app.programs.Language.text("Delete"), color = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(22.dp))
            }
        }
    }) { content() }
}
