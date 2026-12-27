package mcc.core.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Validate imported themes with [ThemeFiles.parse] and save a private copy under [dir]. Leave the source
 * unchanged.
 */
class ThemeShelf(private val dir: File) {
    sealed class Added {
        /** [replaced]: a theme with this id stood here before, and the new file took its place */
        data class Ok(val theme: ThemeSpec, val replaced: Boolean) : Added()
        data class Refused(val reason: String) : Added()
    }

    private fun file(id: String) = File(dir, "$id.json")

    /** the themes on the shelf, by name; a file that does not pass the check (or is not named by its id) is left out */
    fun list(): List<ThemeSpec> = (dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray())
        .filter { it.length() <= ThemeFiles.MAX_BYTES }
        .mapNotNull { f -> (ThemeFiles.parse(runCatching { f.readText() }.getOrDefault("")) as? ThemeParse.Ok)?.theme
            ?.takeIf { it.id == f.nameWithoutExtension && it.id !in ThemeFiles.BUILTIN_IDS } }
        .sortedBy { it.name.lowercase() }

    /** the bytes of the file the user opened: checked, then kept. A theme with the same id is replaced by the new file. */
    fun add(bytes: ByteArray): Added {
        val theme = when (val r = ThemeFiles.parse(bytes.toString(Charsets.UTF_8))) {
            is ThemeParse.Ok -> r.theme
            is ThemeParse.Bad -> return Added.Refused(r.reason)
        }
        if (theme.id in ThemeFiles.BUILTIN_IDS) return Added.Refused("Built-in theme “${theme.id}” already exists. Choose a different ID")
        val replaced = file(theme.id).isFile
        if (!replaced && list().size >= MAX_OWN) return Added.Refused("You have $MAX_OWN custom themes. Delete one before opening this theme")
        return try {
            dir.mkdirs()
            val part = File(dir, theme.id + ".json.part")
            part.writeBytes(bytes)
            Files.move(part.toPath(), file(theme.id).toPath(), StandardCopyOption.REPLACE_EXISTING)
            Added.Ok(theme, replaced)
        } catch (e: IOException) {
            Added.Refused("Could not save theme to app storage")
        }
    }

    /** true when the user's theme [id] was on the shelf and is gone now; a built-in theme is never removed */
    fun remove(id: String): Boolean = id !in ThemeFiles.BUILTIN_IDS && ThemeFiles.idOk(id) && file(id).delete()

    companion object {
        /** Limit the number of custom themes in Appearance. */
        const val MAX_OWN = 20
    }
}
