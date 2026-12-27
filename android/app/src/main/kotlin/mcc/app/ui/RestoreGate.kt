package mcc.app.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.MutableStateFlow
import mcc.core.v080.RestoreConfirm

/** One app-wide restore confirmation dialog rendered by Root. */
object RestoreGate {
    data class Ask(val title: String, val restore: () -> Unit)
    val ask = MutableStateFlow<Ask?>(null)
    /** Require confirmation unless MccApp sets Settings.restoreNoConfirm. */
    @Volatile var noConfirm: () -> Boolean = { RestoreConfirm.DEFAULT_NO_CONFIRM }
    /** Use this gate for restore buttons and snackbar actions. */
    fun request(what: String, restore: () -> Unit) =
        RestoreConfirm.gate(noConfirm(), what, { t, r -> ask.value = Ask(t, r) }, restore)
}

@Composable
fun RestoreGateDialog() {
    val a by RestoreGate.ask.collectAsState()
    val cur = a ?: return
    AlertDialog(onDismissRequest = { RestoreGate.ask.value = null },
        title = { mcc.app.ui.screens.DialogTitle(cur.title, "trash") }, text = { Text(RestoreConfirm.NOTE) },
        confirmButton = { TextButton({ RestoreGate.ask.value = null; cur.restore() }, Modifier.testTag("restore_confirm_yes")) { Text(RestoreConfirm.YES) } },
        dismissButton = { TextButton({ RestoreGate.ask.value = null }, Modifier.testTag("restore_confirm_no")) { Text(RestoreConfirm.NO) } })
}
