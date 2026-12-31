package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import mcc.app.LocalApp
import mcc.core.mcc.CaptureOutcome
import mcc.core.mcc.Readback
import mcc.core.mcc.RuText

@Composable
fun CaptureResultScreen(nav: NavHostController) {
    val app = LocalApp.current
    val last by app.capture.last.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(mcc.app.programs.Language.text("Last recording"), style = MaterialTheme.typography.headlineSmall)
        val o = last
        if (o == null) Text(stringResource(R.string.ui_145)) else CaptureResultContent(o, onClose = { nav.popBackStack() },
            onOpenVault = { push(nav, vaultRouteFor(o)) })
        // Provide routes to the source recording, task and Agenda through push or goTo.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            val id = o?.item?.id
            if (id != null && !mcc.core.mcc.CaptureGate.locked(o)) {
                androidx.compose.material3.OutlinedButton(onClick = { push(nav, mcc.app.ui.features.Screens.card(id)) }) { Text(mcc.app.programs.Language.text("Open card")) }
                androidx.compose.material3.OutlinedButton(onClick = { push(nav, mcc.app.ui.features.Screens.task(id)) }) { Text(mcc.app.programs.Language.text("Open task")) }
            }
            androidx.compose.material3.OutlinedButton(onClick = { mcc.app.goTo(nav, "agenda") }) { Text(mcc.app.programs.Language.text("Agenda")) }
            HelpDot("result.open")
        }
    }
}

/** Summary, tasks, unclear words and the answer buttons for one capture. */
@Composable
fun CaptureResultContent(o: CaptureOutcome, onClose: () -> Unit, onOpenVault: (() -> Unit)? = null) {
    val app = LocalApp.current
    // Outside the vault, show only an idea marker and a link that requires unlocking.
    if (mcc.core.mcc.CaptureGate.locked(o)) {
        SectionCard("Saved to vault") {
            Text(mcc.core.mcc.CaptureGate.LOCKED_TEXT, Modifier.testTag("result_locked"), style = MaterialTheme.typography.bodyMedium)
            if (onOpenVault != null) androidx.compose.material3.OutlinedButton(onClick = onOpenVault, modifier = Modifier.testTag("result_open_vault")) { Text(mcc.app.programs.Language.text("Open in vault")) }
            TextButton(onClick = onClose) { Text(stringResource(R.string.ui_5)) }
        }
        return
    }
    SectionCard(if (o.ok) "Saved in MCC" else "Saved with errors") {
        mcc.core.mcc.VaultText.heardShown(o)?.let { Text("Heard “${RuText.clean(it)}”", style = MaterialTheme.typography.bodyMedium) }
        val speech = Readback.speech(o)
        Row {
            Text("MCC: ${speech}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary)
            TextButton(onClick = { app.capture.speakAgain() }) { Icon(Icons.AutoMirrored.Filled.VolumeUp, "Read aloud") }
        }
        o.error?.let { ErrorText(it) }
        o.item?.let { item ->
            ItemHeader(item)
            ItemActions(item)
        } ?: Text(mcc.app.programs.Language.text("Recording missing from the MCC queue. Refresh Tasks and check again."), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onClose) { Text(stringResource(R.string.ui_5)) }
    }
}

/** Encode the idea ID as in Screens.idea. */
fun vaultRouteFor(o: CaptureOutcome): String =
    o.item?.id?.let { mcc.app.ui.features.Screens.idea(it) } ?: "ideas"
