package mcc.core.ideas

/** Encrypt each idea journal line at rest. Read legacy plaintext and rewrite it during migrateLegacy. */
interface LineCipher {
    fun seal(plain: String): String
    /** Return null if the line cannot be decrypted. */
    fun open(sealed: String): String?
    /** The line requires the vault password layer. */
    fun needsRewrap(sealed: String): Boolean = false

    companion object {
        const val PREFIX = "enc1:"
        fun isSealed(line: String) = line.startsWith(PREFIX)
    }
}
