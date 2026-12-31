package mcc.app.ui.screens

import mcc.app.programs.stringResource
import mcc.app.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import mcc.app.BuildConfig
import mcc.app.LocalApp
import mcc.app.ui.components.RingsLogo
import mcc.core.mcc.Lists
import mcc.core.mcc.RuText
import java.io.File

/** “Storage” shows the text of deleted records. While one of them is an idea (or of an unknown kind) the screen
 *  is FLAG_SECURE, as the idea screens; the app's own trash ([local]) holds ideas only. Before, this rested on the
 *  bridge (0.7.2+) blanking the idea text. */
fun storageShowsIdeas(local: List<mcc.core.mcc.CaptureItem>, trash: List<mcc.core.mcc.CaptureItem>): Boolean =
    local.isNotEmpty() || trash.any { it.kind.isIdeaLike }

/** Show local trash, restoration controls and app file usage. */
@Composable
fun StorageScreen() {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val items by app.repo.items.collectAsState()
    val tick by app.capture.marksTick.collectAsState()
    LaunchedEffect(Unit) { app.repo.refreshItems() }
    val trash = Lists.trash(items.value?.items.orEmpty())
    val local = remember(items, tick) { app.capture.localTrash(items.value?.items.orEmpty()) }
    if (storageShowsIdeas(local.map { it.first }, trash)) mcc.app.ui.SecureScreen()   // a deleted idea's text is on screen
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ListHeader("Storage")
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionCard("Trash (${trash.size + local.size})") {
                Text("Deleted items stay for ${mcc.core.v080.TrashPeriod.label()}, until the date shown below. Set this in Settings → Modes → Trash retention (default ${mcc.core.v080.TrashPeriod.DEFAULT}). Tap Clear expired items in Settings → Trash cleanup to remove them. MCC server trash (~/mcc/trash) uses the same period (default ${mcc.core.v080.TrashPeriod.DEFAULT}, range ${mcc.core.v080.TrashPeriod.MIN} to ${mcc.core.v080.TrashPeriod.MAX}) and removes expired items at startup. Bridge 0.4 retains items for 30 days.", style = MaterialTheme.typography.bodySmall)
                if (trash.isEmpty() && local.isEmpty()) Text(stringResource(R.string.ui_1))
                local.forEach { (t, until) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(RuText.clean(t.summary ?: t.text), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                            Text("until ${(until ?: "?").take(10)} · ${t.kind.ru} · in app", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(onClick = { mcc.app.ui.RestoreGate.request(RuText.clean(t.summary ?: t.text).take(40)) { app.capture.restore(t) } }) { Text(stringResource(R.string.ui_2)) }
                    }
                }
                trash.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(RuText.clean(t.summary ?: t.text), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                            Text("until ${(t.trashUntil ?: "?").take(10)} · ${t.kind.ru}", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(onClick = { mcc.app.ui.RestoreGate.request(RuText.clean(t.summary ?: t.text).take(40)) { app.capture.restore(t) } }) { Text(stringResource(R.string.ui_2)) }
                    }
                }
            }
            SectionCard("App files") {
                fun info(name: String): String {
                    val d = File(ctx.filesDir, name)
                    val files = d.listFiles()?.filter { it.isFile }.orEmpty()
                    return "$name · ${files.size} files, ${files.sumOf { it.length() } / 1024} KB"
                }
                Text(info("ideas"), style = MaterialTheme.typography.bodySmall)
                Text(info("task_events"), style = MaterialTheme.typography.bodySmall)
                Text(mcc.app.programs.Language.text("Ideas, quadrants and task events are append-only and stay on this phone. Nothing is sent."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Profile: who the app is for and what it is allowed to do. */
@Composable
fun ProfileScreen(nav: androidx.navigation.NavHostController? = null) {
    val app = LocalApp.current
    val doctor by app.repo.doctor.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RingsLogo(Modifier.size(56.dp))
            Column(Modifier.padding(start = 12.dp)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
                Text("app ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
            }
        }
        SectionCard("Permissions") {
            Text(mcc.app.programs.Language.text("Only the user writes and confirms tasks (authority=user)."), style = MaterialTheme.typography.bodyMedium)
            Text(mcc.app.programs.Language.text("The app does not create its own keys, signatures, transport or completion records, or push automatically."),
                style = MaterialTheme.typography.bodySmall)
        }
        SectionCard("Petronus Mobile Center bridge") {
            val d = doctor.value
            Text(if (d == null) "no data (Settings → Check)" else "bridge · ${app.settings.bridgeCmds.size} commands",
                style = MaterialTheme.typography.bodySmall)
            // Profile links directly to the phone check and mode tabs.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { nav?.let { openRoute(it, "settings#main") } }, enabled = nav != null) { Text(mcc.app.programs.Language.text("Phone check")) }
                OutlinedButton(onClick = { nav?.let { openRoute(it, "settings#modes") } }, enabled = nav != null) { Text(mcc.app.programs.Language.text("Modes")) }
            }
        }
        SectionCard("About and licenses") {
            Text(mcc.app.programs.Language.text("The file manager uses FileExplorer by SysAdminDoc (MIT). Petronus Mobile Center changes are licensed under PolyForm Noncommercial 1.0.0."), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { nav?.let { openRoute(it, "help#about") } }, enabled = nav != null) { Text(stringResource(R.string.ui_3)) }
        }
    }
}
