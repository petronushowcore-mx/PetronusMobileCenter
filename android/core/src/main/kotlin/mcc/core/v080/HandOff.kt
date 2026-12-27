package mcc.core.v080

import java.io.File
import java.io.IOException
import java.security.SecureRandom

/**
 * The app writes a handoff file to Download/MCC and sends its path to the service.
 * Another app can create files in the same directory. To avoid collisions, each name includes
 * 128 random bits. Create the file exclusively with createNewFile and refuse to overwrite
 * an existing file.
 */
object HandOff {
    private val rnd = SecureRandom()

    /** 32 hex digits from SecureRandom */
    fun token(): String = ByteArray(16).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** a new empty file [prefix]-<token>[ext] in [dir]; a name that already exists is never reused. [token] is a test seam. */
    fun create(dir: File, prefix: String, ext: String, token: () -> String = ::token): File {
        dir.mkdirs()
        repeat(8) {
            val f = File(dir, "$prefix-${token()}$ext")
            if (f.createNewFile()) return f
        }
        throw IOException("Could not create a new file in ${dir.path}")
    }
}
