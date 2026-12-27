package mcc.core.logs

import java.io.File

/** Create app log archives locally without Termux. Write only allowlisted and redacted AppLogExport data. */
object LocalLogArchive {
    data class Result(val path: String?, val error: String?) {
        val ok get() = path != null
    }

    /** Try [dirs] in order. Tests may supply [write]. */
    fun write(dirs: List<File>, name: String, body: ByteArray,
              write: (File, ByteArray) -> Unit = { f, b -> f.parentFile?.mkdirs(); f.writeBytes(b) }): Result {
        val errs = mutableListOf<String>()
        for (d in dirs) {
            val f = File(d, name)
            try {
                write(f, body)
                if (f.isFile && f.length() == body.size.toLong()) return Result(f.path, null)
                errs += "File not created at ${f.path}"
            } catch (e: Exception) { errs += "${f.path}: ${e.message ?: e.javaClass.simpleName}" }
        }
        return Result(null, "Could not save archive. " + errs.joinToString("; ").ifEmpty { "Missing directory" })
    }

    /** Show the local archive location and Termux status independently. */
    fun message(r: Result, upload: String?, termux: String?): String = when {
        !r.ok -> r.error!!
        upload != null -> "Archive · ${r.path}. $upload"
        termux != null -> "Archive · ${r.path} (~/mcc logs omitted - $termux)"
        else -> "Archive · ${r.path}"
    }
}
