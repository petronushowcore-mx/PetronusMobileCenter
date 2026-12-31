package mcc.app.ui.screens

import android.view.View
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.LocalApp
import mcc.app.data.VaultPlateJournal

@Composable
internal fun VaultPlateJournalScreen(onBack: () -> Unit) {
    val app = LocalApp.current
    val epoch = app.vault.accessEpoch.collectAsState().value
    if (!app.vault.isOpen) return
    BackHandler(onBack = onBack)
    if (!mcc.app.programs.ProgramMenu.installed("digital_plate")) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onBack) { Text(mcc.app.programs.Language.text("Back to profile")) }
            Button(onClick = { mcc.app.programs.ProgramMenu.visible = true }) { Text(mcc.app.programs.Language.text("Add Digital Plate to use the journal")) }
        }
        return
    }
    val access = remember(app) { VaultPlateJournal(app) }
    val uiScope = rememberCoroutineScope()
    var scope by remember(epoch) { mutableStateOf<VaultPlateJournal.Scope?>(null) }
    var pending by remember(epoch) { mutableStateOf(true) }
    var confirming by remember(epoch) { mutableStateOf(false) }
    var message by remember(epoch) { mutableStateOf<String?>(null) }
    var applied by remember(epoch) { mutableIntStateOf(0) }
    var unchanged by remember(epoch) { mutableIntStateOf(0) }

    LaunchedEffect(access, epoch) {
        val authorized = withContext(Dispatchers.IO) { runCatching { access.reopen(epoch) }.getOrNull() }
        if (app.vault.accessEpoch.value == epoch && app.vault.isOpen) {
            scope = authorized
            pending = false
        }
    }
    Column(Modifier.fillMaxSize().padding(16.dp).testTag("vault_plate_journal"),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text(mcc.app.programs.Language.text("Back to profile")) }
        Text(mcc.app.programs.Language.text("Digital Plate journal"), style = MaterialTheme.typography.headlineSmall)
        Text(mcc.app.programs.Language.text("Import saved entries, intervals and measurements from this device into your vault."))
        message?.let { Text(it) }
        val granted = scope
        if (granted == null) {
            Button(enabled = !pending, onClick = { confirming = true }) { Text(mcc.app.programs.Language.text("Connect journal")) }
        } else {
            Text("Saved · $applied")
            Text("Already in vault · $unchanged")
            val bridge = remember(granted) {
                DigitalPlateWeb(app, cameraAvailable = false, dictationAvailable = false,
                    onCall = { call, reply ->
                        val raw = call.observation
                        if (call.operation == "journal" && raw != null) {
                            uiScope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { access.offer(granted, raw) }.getOrDefault("retry")
                                }
                                if (app.vault.accessEpoch.value == granted.epoch && app.vault.isOpen) {
                                    when (result) {
                                        "applied" -> applied++
                                        "unchanged" -> unchanged++
                                        "denied" -> message = "Vault rejected journal entry"
                                        "retry" -> message = "Entry pending. Try importing it again next time."
                                    }
                                    reply(Result.success(result))
                                }
                            }
                        }
                    }, cancelAll = {}, journalOnly = true)
            }
            AndroidView(
                factory = { context -> WebView(context).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    bridge.attach(this)
                } },
                modifier = Modifier.size(1.dp).alpha(0f),
                onRelease = bridge::release,
            )
        }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(mcc.app.programs.Language.text("Connect the journal to this vault?")) },
        text = { Text(mcc.app.programs.Language.text("This links the journal on this device to the current profile.")) },
        confirmButton = { TextButton(onClick = {
            confirming = false
            pending = true
            uiScope.launch {
                val authorized = withContext(Dispatchers.IO) {
                    runCatching { access.confirm(epoch) }.getOrNull()
                }
                if (app.vault.accessEpoch.value == epoch && app.vault.isOpen) {
                    scope = authorized
                    pending = false
                    message = if (authorized == null) "Open the vault and link the journal owner’s profile" else null
                }
            }
        }) { Text(mcc.app.programs.Language.text("Connect")) } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(mcc.app.programs.Language.text("Cancel")) } },
    )
}
