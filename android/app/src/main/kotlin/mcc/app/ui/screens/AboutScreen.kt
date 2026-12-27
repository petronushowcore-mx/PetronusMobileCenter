package mcc.app.ui.screens

import androidx.compose.ui.res.stringResource
import mcc.app.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import mcc.app.BuildConfig

/** FileExplorer attribution and the license for the original source. */
object Licenses {
    const val FILEEXPLORER_URL = "https://github.com/SysAdminDoc/FileExplorer"
    const val FILEEXPLORER_LINE = "File manager based on FileExplorer by SysAdminDoc, https://github.com/SysAdminDoc/FileExplorer, MIT license"
    /** The original license is also included in fm/LICENSE-FileExplorer-MIT.txt. */
    val FILEEXPLORER_MIT = """MIT License

Copyright (c) 2025 SysAdminDoc

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
""".trimEnd('\n')
}

@Composable
fun AboutScreen() {
    val ctx = LocalContext.current
    var full by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.app_role), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.app_formal_name), style = MaterialTheme.typography.bodySmall)
        SectionCard("Licenses") {
            Text(Licenses.FILEEXPLORER_LINE, style = MaterialTheme.typography.bodyMedium)
            Text("PetronusOperationalCentre changes are licensed under PolyForm Noncommercial 1.0.0. " +
                "FileExplorer provides file operations (copy, move and undo history), Trash, batch renaming, file type models and icons. " +
                "PetronusOperationalCentre uses .MCC-Trash with adjustable retention (default ${mcc.core.v080.TrashPeriod.label(mcc.core.v080.TrashPeriod.DEFAULT)}). Remove expired items from Settings → Trash cleanup → Clear expired items. This version does not require Hilt. The Files screen and Termux integration via SAF are specific to PetronusOperationalCentre.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                val ok = runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Licenses.FILEEXPLORER_URL))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
                note = if (ok) "Opening project page" else "No browser · ${Licenses.FILEEXPLORER_URL}"
            }) { Text(stringResource(R.string.ui_110)) }
            note?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            OutlinedButton(onClick = { full = !full }) { Text(if (full) "Hide license text" else "Show MIT license") }
            if (full) SelectionContainer { Text(Licenses.FILEEXPLORER_MIT, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
}
