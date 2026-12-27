package mcc.core.vaultfail

import java.io.File
import java.io.FileOutputStream

/**
 * Both transports deliver vault failure events. Resume pending journal delivery at startup. Keep transport code
 * independent of the ideas package.
 */
interface VaultFailTransport {
    val name: String
    /** Return null when ready or a reason without secrets. */
    fun unavailable(): String?
    /** Block on a worker thread and require acknowledgement from the receiver. */
    fun send(e: VaultFailEvent): Boolean
}

/** Track each transport's highest acknowledged sequence monotonically. */
class VaultFailCursor(private val file: File) {
    @Synchronized fun get(): Long = runCatching { file.readText(Charsets.US_ASCII).trim().toLong() }.getOrDefault(0L).coerceAtLeast(0L)
    @Synchronized fun ack(seq: Long) {
        if (seq <= get()) return
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".part")
        FileOutputStream(tmp).use { it.write(seq.toString().toByteArray(Charsets.US_ASCII)); it.fd.sync() }
        if (!tmp.renameTo(file)) { tmp.delete(); error("cursor rename") }
    }
}

/**
 * Flush events after the cursor in order and stop at the first failure. Retry unjournaled events with their
 * original time.
 */
class VaultFailOutbox(private val journal: VaultFailJournal, private val cursor: VaultFailCursor, val transport: VaultFailTransport) {
    class Flush(val sent: List<Long>, val pending: Int, val stoppedAt: Long?, val unavailable: String?)

    fun pending(): List<VaultFailEvent> = runCatching { journal.since(cursor.get()) }.getOrDefault(emptyList())

    @Synchronized fun flush(): Flush {
        transport.unavailable()?.let { return Flush(emptyList(), pending().size, null, it) }
        val sent = mutableListOf<Long>()
        for (e in pending()) {
            val ok = runCatching { transport.send(e) }.getOrDefault(false)
            if (!ok) return Flush(sent, pending().size, e.seq, null)
            cursor.ack(e.seq); sent += e.seq
        }
        return Flush(sent, 0, null, null)
    }
}

/**
 * Random eight-byte installation ID stored as sixteen hexadecimal characters beside the journal. Identify
 * installations for deduplication without identifying people.
 */
class VaultFailInstall(private val file: File, private val rnd: java.security.SecureRandom = java.security.SecureRandom()) {
    @Volatile private var cached: String? = null
    @Synchronized fun id(): String {
        cached?.let { return it }
        val have = runCatching { file.readText(Charsets.US_ASCII).trim() }.getOrNull()?.takeIf { VaultAlertArgv.INSTALL.matches(it) }
        val v = have ?: ByteArray(8).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }.also { write(it) }
        cached = v
        return v
    }
    private fun write(v: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".part")
        FileOutputStream(tmp).use { it.write(v.toByteArray(Charsets.US_ASCII)); it.fd.sync() }
        if (!tmp.renameTo(file)) { tmp.delete(); error("install id rename") }
    }
    companion object { const val FILE = "vault-fail.install" }
}

/** Pass only the installation ID, sequence and timestamp in the prescribed order. */
object VaultAlertArgv {
    const val BRIDGE_CMD = "vault-alert"
    const val PUSH_FLAG = "--vault-alert"
    /** Require the success marker on stdout. */
    const val OK_MARK = "vault-alert-ok seq="
    /** A duplicate marker means the event arrived earlier and its acknowledgement was lost. */
    const val DUP_MARK = "vault-alert-dup seq="
    const val DUP_EXIT = 5
    val INSTALL = Regex("^[0-9a-f]{16}$")

    enum class Delivery { OK, DUP, FAIL }

    fun bridge(bridgePath: String, install: String, e: VaultFailEvent): List<String> {
        require(e.seq > 0) { "bridge accepts only a logged event" }
        require(INSTALL.matches(install)) { "install id" }
        return listOf(bridgePath, BRIDGE_CMD, "--install=$install", "--seq=${e.seq}", "--at=${e.atMs}")
    }

    fun push(pushSh: String, install: String, e: VaultFailEvent, whitelistShaArg: String): List<String> {
        require(e.seq > 0) { "push accepts only a logged event" }
        require(INSTALL.matches(install)) { "install id" }
        require(whitelistShaArg.startsWith("--whitelist-sha=") && whitelistShaArg.length > "--whitelist-sha=".length) { "push requires an allowlist check argument" }
        return listOf(pushSh, PUSH_FLAG, "--install=$install", "--seq=${e.seq}", "--at=${e.atMs}", whitelistShaArg)
    }

    private fun marked(stdout: String, mark: String) = stdout.lineSequence().any { it.trim() == mark || it.contains("\"$mark\"") }

    /** Accept code zero and OK or code five and DUP for the exact sequence. Reject all other results. */
    fun result(exit: Int?, stdout: String, seq: Long): Delivery = when {
        exit == 0 && marked(stdout, OK_MARK + seq) -> Delivery.OK
        exit == DUP_EXIT && marked(stdout, DUP_MARK + seq) -> Delivery.DUP
        else -> Delivery.FAIL
    }

    /** Advance the cursor after new or previously acknowledged delivery. */
    fun confirmed(exit: Int?, stdout: String, seq: Long): Boolean = result(exit, stdout, seq) != Delivery.FAIL
}
