package mcc.core.ideas

import java.io.File
import java.security.PublicKey

/**
 * Secret inbox storage stays within the vault.
 * Durable put only when enrollment pub is present AND seal produces password-layer ciphertext.
 * Before enroll / without trusted password seal → refuse (NOT Keystore-only commit).
 * No Agenda/Coura/tactic coupling. Epoch bumps only via explicit reset/enroll policy (caller).
 */
class SecretInbox(
    private val dir: File,
    private val enrolledPub: () -> PublicKey?,
    /** Seal with the password layer. If trust is missing, raise CaptureRefused. */
    private val sealBytes: (ByteArray) -> ByteArray,
    private val epoch: () -> Long,
) {
    class Refused(msg: String = REFUSE_TEXT) : IllegalStateException(msg)

    fun epochNow(): Long = epoch()

    /** true if durable inbox writes are allowed (enrolled). */
    fun canCommit(): Boolean = enrolledPub() != null

    /**
     * Durable ciphertext commit. Returns file written.
     * Refuse if not enrolled or seal did not produce password-layer blob.
     */
    fun put(id: String, plain: ByteArray): File {
        require(ID.matches(id)) { "Invalid inbox ID" }
        if (enrolledPub() == null) throw Refused()
        val ct = sealBytes(plain)
        if (!PasswordLayer.isPwBlob(ct)) throw Refused(REFUSE_KS)
        dir.mkdirs()
        val f = File(dir, "${epochNow()}_${id.replace(':', '_')}.sib")
        val tmp = File(dir, f.name + ".part")
        tmp.writeBytes(MAGIC + ct)
        if (!tmp.renameTo(f)) { tmp.delete(); throw Refused("Could not save to inbox") }
        return f
    }

    fun hasAnyData(): Boolean = dir.listFiles().orEmpty().any { it.isFile && it.name.endsWith(".sib") }

    companion object {
        val MAGIC = "SIB1".toByteArray(Charsets.US_ASCII)
        private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9_.:-]{2,80}$")
        const val REFUSE_TEXT = "The private inbox could not save the data. Set a vault password first."
        const val REFUSE_KS = "The private inbox requires password protection. A Keystore-only write is not allowed."
    }
}
