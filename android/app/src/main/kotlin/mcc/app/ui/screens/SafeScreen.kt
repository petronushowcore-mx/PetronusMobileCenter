package mcc.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.LocalApp
import mcc.app.data.VaultPlateJournal
import mcc.app.vault.IdeaPlayer

/** One direction of the vault: what it is called, what it holds, where it opens. */
internal data class SafeDirection(val id: String, val title: String, val about: String, val route: String)

internal val SAFE_DIRECTIONS = listOf(
    SafeDirection("ideas", "Ideas", "Ideas saved by voice in Create or typed", "ideas"),
    SafeDirection("profile", "Profile", "Incoming data", "safe"),
)

/** A selected pairing document survives the picker closing the vault for re-authentication. */
@Composable
fun SafeScreen(nav: NavHostController) {
    val app = LocalApp.current
    val pairing = remember(app) { VaultPlateJournal(app) }
    var pickerOwner by remember { mutableStateOf<String?>(null) }
    var selection by remember { mutableStateOf<Pair<String, Uri>?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var paired by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val owner = pickerOwner
        pickerOwner = null
        selection = if (uri != null && owner != null) owner to uri else null
    }

    VaultGateScreen {
        val epoch = app.vault.accessEpoch.collectAsState().value
        val scope = rememberCoroutineScope()
        var saving by remember(epoch) { mutableStateOf(false) }
        val selected = selection
        OpenSafeScreen(nav, showSelectedProfile = selected != null, paired = paired, pairingControls = {
            notice?.let { Text(it) }
            if (selected != null) {
                Text(mcc.app.programs.Language.text("Pairing file selected"))
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    scope.launch {
                        val installed = try {
                            withContext(Dispatchers.IO) { pairing.installFirstPairing(selected.second, selected.first, epoch) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                        saving = false
                        selection = null
                        if (app.vault.isOpen && app.vault.accessEpoch.value == epoch) {
                            paired = installed
                            notice = if (installed) "Profile connected" else "Profile disconnected"
                        }
                    }
                }) { Text(mcc.app.programs.Language.text("Connect profile")) }
                TextButton(enabled = !saving, onClick = { selection = null }) { Text(mcc.app.programs.Language.text("Cancel")) }
            } else if (!paired && pairing.firstProfileAvailable()) {
                TextButton(onClick = {
                    val owner = pairing.pairingOwner(epoch)
                    if (owner != null) {
                        pickerOwner = owner
                        notice = null
                        picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }
                }) { Text(mcc.app.programs.Language.text("Choose pairing file")) }
            }
        })
    }
}

@Composable
private fun OpenSafeScreen(
    nav: NavHostController,
    showSelectedProfile: Boolean,
    paired: Boolean,
    pairingControls: @Composable () -> Unit,
) {
    val app = LocalApp.current
    var showingProfile by remember { mutableStateOf(showSelectedProfile) }
    var importingPlate by remember { mutableStateOf(false) }
    if (importingPlate) {
        VaultPlateJournalScreen(onBack = { importingPlate = false })
        return
    }
    if (showingProfile) {
        key(paired) {
            VaultProfileScreen(
                app.vault,
                onBack = { showingProfile = false },
                onImportPlate = { importingPlate = true },
                pairingControls = pairingControls,
                loadVoice = { epoch -> withContext(Dispatchers.IO) { app.localVoiceThoughtJournal.entries(epoch) } },
                playVoice = { ideaId, epoch ->
                    IdeaPlayer.play(app.vault) { app.localVoiceThoughtJournal.original(ideaId, epoch) }
                },
            ) {
                withContext(Dispatchers.IO) { readVaultProfile(app) }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(16.dp).testTag("safe_screen"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HelpTitle("Vault", "safe")
        Text(mcc.app.programs.Language.text("Vault open. Browse vault categories here. Leaving locks the vault."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SAFE_DIRECTIONS.forEach { d ->
            Surface(
                onClick = { if (d.id == "profile") showingProfile = true else push(nav, d.route) },
                modifier = Modifier.fillMaxWidth().testTag("safe_direction_" + d.id),
                shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Lightbulb, contentDescription = null)
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.title, style = MaterialTheme.typography.titleMedium)
                        Text(d.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Filled.ChevronRight, contentDescription = null)
                }
            }
        }
    }
}
