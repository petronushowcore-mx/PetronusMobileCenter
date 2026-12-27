package mcc.core.ideas

import java.io.File

/** Encrypt Opus bytes with KeystoreLineCipher using AES-256-GCM and a non-exportable Android Keystore key. */
interface BlobCipher {
    fun sealBytes(plain: ByteArray): ByteArray
    /** Return null on corruption or a key mismatch. */
    fun openBytes(sealed: ByteArray): ByteArray?
    /** These bytes need the vault password layer. */
    fun needsRewrapBytes(sealed: ByteArray): Boolean = false
}

/** Ordinary task storage for an idea recording and its raw text after promotion. */
interface TaskMediaSink {
    /** Return true only when both parts are written. */
    fun put(taskId: String, opus: ByteArray, rawText: String): Boolean
}

/**
 * Keep an idea's recording and raw text inside the encrypted app vault. When it becomes a task, send both to
 * [TaskMediaSink] and erase the vault copy only after a successful write.
 */
class IdeaAudioVault(private val dir: File, private val cipher: BlobCipher) {
    private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9_.:-]{2,80}$")
    private fun base(id: String): String { require(ID.matches(id)) { "Invalid ID" }; return id.replace(':', '_') }
    private fun audioFile(id: String) = File(dir, base(id) + ".a.enc")
    private fun textFile(id: String) = File(dir, base(id) + ".t.enc")

    private fun writeSealed(f: File, plain: ByteArray) {
        VaultKeys.writeAtomic(f, MAGIC + cipher.sealBytes(plain))
    }

    private fun readSealed(f: File): ByteArray? {
        if (!f.isFile) return null
        val b = f.readBytes()
        if (b.size < MAGIC.size || !b.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        return cipher.openBytes(b.copyOfRange(MAGIC.size, b.size))
    }

    fun save(id: String, opus: ByteArray, rawText: String) {
        writeSealed(audioFile(id), opus)
        writeSealed(textFile(id), rawText.toByteArray(Charsets.UTF_8))
    }

    fun has(id: String) = audioFile(id).isFile

    /** Check for recordings protected by the vault password. */
    fun hasPasswordData(): Boolean = dir.listFiles().orEmpty().any { f ->
        f.isFile && f.name.endsWith(".enc") && runCatching {
            f.inputStream().use { val h = ByteArray(MAGIC.size + PasswordLayer.BLOB_MAGIC.size); it.read(h) == h.size &&
                PasswordLayer.isPwBlob(h.copyOfRange(MAGIC.size, h.size) + byteArrayOf(0)) }
        }.getOrDefault(true)
    }
    fun hasAnyData(): Boolean = dir.listFiles().orEmpty().any { it.isFile && it.name.endsWith(".enc") }

    /** While unlocked, add password protection to older files and return the count. */
    fun rewrapAll(): Int {
        var n = 0
        dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".enc") }.forEach { f ->
            val b = f.readBytes()
            if (b.size < MAGIC.size || !b.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return@forEach
            if (!cipher.needsRewrapBytes(b.copyOfRange(MAGIC.size, b.size))) return@forEach
            // If the required rewrap cannot decrypt the item, fail instead of silently retaining Keystore-only protection.
            val plain = readSealed(f) ?: throw PasswordLayer.CaptureRefused()
            writeSealed(f, plain); n++
        }
        return n
    }
    fun ids(): List<String> = dir.listFiles()?.map { it.name }?.filter { it.endsWith(".a.enc") }?.map { it.removeSuffix(".a.enc") }?.sorted() ?: emptyList()
    /** Decrypt into memory only. */
    fun audio(id: String): ByteArray? = readSealed(audioFile(id))
    fun rawText(id: String): String? = readSealed(textFile(id))?.toString(Charsets.UTF_8)

    /** Send decrypted bytes directly to playback through MediaDataSource. Return false for a missing recording. */
    fun play(id: String, sink: (ByteArray) -> Unit): Boolean {
        val a = audio(id) ?: return false
        sink(a)
        return true
    }

    /** Move both parts to task storage before removing them from the vault. On failure keep both. */
    fun promoteToTask(id: String, taskId: String, sink: TaskMediaSink): Boolean {
        val a = audio(id) ?: return false
        val t = rawText(id) ?: return false
        if (!sink.put(taskId, a, t)) return false
        audioFile(id).delete(); textFile(id).delete()
        return true
    }

    companion object { val MAGIC = "MCCV1".toByteArray(Charsets.US_ASCII) }
}
