package mcc.app.programs

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import mcc.app.BuildConfig
import org.json.JSONObject

/** Only UI copy is localized. User data, routes, commands and storage keys are never translated. */
internal object Language {
    private const val DEFAULT = "en"
    private const val OPTION = "ru"
    private val translation = Piece("ui-ru-92d826fda9139e5e.zip", 16951L, "92d826fda9139e5eaec4b94234978a055beee7dc67350c4baf93eae9332121e8", setOf("strings.json"))
    private data class Labels(val code: String = DEFAULT,
                              val titles: Map<String, String> = emptyMap(),
                              val resources: Map<String, String> = emptyMap(),
                              val forms: Map<String, String> = emptyMap())

    private var labels by mutableStateOf(Labels())
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Any()

    val code get() = labels.code
    fun text(english: String) = labels.titles[english] ?: english

    fun resource(ctx: Context, id: Int, vararg args: Any): String {
        val defaults = ctx.getString(id)
        val pattern = if (labels.code == DEFAULT) defaults
            else labels.resources[ctx.resources.getResourceEntryName(id)] ?: defaults
        if (args.isEmpty()) return pattern
        return runCatching { String.format(java.util.Locale.forLanguageTag(labels.code), pattern, *args) }
            .getOrElse { ctx.getString(id, *args) }
    }

    // Only catalog labels are translated. Never modify arguments, ids, field values or saved records.
    fun catalog(input: InputStream): InputStream {
        val current = labels
        val dictionary = current.forms
        if (dictionary.isEmpty()) return input
        val data = JSONObject(input.bufferedReader().use { it.readText() })
        fun translate(item: JSONObject, field: String) {
            val value = item.opt(field) as? String ?: return
            dictionary[value]?.let { item.put(field, it) }
        }
        val ui = JSONObject()
        dictionary.forEach { (key, value) ->
            if (key.startsWith("project.ui/")) ui.put(key.removePrefix("project.ui/"), value)
        }
        for (key in data.keys()) {
            val program = data.getJSONObject(key)
            if (ui.length() > 0) {
                program.put("uiText", ui)
                program.put("uiLanguage", current.code)
            }
            translate(program, "title")
            val actions = program.getJSONArray("actions")
            for (i in 0 until actions.length()) {
                val action = actions.getJSONObject(i)
                translate(action, "title")
                val fields = action.optJSONArray("fields") ?: continue
                for (j in 0 until fields.length()) {
                    val field = fields.getJSONObject(j)
                    for (name in listOf("label", "placeholder", "hint")) translate(field, name)
                }
            }
        }
        return data.toString().byteInputStream()
    }

    private fun directory(ctx: Context) = File(ctx.noBackupFilesDir, "languages-v1")
    private fun stored(ctx: Context) = AtomicFile(File(directory(ctx), translation.file))
    private fun preferences(ctx: Context) = ctx.getSharedPreferences("pmc-language", Context.MODE_PRIVATE)

    private fun read(input: InputStream, limit: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0 || bytes.size() + n > limit) throw IOException("Invalid language file")
            bytes.write(buf, 0, n)
        }
        return bytes.toByteArray()
    }

    internal fun decode(bytes: ByteArray, piece: Piece): Triple<Map<String, String>, Map<String, String>, Map<String, String>> {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        if (bytes.size.toLong() != piece.size || sha != piece.sha) throw ProgramDownload.WrongFile()
        val data = ZipInputStream(bytes.inputStream()).use { zip ->
            check(zip.nextEntry?.name == "strings.json")
            val body = read(zip, 1024 * 1024)
            check(zip.nextEntry == null)
            JSONObject(String(body, Charsets.UTF_8))
        }
        check(data.getInt("schema") == 1 && data.getString("language") == OPTION)
        fun table(key: String): Map<String, String> {
            val entries = data.getJSONObject(key)
            return entries.keys().asSequence().associateWith { entries.getString(it) }
        }
        val titles = table("titles")
        check(!titles["Language"].isNullOrBlank())
        return Triple(titles, table("resources"), table("forms"))
    }

    private fun parse(bytes: ByteArray): Labels {
        val (titles, resources, forms) = decode(bytes, translation)
        return Labels(OPTION, titles, resources, forms)
    }

    private fun cached(ctx: Context): Labels? = runCatching {
        stored(ctx).openRead().use { parse(read(it, translation.size.toInt())) }
    }.getOrNull()

    fun restore(ctx: Context) = synchronized(lock) {
        labels = if (preferences(ctx).getString("locale", DEFAULT) == OPTION)
            cached(ctx) ?: Labels() else Labels()
    }

    fun select(ctx: Context, locale: String, source: (Piece) -> InputStream = {
        ProgramDownload(BuildConfig.PMC_LANGUAGES_URL).open(it)
    }) = synchronized(lock) {
        require(locale == DEFAULT || locale == OPTION)
        val next = if (locale == DEFAULT) Labels() else cached(ctx) ?: run {
            val bytes = source(translation).use { read(it, translation.size.toInt()) }
            val decoded = parse(bytes)
            val folder = directory(ctx)
            check(folder.isDirectory || folder.mkdirs())
            val archive = stored(ctx)
            val writer = archive.startWrite()
            try { writer.write(bytes); archive.finishWrite(writer) }
            catch (e: Throwable) { archive.failWrite(writer); throw e }
            check(cached(ctx) == decoded)
            decoded
        }
        check(preferences(ctx).edit().putString("locale", locale).commit())
        labels = next
    }

    private fun choose(ctx: Context, key: String, localPack: Uri? = null) {
        if (busy) return
        error = null
        if (key == code) return
        busy = true
        worker.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (localPack == null) select(ctx, key)
                    else select(ctx, key) {
                        require(localPack.scheme == "content")
                        requireNotNull(ctx.contentResolver.openInputStream(localPack))
                    }
                }
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                error = if (localPack != null) "Could not import the language pack. Check the file and try again."
                    else if (e is ProgramDownload.NotConfigured) "This edition has no language server configured."
                    else "Could not switch languages. Check your connection and try again."
            } finally { busy = false }
        }
    }

    @Composable fun Picker() {
        val app = LocalContext.current.applicationContext
        val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) choose(app, OPTION, uri)
        }
        val offlineOnly = BuildConfig.PMC_LANGUAGES_URL.isBlank()
        val importRequired = offlineOnly && code == DEFAULT && (error != null || !stored(app).baseFile.isFile)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text("Language"), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((key, title) in listOf(DEFAULT to "English", OPTION to "Russian")) {
                    if (key == OPTION && importRequired) {
                        OutlinedButton(
                            onClick = { importer.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                            enabled = !busy
                        ) { Text("Import language pack") }
                        continue
                    }
                    FilterChip(selected = code == key, onClick = { choose(app, key) },
                        label = { Text(if (key == DEFAULT) title else text(title)) },
                        enabled = !busy, modifier = Modifier.testTag("language_" + key))
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(text(it), color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
internal fun stringResource(id: Int, vararg formatArgs: Any): String =
    Language.resource(LocalContext.current, id, *formatArgs)
