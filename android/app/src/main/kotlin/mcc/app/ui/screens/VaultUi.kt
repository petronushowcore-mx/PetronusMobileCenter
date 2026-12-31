package mcc.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import mcc.app.LocalApp
import mcc.core.ideas.VaultGate

/** Require a vault password and explain recovery limits during setup. Read ideas only while unlocked. */
@Composable
fun VaultGateScreen(content: @Composable () -> Unit) {
    mcc.app.ui.SecureScreen()
    val app = LocalApp.current
    var open by remember { mutableStateOf(app.vault.isOpen) }
    val accessEpoch = app.vault.accessEpoch.collectAsState().value
    // the vault closes when the APP leaves the screen, not on every step inside it. Inside the
    // navigation the lifecycle owner is a back stack entry, which stops on each move to another screen (a card, a task,
    // back to the list): the vault closed there and asked for the password again and again. The activity stops only
    // when the app goes to the background.
    val owner = (androidx.compose.ui.platform.LocalContext.current as? androidx.activity.ComponentActivity) ?: LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) { app.vault.close(); open = false } }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    if (open && app.vault.isOpen) {
        key(accessEpoch) { content() }
        return
    }
    var state by remember { mutableStateOf(app.vaultState()) }
    val enrolled = state == VaultGate.State.LOCKED
    // Disable autofill and keyboard learning. Wipe password arrays after use.
    val pw = remember { VaultPw() }
    val pw2 = remember { VaultPw() }
    var wrote by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    pw.onChange = { err = null }; pw2.onChange = { err = null }
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {   // Exclude the whole vault screen from autofill.
        val old = view.importantForAutofill
        view.importantForAutofill = VaultPw.AUTOFILL
        onDispose { view.importantForAutofill = old; pw.clear(); pw2.clear() }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary)
            Text(mcc.app.programs.Language.text(" Vault"), style = MaterialTheme.typography.headlineSmall)
        }
        if (state == VaultGate.State.RESET_ONLY) { VaultResetOnly { state = app.vaultState() }; return@Column }
        if (!enrolled) {
            Text(mcc.app.programs.Language.text("Create a vault password. The vault keeps your ideas on this phone."))
            SectionCard {
                Text(mcc.app.programs.Language.text("Important"), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                Text(VaultGate.WARNING, Modifier.testTag("vault_warning"), color = MaterialTheme.colorScheme.error)
            }
            VaultPasswordField(pw, "Use at least 4 characters with no upper limit. A four-digit PIN works.", Modifier.fillMaxWidth().testTag("vault_pw"))
            VaultPasswordField(pw2, "Repeat password", Modifier.fillMaxWidth().testTag("vault_pw2"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(wrote, { wrote = it }, Modifier.testTag("vault_wrote"))
                Text(mcc.app.programs.Language.text("I saved my password and understand that it cannot be recovered"))
            }
        } else {
            Text(mcc.app.programs.Language.text("Enter your vault password. The vault locks when you leave Ideas or lock your phone."))
            VaultPasswordField(pw, "Vault password", Modifier.fillMaxWidth().testTag("vault_pw"))
        }
        // Show alerts in the app even when Android notifications are muted.
        remember { mcc.core.ideas.VaultAlert.Unseen(java.io.File(app.noBackupFilesDir, mcc.app.notify.Notifier.UNSEEN_FILE)).count() }
            .takeIf { it > 0 }?.let { ErrorText(mcc.core.ideas.VaultAlert.unseenText(it)) }
        if (remember { app.notifier.vaultDegraded() }) ErrorText(mcc.core.ideas.VaultAlert.DEGRADED_TEXT)
        // Display secondary-channel failures and retry queued alerts on opening.
        val undelivered = remember { app.vaultAlertRetry(); app.vaultAlertUndelivered() }
        if (undelivered.isNotEmpty()) ErrorText(mcc.core.vaultfail.VaultFailChannels.DEGRADED + " (" + undelivered.joinToString("; ") + ")")
        err?.let { ErrorText(it) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("vault_go"), onClick = {
            val a = pw.take(); val b = pw2.take()
            busy = true
            // MccApp.vaultSubmit handles checks, cooldown, key derivation and failure events. The screen only awaits the result.
            val job = app.vaultSubmitAsync(a, b, wrote, enrolled)
            scope.launch {
                val r = job.await()
                busy = false
                when (r) {
                    is mcc.app.MccApp.VaultSubmit.Refused -> err = r.msg
                    mcc.app.MccApp.VaultSubmit.NotFirstSetup -> state = app.vaultState()
                    is mcc.app.MccApp.VaultSubmit.Opened -> {
                        if (!r.marked) app.capture.messages.tryEmit("Vault unlocked. Could not save the marker for writing while locked. Once locked, reopen the vault before saving an idea.")
                        state = VaultGate.State.LOCKED; open = true
                    }
                    is mcc.app.MccApp.VaultSubmit.Wrong -> err = r.msg
                    mcc.app.MccApp.VaultSubmit.EnrollFailed -> err = "Could not save password. Try again."
                    mcc.app.MccApp.VaultSubmit.Busy -> err = mcc.app.MccApp.VaultSubmit.BUSY_TEXT
                    mcc.app.MccApp.VaultSubmit.NoMemory -> err = mcc.app.MccApp.VaultSubmit.NO_MEMORY_TEXT
                }
            }
        }) { Text(if (enrolled) "Open vault" else "Save password and open vault") }
    }
}

/** With existing ideas and a damaged vault record, allow only acknowledged reset. */
@Composable
private fun VaultResetOnly(onDone: () -> Unit) {
    val app = LocalApp.current
    var sure by remember { mutableStateOf(false) }
    Text(VaultGate.RESET_TEXT, Modifier.testTag("vault_reset_text"), color = MaterialTheme.colorScheme.error)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(sure, { sure = it }, Modifier.testTag("vault_reset_sure"))
        Text(mcc.app.programs.Language.text("I understand that all ideas in this vault will be permanently deleted"))
    }
    Button(enabled = sure, modifier = Modifier.fillMaxWidth().testTag("vault_reset"), onClick = { app.vaultReset(); onDone() }) { Text(mcc.app.programs.Language.text("Reset")) }
}
