package mcc.core.vaultfail

import java.io.File
import java.io.FileOutputStream

/**
 * Keep notification code independent of the idea vault. Queue events in [VaultFailSink.PendingTransport] until a
 * delivery transport is available.
 */

/** A failed password event contains only sequence, time and fixed kind. Exclude secrets, filenames and idea text. */
class VaultFailEvent private constructor(val seq: Long, val atMs: Long) {
    val kind: String get() = KIND
    /** Use the same message in every channel as in the Android alert. */
    val text: String get() = TEXT

    /** Journal entry and outbound payload containing only the event. */
    fun toLine(): String = "{\"f\":\"$FORMAT\",\"kind\":\"$KIND\",\"seq\":$seq,\"at\":$atMs}"

    override fun equals(other: Any?) = other is VaultFailEvent && other.seq == seq && other.atMs == atMs
    override fun hashCode() = seq.hashCode() * 31 + atMs.hashCode()
    override fun toString() = toLine()

    companion object {
        const val FORMAT = "mcc-vault-fail-1"
        const val KIND = "wrong_password"
        /** Shared notification text. VaultAttempts.NOTICE depends on this package. */
        const val TEXT = "Incorrect vault password entered. Ignore this if it was you."
        /** Send notifications even on journal failure using sequence -1. */
        const val UNJOURNALED = -1L
        private val LINE = Regex("^\\{\"f\":\"mcc-vault-fail-1\",\"kind\":\"wrong_password\",\"seq\":(\\d{1,18}),\"at\":(\\d{1,18})\\}$")

        internal fun of(seq: Long, atMs: Long) = VaultFailEvent(seq, atMs)
        fun parse(line: String): VaultFailEvent? = LINE.matchEntire(line.trim())?.let { m ->
            VaultFailEvent(m.groupValues[1].toLong(), m.groupValues[2].toLong())
        }
    }
}

/**
 * Append-only failed-attempt log in noBackupFilesDir. Each transport consumes the journal with a monotonic
 * cursor. Never reuse issued numbers.
 */
class VaultFailJournal(private val file: File) {
    class Unreadable(cause: Throwable) : java.io.IOException("cannot read vault alert log", cause)

    @Volatile private var issued = 0L   // Highest sequence issued in this process.

    @Synchronized fun append(atMs: Long): VaultFailEvent {
        val e = VaultFailEvent.of(lastSeq() + 1, atMs)
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use { it.write((e.toLine() + "\n").toByteArray(Charsets.US_ASCII)); it.fd.sync() }
        issued = maxOf(issued, e.seq)
        return e
    }

    fun all(): List<VaultFailEvent> = lines().mapNotNull { VaultFailEvent.parse(it) }

    fun lastSeq(): Long {
        val ls = lines()
        return maxOf(issued, ls.size.toLong(), ls.mapNotNull { VaultFailEvent.parse(it)?.seq }.maxOrNull() ?: 0L)
    }

    /** Return events after [afterSeq] for pending delivery. */
    fun since(afterSeq: Long): List<VaultFailEvent> = all().filter { it.seq > afterSeq }

    companion object { const val FILE = "vault-fail-events.v1" }

    private fun lines(): List<String> = try {
        if (file.exists() && !file.isFile) throw java.io.IOException("not a file")
        if (file.isFile) file.readLines(Charsets.US_ASCII).filter { it.isNotBlank() } else emptyList()
    } catch (t: Throwable) { throw if (t is Unreadable) t else Unreadable(t) }
}

/** Alert sink accepting only [VaultFailEvent]. */
interface VaultFailSink {
    val name: String
    fun deliver(e: VaultFailEvent)

    /** Defer transport without sending. The journal retains events for later delivery from the cursor. */
    object PendingTransport : VaultFailSink {
        override val name = "extra-pending-transport-GO"
        override fun deliver(e: VaultFailEvent) {}
    }
}

/** Journal the alert, then notify both required channels independently. Neither channel can be disabled here. */
class VaultFailChannels(
    private val journal: VaultFailJournal,
    private val android: VaultFailSink,
    private val extra: VaultFailSink,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    init { require(android !== extra && android.name != extra.name) { "the additional channel must be separate from Android notifications" } }

    /** Callers must notify the user when [ok] is false. */
    class Report(val event: VaultFailEvent, val journaled: Boolean, val delivered: Map<String, Boolean>, val pendingUnjournaled: Int = 0) {
        val ok: Boolean get() = journaled && pendingUnjournaled == 0 && delivered.values.all { it }
        val failed: List<String> get() = delivered.filterValues { !it }.keys.toList() + (if (journaled) emptyList() else listOf(JOURNAL))
    }

    /** Retry failed journal writes at the next opportunity with the original timestamp. */
    private val unjournaled = java.util.concurrent.ConcurrentLinkedQueue<Long>()

    val sinkNames: List<String> get() = listOf(android.name, extra.name)

    fun emit(): Report {
        val now = runCatching { clock() }.getOrDefault(0L)
        // Drain earlier events in order first.
        while (true) { val t = unjournaled.peek() ?: break; if (runCatching { journal.append(t) }.isSuccess) unjournaled.poll() else break }
        val j = if (unjournaled.isEmpty()) runCatching { journal.append(now) } else Result.failure(IllegalStateException("log unavailable"))
        if (j.isFailure) unjournaled.add(now)
        val e = j.getOrNull() ?: VaultFailEvent.of(VaultFailEvent.UNJOURNALED, now)
        val out = LinkedHashMap<String, Boolean>()
        for (s in listOf(android, extra)) out[s.name] = runCatching { s.deliver(e) }.isSuccess
        return Report(e, j.isSuccess, out, unjournaled.size)
    }

    companion object {
        const val JOURNAL = "journal"
        /** User message for partial alert delivery. */
        const val DEGRADED = "The incorrect password alert did not reach all channels. The event is saved and will be sent again."
    }
}
