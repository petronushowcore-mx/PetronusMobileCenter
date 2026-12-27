package mcc.app.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import mcc.fm.FileOps
import java.io.File

/**
 * file manager: the Android side (places, permissions, opening files, APK install, SAF trees).
 * File operations use mcc.fm.FileOps, based on FileExplorer (MIT) with PetronusOperationalCentre changes under PolyForm Noncommercial 1.0.0.
 * Nothing here starts a service or runs in the background.
 */
object FmEnv {
    /** tests set these; null = the real device values */
    var storageRootOverride: String? = null
    var allFilesOverride: Boolean? = null
    var termuxInstalledOverride: Boolean? = null

    const val TERMUX_DOCS = "com.termux.documents"
    const val TERMUX_HOME = "/data/data/com.termux/files/home"
    const val APK_MIME = "application/vnd.android.package-archive"
    private const val PREFS = "mcc_fm"

    fun storageRoot(): String = storageRootOverride ?: Environment.getExternalStorageDirectory().path
    fun downloads(): String = File(storageRoot(), Environment.DIRECTORY_DOWNLOADS).path

    /** All files access. */
    fun allFiles(ctx: Context): Boolean = allFilesOverride ?: if (Build.VERSION.SDK_INT >= 30) runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        else ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun volumeRoots(ctx: Context): List<String> {
        val vols = runCatching {
            ctx.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty().mapNotNull { v ->
                if (Build.VERSION.SDK_INT >= 30) v.directory?.path else null
            }
        }.getOrDefault(emptyList())
        return (listOf(storageRoot()) + vols).distinct()
    }

    fun ops(ctx: Context) = FileOps { volumeRoots(ctx) }

    fun termuxInstalled(ctx: Context): Boolean = termuxInstalledOverride
        ?: runCatching { ctx.packageManager.getPackageInfo("com.termux", 0); true }.getOrDefault(false)

    /** Open this app’s All files access page or fall back to the system list. */
    fun allFilesIntent(ctx: Context): Intent = if (Build.VERSION.SDK_INT >= 30)
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + ctx.packageName))
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)) // Android 10 app permissions for Files.
    fun allFilesFallbackIntent(): Intent = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        else Intent(Settings.ACTION_SETTINGS)

    /** Per-app permission to install unknown apps. */
    fun unknownSourcesIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /** where the SAF tree picker starts for Termux (its documents provider root is the home folder) */
    fun termuxInitialUri(): Uri = DocumentsContract.buildDocumentUri(TERMUX_DOCS, TERMUX_HOME)

    // ---- persisted SAF trees ----------------------------------------------------------------------------------
    fun savedTree(ctx: Context, key: String): Uri? = ctx.getSharedPreferences(PREFS, 0).getString(key, null)?.let(Uri::parse)
        ?.takeIf { u -> ctx.contentResolver.persistedUriPermissions.any { it.uri == u && it.isReadPermission } }
    fun saveTree(ctx: Context, key: String, uri: Uri): Boolean {
        val ok = runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.isSuccess
        ctx.getSharedPreferences(PREFS, 0).edit().putString(key, uri.toString()).apply()
        return ok
    }
    fun forgetTree(ctx: Context, key: String) {
        savedTree(ctx, key)?.let { u -> runCatching {
            ctx.contentResolver.releasePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        ctx.getSharedPreferences(PREFS, 0).edit().remove(key).apply()
    }
    fun isTermuxTree(uri: Uri) = uri.authority == TERMUX_DOCS

    // ---- open / install ---------------------------------------------------------------------------------------
    fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext == "apk") return APK_MIME
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }
    fun isApk(name: String) = name.lowercase().endsWith(".apk")

    /** a content:// uri for a local file through our FileProvider `${packageName}.share` */
    fun shareUri(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".share", f)

    fun viewIntent(uri: Uri, mime: String): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

    sealed interface OpenResult { data class Started(val what: String) : OpenResult; data class Failed(val why: String) : OpenResult; data object NeedInstallPermission : OpenResult }

    /** Check installation permission before opening an APK with ACTION_VIEW. */
    fun open(ctx: Context, uri: Uri, name: String): OpenResult {
        val apk = isApk(name)
        if (apk && !canInstall(ctx)) return OpenResult.NeedInstallPermission
        return try {
            ctx.startActivity(viewIntent(uri, mimeOf(name)))
            OpenResult.Started(if (apk) "Installer opened for “$name”" else "Opening “$name”")
        } catch (e: ActivityNotFoundException) {
            OpenResult.Failed("No app can open “$name” (${mimeOf(name)})")
        } catch (e: Exception) {
            OpenResult.Failed("Could not open “$name” · ${e.message}")
        }
    }

    fun start(ctx: Context, i: Intent, fallback: Intent? = null): Boolean = try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) {
        fallback?.let { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess } ?: false
    }

    fun size(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024L * 1024 -> "${b / 1024} KB"
        b < 1024L * 1024 * 1024 -> String.format(java.util.Locale.ROOT, "%.1f MB", b / 1048576.0)
        else -> String.format(java.util.Locale.ROOT, "%.2f GB", b / 1073741824.0)
    }
}
