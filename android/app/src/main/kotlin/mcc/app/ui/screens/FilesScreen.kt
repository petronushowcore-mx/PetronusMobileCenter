package mcc.app.ui.screens

import androidx.compose.runtime.saveable.rememberSaveable
import mcc.app.programs.stringResource
import mcc.app.R
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.files.FmEnv
import mcc.app.files.SafOps
import mcc.fm.FileOps
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Two panels share mcc.fm.FileOps, based on FileExplorer (MIT). Petronus Mobile Center changes use PolyForm Noncommercial 1.0.0.
 * Delete sends files to Trash for the configured retention period. The active panel is the source for copy and move,
 * and the other panel is the destination. Wide screens place the panels side by side.
 */
sealed interface Loc {
    data class Local(val path: String) : Loc
    data class Saf(val tree: Uri, val docId: String) : Loc
}

private data class Entry(val key: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long, val doc: SafOps.Doc?)

private class Panel(start: Loc) {
    var loc by mutableStateOf(start)
    var sel by mutableStateOf(setOf<String>())
    var entries by mutableStateOf<List<Entry>>(emptyList())
    fun go(l: Loc) { loc = l; sel = emptySet() }
}

private enum class Op(val ru: String, val done: String) { COPY("Copying", "Copied"), MOVE("Moving", "Moved") }

@Composable
fun FilesScreen() {
    val ctx = LocalContext.current
    val appName = stringResource(R.string.app_name)
    val scope = rememberCoroutineScope()
    val ops = remember { FmEnv.ops(ctx) }
    val panels = remember { listOf(Panel(Loc.Local(FmEnv.downloads())), Panel(Loc.Local(FmEnv.storageRoot()))) }
    var active by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    var showHidden by rememberSaveable { mutableStateOf(false) }
    var trashMode by rememberSaveable { mutableStateOf(false) }
    var allFiles by remember { mutableStateOf(FmEnv.allFiles(ctx)) }
    var conflictAsk by remember { mutableStateOf<Pair<Op, List<String>>?>(null) }
    var running by remember { mutableStateOf<Pair<String, FileOps.CancelToken>?>(null) }
    var renameAsk by remember { mutableStateOf<Entry?>(null) }
    var mkdirAsk by remember { mutableStateOf(false) }
    var trashAsk by remember { mutableStateOf(false) }
    var installAsk by remember { mutableStateOf<String?>(null) }
    var termuxHelp by remember { mutableStateOf(false) }
    var pickFor by rememberSaveable { mutableStateOf("saf") }

    // Recheck file access and installation permissions after returning from settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) { allFiles = FmEnv.allFiles(ctx); tick++ } }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) { note = "No folder selected."; return@rememberLauncherForActivityResult }
        val termux = FmEnv.isTermuxTree(uri)
        val key = if (pickFor == "termux" && termux) "termux" else "saf"
        val kept = FmEnv.saveTree(ctx, key, uri)
        panels[active].go(Loc.Saf(uri, SafOps.rootDocId(uri)))
        note = when {
            pickFor == "termux" && !termux -> "Selected a regular folder through SAF instead of Termux."
            termux -> "Opened Termux" + (if (kept) " (access saved)." else ", but the system could not save access. Select it again next time.")
            else -> "Folder opened through SAF" + (if (kept) " (access saved)." else ".")
        }
    }

    fun title(l: Loc): String = when (l) {
        is Loc.Local -> l.path.removePrefix(FmEnv.storageRoot()).ifEmpty { "/" }.let { if (l.path.startsWith(FmEnv.storageRoot())) "Storage$it" else l.path }
        is Loc.Saf -> (if (FmEnv.isTermuxTree(l.tree)) "Termux: " else "SAF: ") + l.docId.substringAfterLast(':').removePrefix(FmEnv.TERMUX_HOME).ifEmpty { "~" }
    }

    fun parentOf(l: Loc): Loc? = when (l) {
        is Loc.Local -> if (l.path in FmEnv.volumeRoots(ctx) || l.path == "/") null else File(l.path).parent?.let { Loc.Local(it) }
        is Loc.Saf -> if (l.docId == SafOps.rootDocId(l.tree)) null else Loc.Saf(l.tree, l.docId.substringBeforeLast('/', SafOps.rootDocId(l.tree)))
    }

    fun refresh() { tick++; panels.forEach { it.sel = emptySet() } }

    fun open(p: Panel, e: Entry) {
        if (e.isDir) { p.go(when (val l = p.loc) { is Loc.Local -> Loc.Local(e.key); is Loc.Saf -> Loc.Saf(l.tree, e.key) }); return }
        val uri = when (val l = p.loc) {
            is Loc.Local -> runCatching { FmEnv.shareUri(ctx, File(e.key)) }.getOrElse { note = "Cannot share this file with another app · ${it.message}"; return }
            is Loc.Saf -> SafOps.docUri(l.tree, e.key)
        }
        when (val r = FmEnv.open(ctx, uri, e.name)) {
            is FmEnv.OpenResult.Started -> note = r.what
            is FmEnv.OpenResult.Failed -> note = r.why
            FmEnv.OpenResult.NeedInstallPermission -> { installAsk = e.name; note = "To install “${e.name}”, allow $appName to install apps." }
        }
    }

    val src = panels[active]; val dst = panels[1 - active]

    fun runTransfer(op: Op, conflict: FileOps.Conflict) {
        val token = FileOps.CancelToken()
        val keys = src.sel.toList()
        running = "${op.ru} · ${keys.size} items" to token
        scope.launch {
            val s = src.loc; val d = dst.loc
            val out = when {
                s is Loc.Local && d is Loc.Local -> if (op == Op.COPY) ops.copy(keys, d.path, conflict, token) { p -> running = "${op.ru}: ${p.name}" to token }
                    else ops.move(keys, d.path, conflict, token) { p -> running = "${op.ru}: ${p.name}" to token }
                s is Loc.Saf && d is Loc.Local -> withContext(Dispatchers.IO) {
                    SafOps.copyToLocal(ctx, s.tree, src.entries.filter { it.key in keys }.mapNotNull { it.doc }, File(d.path), conflict, token, ops) }
                s is Loc.Local && d is Loc.Saf -> withContext(Dispatchers.IO) {
                    SafOps.copyFromLocal(ctx, d.tree, d.docId, keys.map(::File), conflict, token) }
                else -> FileOps.Outcome(error = "cannot copy between two SAF folders")
            }
            running = null
            note = out.ru(op.done)
            // Leave journals with damaged or missing manifests untouched. Open the destination in the other panel.
            val stuck = out.conflicts.firstNotNullOfOrNull { c -> c.substringAfter("data left in ", "").takeIf { it.isNotEmpty() } }
            if (stuck != null) { dst.go(Loc.Local(File(stuck).parent ?: stuck)); note = note + " Opened folder · " + (File(stuck).parent ?: stuck) }
            refresh()
        }
    }

    fun startTransfer(op: Op) {
        val s = src.loc; val d = dst.loc
        if (src.sel.isEmpty()) { note = "Select files first."; return }
        if (s == d) { note = "Both panels show the same folder. Choose a destination in the other panel to ${if (op == Op.COPY) "copy" else "move"}."; return }
        if (op == Op.MOVE && (s is Loc.Saf || d is Loc.Saf)) { note = "Cannot move files to or from SAF folders because they have no $appName trash. Use Copy."; return }
        if (s is Loc.Saf && d is Loc.Saf) { note = "Cannot copy between two SAF folders. Open phone storage in one panel."; return }
        // clashes: for phone memory ask the disk itself (the panel list may be a moment old); for SAF the listed names
        val clash = if (d is Loc.Local && s is Loc.Local) ops.conflicts(src.sel.toList(), d.path)
            else src.entries.filter { it.key in src.sel }.map { it.name }.let { names -> val have = dst.entries.map { it.name }.toSet(); names.filter { it in have } }
        if (clash.isNotEmpty()) conflictAsk = op to clash else runTransfer(op, FileOps.Conflict.SKIP)
    }

    Column(Modifier.fillMaxSize()) {
        // ---- quick places --------------------------------------------------------------------------------------
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { trashMode = false; src.go(Loc.Local(FmEnv.downloads())); note = "Downloads" }) { Text(stringResource(R.string.ui_56)) }
            OutlinedButton(onClick = { trashMode = false; src.go(Loc.Local(FmEnv.storageRoot())); note = "Internal storage" }) { Text(stringResource(R.string.ui_57)) }
            OutlinedButton(onClick = {
                trashMode = false
                val saved = FmEnv.savedTree(ctx, "termux")
                when {
                    saved != null -> { src.go(Loc.Saf(saved, SafOps.rootDocId(saved))); note = "Termux (saved access)" }
                    !FmEnv.termuxInstalled(ctx) -> { termuxHelp = true; note = "Termux is not installed on this phone." }
                    else -> { pickFor = "termux"; note = "Select Termux and tap Use this folder."
                        runCatching { picker.launch(FmEnv.termuxInitialUri()) }.onFailure { termuxHelp = true; note = "Could not open folder picker · ${it.message}" } }
                }
            }) { Text(stringResource(R.string.ui_58)) }
            OutlinedButton(onClick = { trashMode = false; pickFor = "saf"; note = "Opening the system folder picker (SAF)."
                runCatching { picker.launch(null) }.onFailure { note = "Could not open folder picker · ${it.message}" } }) { Text(stringResource(R.string.ui_59)) }
            OutlinedButton(onClick = { trashMode = !trashMode; note = if (trashMode) "$appName file trash" else "Panels" }) { Text(if (trashMode) "Back to panels" else "File trash") }
            TextButton(onClick = { termuxHelp = !termuxHelp }) { Text(if (termuxHelp) "Hide tip" else "Connect Termux") }
        }
        if (!allFiles) Surface(Modifier.fillMaxWidth().padding(horizontal = 8.dp), tonalElevation = 2.dp, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(mcc.app.programs.Language.text("All files access required"), style = MaterialTheme.typography.titleSmall)
                Text("Without it, $appName sees only some files on the phone. Enable access in system settings for $appName " +
                    "or use the system picker (SAF) to open one folder.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val ok = FmEnv.start(ctx, FmEnv.allFilesIntent(ctx), FmEnv.allFilesFallbackIntent())
                        note = if (ok) "In settings, enable All files access for $appName and return." else "Could not open settings. Open a folder through SAF."
                    }) { Text(stringResource(R.string.ui_60)) }
                    OutlinedButton(onClick = { pickFor = "saf"; note = "Opening the system folder picker (SAF)."
                        runCatching { picker.launch(null) }.onFailure { note = "Could not open folder picker · ${it.message}" } }) { Text(stringResource(R.string.ui_61)) }
                }
            }
        }
        if (termuxHelp) Surface(Modifier.fillMaxWidth().padding(8.dp), tonalElevation = 1.dp, shape = MaterialTheme.shapes.medium) {
            Text("To access Termux through SAF, install Termux from F-Droid or GitHub. Open the picker’s left menu, " +
                "select Termux and tap Use this folder to save access. If Termux is missing, run " +
                "termux-setup-storage in Termux and put files in ~/storage/downloads to see them in Downloads.",
                Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
        }
        note?.let { Text(it, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis) }

        if (trashMode) { TrashList(ops, tick) { msg -> note = msg; refresh() }; return@Column }

        // ---- the two panels --------------------------------------------------------------------------------------
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 600.dp
            @Composable fun panel(i: Int, m: Modifier) = PanelView(panels[i], i == active, showHidden, tick, ops, ::title, ::parentOf, m,
                onActivate = { val was = active == i; active = i
                    note = (if (was) "Already active · " else "Active · ") + "${if (i == 0) (if (wide) "left" else "top") else (if (wide) "right" else "bottom")} panel. Copy and other actions use its selection." },
                onFocus = { if (active != i) { active = i
                    note = "Active · ${if (i == 0) (if (wide) "left" else "top") else (if (wide) "right" else "bottom")} panel" } },
                onOpen = { e -> active = i; open(panels[i], e) })
            if (wide) Row(Modifier.fillMaxSize()) { panel(0, Modifier.weight(1f)); panel(1, Modifier.weight(1f)) }
            else Column(Modifier.fillMaxSize()) { panel(0, Modifier.weight(1f)); panel(1, Modifier.weight(1f)) }
        }

        // ---- toolbar (Total Commander style) --------------------------------------------------------------------
        HorizontalDivider()
        val n = src.sel.size
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Tool(Icons.Filled.ContentCopy, "Copy", n > 0, Modifier.weight(1f)) { startTransfer(Op.COPY) }
            Tool(Icons.Filled.ContentCut, "Reschedule", n > 0, Modifier.weight(1f)) { startTransfer(Op.MOVE) }
            Tool(Icons.Filled.DriveFileRenameOutline, "Name", n == 1, Modifier.weight(1f)) { renameAsk = src.entries.firstOrNull { it.key in src.sel } }
            Tool(Icons.Filled.CreateNewFolder, "Folder", true, Modifier.weight(1f)) { mkdirAsk = true }
            Tool(Icons.Filled.DeleteOutline, "Move to trash", n > 0, Modifier.weight(1f)) {
                if (src.loc is Loc.Saf) note = "Cannot delete files from SAF folders. They have no $appName trash, and this app does not permanently delete files here." else trashAsk = true
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (n > 0) "Selected · $n" else "Check files to send them to the other panel.", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
            TextButton(onClick = { showHidden = !showHidden; note = if (showHidden) "Showing hidden files" else "Hidden files concealed" }) {
                Text(if (showHidden) "Hide hidden files" else "Show hidden files") }
        }
    }

    // ---- dialogs ------------------------------------------------------------------------------------------------
    conflictAsk?.let { (op, names) ->
        val toSaf = dst.loc is Loc.Saf
        AlertDialog(
            onDismissRequest = { conflictAsk = null },
            title = { Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.ui_62), Modifier.weight(1f)); HelpDot("files.conflict") } },
            text = { Text("Already in the destination folder · " + names.take(5).joinToString(", ") + (if (names.size > 5) " and ${names.size - 5} more" else "") +
                ".\nReplace moves old files to $appName file trash for ${mcc.core.v080.TrashPeriod.label()} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT})." + (if (toSaf) "\nSAF folders have no trash, so replacement is unavailable." else "")) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { conflictAsk = null; runTransfer(op, FileOps.Conflict.SKIP) }) { Text(stringResource(R.string.ui_63)) }
                    TextButton(onClick = { conflictAsk = null; runTransfer(op, FileOps.Conflict.KEEP_BOTH) }) { Text(stringResource(R.string.ui_64)) }
                    if (!toSaf) TextButton(onClick = { conflictAsk = null; runTransfer(op, FileOps.Conflict.REPLACE) }) { Text(stringResource(R.string.ui_65)) }
                    TextButton(onClick = { conflictAsk = null; note = "${op.ru} canceled." }) { Text(stringResource(R.string.ui_66)) }
                }
            },
        )
    }
    running?.let { (what, token) ->
        AlertDialog(
            onDismissRequest = {},
            title = { Row(verticalAlignment = Alignment.CenterVertically) { Text(stringResource(R.string.ui_67), Modifier.weight(1f)); HelpDot("files.progress") } },
            text = { Column { Text(what, maxLines = 2); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) } },
            confirmButton = { TextButton(enabled = !token.cancelled, onClick = { token.cancel(); running = "Canceling after the current file…" to token }) { Text(stringResource(R.string.ui_68)) } },
        )
    }
    renameAsk?.let { e ->
        TextInputDialog("New name", "Name", initial = e.name, confirm = "Rename", singleLine = true,
            hint = "$appName will leave any existing file with the same name intact.",
            onConfirm = { v -> scope.launch {
                val r = when (val l = src.loc) { is Loc.Local -> ops.rename(e.key, v).map { }; is Loc.Saf -> withContext(Dispatchers.IO) { SafOps.rename(ctx, l.tree, e.key, v) } }
                note = r.fold({ "Renamed “${e.name}” to “$v”" }, { "Could not rename · ${it.message}" }); refresh() } },
            onDismiss = { renameAsk = null }, help = "files.rename")
    }
    if (mkdirAsk) TextInputDialog("New folder", "Folder name", confirm = "Create", singleLine = true, hint = "In " + title(src.loc),
        onConfirm = { v -> scope.launch {
            val r = when (val l = src.loc) { is Loc.Local -> ops.mkdir(l.path, v).map { }; is Loc.Saf -> withContext(Dispatchers.IO) { SafOps.mkdir(ctx, l.tree, l.docId, v) } }
            note = r.fold({ "Created folder “$v”" }, { "Could not create folder · ${it.message}" }); refresh() } },
        onDismiss = { mkdirAsk = false }, help = "files.mkdir")
    if (trashAsk) ConfirmDialog("Move to $appName trash",
        "Move ${src.sel.size} items to $appName file trash. Use File trash to restore them and see the expiry date after ${mcc.core.v080.TrashPeriod.label()} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). In Settings → Trash cleanup, tap Clear expired items to remove old files. Only MCC server trash (~/mcc/trash) clears automatically at server startup (default ${mcc.core.v080.TrashPeriod.DEFAULT}, configurable from ${mcc.core.v080.TrashPeriod.MIN} to ${mcc.core.v080.TrashPeriod.MAX}).",
        "Move to trash",
        onConfirm = { val keys = src.sel.toList(); scope.launch {
            note = ops.toTrash(keys).fold({ "Moved $it items to trash. Restore them from File trash." }, { "Failed · ${it.message}" }); refresh() } },
        onDismiss = { trashAsk = false }, help = "files.to_trash")
    installAsk?.let { name ->
        ConfirmDialog("Allow installs from $appName",
            "To install “$name”, enable Install unknown apps for $appName in settings, return and tap the file again.",
            "Open settings",
            onConfirm = { note = if (FmEnv.start(ctx, FmEnv.unknownSourcesIntent(ctx))) "Opened Install unknown apps settings." else "Could not open settings." },
            onDismiss = { installAsk = null }, help = "files.install")
    }
}

@Composable
private fun Tool(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.38f).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = 0.sp), maxLines = 1, softWrap = false)
    }
}

/** long paths: keep the end (the folder you are in) */
private fun tail(s: String, n: Int = 44) = if (s.length <= n) s else "..." + s.takeLast(n - 3)

private val dateFmt = SimpleDateFormat("dd.MM.yy HH:mm", Locale.ROOT)

@Composable
private fun PanelView(p: Panel, active: Boolean, showHidden: Boolean, tick: Int, ops: FileOps, title: (Loc) -> String, parentOf: (Loc) -> Loc?,
                      modifier: Modifier, onActivate: () -> Unit, onFocus: () -> Unit, onOpen: (Entry) -> Unit) {
    val ctx = LocalContext.current
    val listing by produceState<List<Entry>?>(null, p.loc, tick, showHidden) {
        value = withContext(Dispatchers.IO) {
            when (val l = p.loc) {
                is Loc.Local -> File(l.path).takeIf { it.canRead() && it.list() != null }?.let {
                    ops.list(l.path, showHidden).map { f -> Entry(f.path, f.name, f.isDirectory, if (f.isFile) f.length() else 0, f.lastModified(), null) } }
                is Loc.Saf -> SafOps.list(ctx, l.tree, l.docId)?.filter { showHidden || !it.name.startsWith(".") }
                    ?.map { d -> Entry(d.docId, d.name, d.isDir, d.size, d.modified, d) }
            }
        }
    }
    androidx.compose.runtime.SideEffect { p.entries = listing.orEmpty() }
    // Use a rectangular panel. The pill shape clips the title on tall panels.
    Surface(modifier.padding(4.dp), shape = FilesPanelShape,
        border = BorderStroke(if (active) 2.dp else 1.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) {
        Column {
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Activate panel", onClick = onActivate).padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tail(title(p.loc)), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(if (active) "source (active)" else "destination", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                val up = parentOf(p.loc)
                IconButton(enabled = up != null, onClick = { onFocus(); up?.let(p::go) }) { Icon(Icons.Filled.ArrowUpward, "Up") }
            }
            HorizontalDivider()
            when {
                listing == null && p.loc is Loc.Local && !File((p.loc as Loc.Local).path).canRead() ->
                    Text(mcc.app.programs.Language.text("Cannot access this folder. Enable All files access or open it through SAF."), Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
                listing == null -> Text(mcc.app.programs.Language.text("Reading…"), Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
                listing!!.isEmpty() -> Text(mcc.app.programs.Language.text("Empty"), Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(listing!!, key = { it.key }) { e ->
                        val checked = e.key in p.sel
                        Row(Modifier.fillMaxWidth().height(40.dp).clickable(onClickLabel = if (e.isDir) "Open folder" else "Open file") { onOpen(e) },
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, { onFocus(); p.sel = if (checked) p.sel - e.key else p.sel + e.key },
                                Modifier.size(36.dp).semantics { contentDescription = "Select ${e.name}" })
                            Icon(when { e.isDir -> Icons.Filled.Folder; FmEnv.isApk(e.name) -> Icons.Filled.Android; else -> Icons.Filled.InsertDriveFile }, null,
                                Modifier.size(18.dp), tint = if (e.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                            Text(e.name, Modifier.weight(1f).padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            Text((if (e.isDir) "" else FmEnv.size(e.size) + "  ") + (if (e.modified > 0) dateFmt.format(Date(e.modified)) else ""),
                                Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrashList(ops: FileOps, tick: Int, onMsg: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var local by remember { mutableIntStateOf(0) }
    val items by produceState<List<com.explorer.fileexplorer.core.data.TrashItem>?>(null, tick, local) { value = ops.trashItems() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${stringResource(R.string.app_name)} file trash", style = MaterialTheme.typography.titleMedium)
        Text("Deleted files stay in .MCC-Trash at the storage root for ${mcc.core.v080.TrashPeriod.label()} (configurable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). Files return to their original location. If the name is taken, " +
            "the app adds “(restored N)”. In Settings → Trash cleanup, tap Clear expired items to remove old files. Only MCC server trash (~/mcc/trash) clears automatically at server startup (default ${mcc.core.v080.TrashPeriod.DEFAULT}, configurable from ${mcc.core.v080.TrashPeriod.MIN} to ${mcc.core.v080.TrashPeriod.MAX}).", style = MaterialTheme.typography.bodySmall)
        val list = items
        when {
            list == null -> Text(stringResource(R.string.ui_69))
            list.isEmpty() -> Text(stringResource(R.string.ui_1))
            else -> list.forEach { t ->
                val until = FileOps.keptUntil(t)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(tail(t.originalPath), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("deleted ${dateFmt.format(Date(t.deletedAt))}, " + (if (until < System.currentTimeMillis()) "expired after ${mcc.core.v080.TrashPeriod.label()} (no automatic deletion)"
                            else "kept until ${dateFmt.format(Date(until))}"), style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(onClick = { mcc.app.ui.RestoreGate.request("file") { scope.launch {
                        onMsg(ops.restore(listOf(t.id)).fold({ "Restored “${t.name}”" }, { "Could not restore · ${it.message}" })); local++ } } }) { Text(stringResource(R.string.ui_70)) }
                }
            }
        }
    }
}

/** Use small corner radii for rectangular Files panels. */
val FilesPanelShape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp)
