package mcc.app.programs

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.net.SocketTimeoutException
import java.io.IOException

internal object ProgramMenu {
    var view by mutableStateOf<Inventory?>(null)
        private set
    var visible by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var current by mutableStateOf<String?>(null)
    private var transfer by mutableStateOf<ProgramDownload?>(null)
    private var notice by mutableStateOf<String?>(null)
    private var failed by mutableStateOf<String?>(null)
    private var cancelling by mutableStateOf(false)
    private val progress = MutableStateFlow(0L to 0L)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun installed(id: String) = view?.installed?.contains(id) == true

    private fun load(context: Context, program: Program? = null, remove: Boolean = false) {
        if (busy) return
        busy = true
        failed = null
        notice = null
        current = program?.id
        progress.value = 0L to 0L
        cancelling = false
        val task = if (program != null && !remove) ProgramDownload() else null
        transfer = task
        worker.launch {
            try {
                view = withContext(Dispatchers.IO) {
                    when {
                        program == null -> ProgramStore.inventory(context)
                        task == null -> ProgramStore.remove(context, program.id)
                        else -> task.install(context, program.id) { done, total ->
                            progress.value = done to total
                        }
                    }
                }
                if (program != null) notice = if (remove) Language.text(program.title) + " · " + Language.text("Removed. Your records are safe.")
                    else Language.text(program.title) + " · " + Language.text("Added to the menu.")
            } catch (e: Exception) {
                if (e is CancellationException && task?.cancelled != true) throw e
                if (task?.cancelled == true) {
                    notice = Language.text("Download cancelled.")
                } else {
                    failed = program?.id
                    notice = when {
                        task == null -> Language.text("Could not refresh the list. Try again.")
                        e is ProgramDownload.NoSpace -> Language.text("Not enough space. Free up storage and try again.")
                        e is ProgramDownload.NotConfigured -> Language.text("The download server is not set up for this build.")
                        e is ProgramDownload.NotPublished -> Language.text("This program is currently unavailable.")
                        e is ProgramDownload.WrongFile -> Language.text("File verification failed. Download the program again.")
                        e is SocketTimeoutException -> Language.text("The server took too long to respond. Try again.")
                        e is IOException -> Language.text("Download interrupted. Check your connection and try again.")
                        else -> Language.text("Could not install this program. Try again.")
                    }
                }
                view = withContext(Dispatchers.IO) { runCatching { ProgramStore.inventory(context) }.getOrNull() }
            } finally {
                current = null
                transfer = null
                busy = false
            }
        }
    }

    @Composable fun Require(id: String, content: @Composable () -> Unit) {
        if (installed(id)) content()
        else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator()
            else Button(onClick = { visible = true }) { Text(Language.text("Choose programs")) }
        }
    }

    @Composable private fun TransferStatus(ctx: Context, task: ProgramDownload) {
        val (done, total) = progress.collectAsState().value
        val title = view?.programs?.find { it.id == current }?.title.orEmpty()
        if (total > 0) LinearProgressIndicator(
            progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth()
        ) else LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(when {
                cancelling -> Language.text("Cancelling…")
                total == 0L -> Language.text("Preparing…")
                total == done -> Language.text("Verifying files…")
                else -> Language.text(title) + " · " + Formatter.formatShortFileSize(ctx, done) + Language.text(" of ") +
                    Formatter.formatShortFileSize(ctx, total)
            }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                if (task.cancel()) {
                    cancelling = true
                    worker.launch(Dispatchers.IO) { runCatching { task.closeCancelled() } }
                }
            }, enabled = !cancelling, modifier = Modifier.testTag("cancel_download")) { Text(Language.text("Cancel")) }
        }
    }

    @Composable fun Host(currentRoute: String?) {
        val ctx = LocalContext.current.applicationContext
        var removing by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) { if (view == null) load(ctx) }
        if (!visible) return
        val data = view
        val inUse = currentRoute == null || currentRoute.startsWith("project/") ||
            currentRoute == "digital-plate" || currentRoute.contains("vault", true) ||
            currentRoute.contains("plate", true)
        val confirm = data?.programs?.firstOrNull { it.id == removing }
        if (confirm != null && data != null && !inUse) {
            AlertDialog(onDismissRequest = { removing = null }, title = { Text(Language.text("Remove program?") + " · " + Language.text(confirm.title)) },
                text = { Text(Language.text("Free up ") + Formatter.formatFileSize(ctx, data.reclaimed(confirm.id)) +
                    Language.text(". Your records stay on this phone. You can download the program again.")) },
                confirmButton = { TextButton(onClick = { removing = null; load(ctx, confirm, remove = true) }) { Text(Language.text("Remove")) } },
                dismissButton = { TextButton(onClick = { removing = null }) { Text(Language.text("Cancel")) } })
            return
        }
        AlertDialog(onDismissRequest = { visible = false; removing = null },
            title = { Text(Language.text("My programs")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val task = transfer
                    if (task != null) TransferStatus(ctx, task)
                    else if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        Text(notice ?: Language.text("Select a program to download it and add it to the menu."),
                            color = if (failed != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (inUse) Text(Language.text("Return to the home screen before removing a program."), style = MaterialTheme.typography.bodySmall)
                    }
                    if (data == null && !busy) TextButton(onClick = { load(ctx) }) { Text(Language.text("Retry")) }
                    if (data != null) LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(data.programs, key = { it.id }) { program ->
                            val here = program.id in data.installed
                            val repair = !here && program.id in data.requested
                            val retry = !here && program.id == failed
                            val add = { load(ctx, program) }
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clickable(enabled = !busy && !here, onClick = add).padding(vertical = 6.dp)) {
                                    Text(Language.text(program.title), style = MaterialTheme.typography.titleSmall)
                                    Text(when {
                                        here -> Language.text("Installed")
                                        current == program.id -> Language.text("Downloading…")
                                        else -> (if (repair) Language.text("Update required · ") else "") + Formatter.formatShortFileSize(ctx, data.bytes(program.id))
                                    }, style = MaterialTheme.typography.bodySmall)
                                    if (repair) TextButton(enabled = !busy && !inUse,
                                        onClick = { removing = program.id }) { Text(Language.text("Remove from list")) }
                                }
                                TextButton(enabled = !busy && (!here || !inUse),
                                    modifier = Modifier.testTag("manage_" + program.id),
                                    onClick = { if (here) removing = program.id else add() }) {
                                    Text(when {
                                        here -> Language.text("Remove")
                                        retry -> Language.text("Retry")
                                        repair -> Language.text("Update")
                                        else -> Language.text("Add")
                                    })
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { visible = false; removing = null }) { Text(Language.text("Done")) } })
    }
}
