package mcc.core.vaultfail

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import mcc.core.mcc.MccPaths
import mcc.core.termux.RunOutcome
import mcc.core.termux.TermuxCommand
import mcc.core.termux.TermuxPaths
import mcc.core.termux.TermuxRunner

/**
 * The additional channel uses both transports. Keep delivery tracking separate for each and independent of the
 * ideas package.
 */
class VaultFailExtraSink(private val outboxes: List<VaultFailOutbox>, private val scope: CoroutineScope, private val waitMs: Long = WAIT_MS) : VaultFailSink {
    init { require(outboxes.map { it.transport.name }.toSet() == setOf(BridgeTransport.NAME, PushTransport.NAME) && outboxes.size == 2) { "additional channel includes both transports" } }
    override val name = NAME

    override fun deliver(e: VaultFailEvent) {
        val down = outboxes.mapNotNull { o -> o.transport.unavailable()?.let { o.transport.name + ": " + it } }
        val job = scope.async { flushAll() }
        check(down.isEmpty()) { down.joinToString("; ") }
        val res = runBlocking { withTimeoutOrNull(waitMs) { job.await() } }
            ?: error("no delivery response within ${waitMs / 1000} s. Event queued")
        val bad = outboxes.zip(res).filter { (_, f) -> f.unavailable != null || f.pending > 0 }
            .map { (o, f) -> o.transport.name + ": " + (f.unavailable ?: "${f.pending} undelivered") }
        check(bad.isEmpty()) { bad.joinToString("; ") }
    }

    /** Catch up on new alerts, app launch and opening the vault screen. */
    fun flushAll(): List<VaultFailOutbox.Flush> = outboxes.map { runCatching { it.flush() }.getOrElse { _ -> VaultFailOutbox.Flush(emptyList(), -1, null, "error") } }

    /** Pending counts by transport. Treat read failure as pending. */
    fun undelivered(): List<String> = outboxes.mapNotNull { o ->
        val n = runCatching { o.pending().size }.getOrDefault(-1)
        if (n == 0) null else o.transport.name + ": " + (if (n < 0) "cannot read queue" else "$n undelivered")
    }

    companion object {
        const val NAME = "extra-termux-bridge+capture-push"
        const val WAIT_MS = 20_000L
    }
}

/** Use Termux RUN_COMMAND with direct arguments and no shell. */
abstract class TermuxVaultTransport(private val runner: TermuxRunner, private val ready: () -> String?, protected val install: () -> String) : VaultFailTransport {
    abstract fun command(e: VaultFailEvent): TermuxCommand
    /** Treat exceptions during availability checks as unavailable. */
    override fun unavailable(): String? = try { ready() } catch (t: Throwable) { "Termux unavailable" }
    /** Require a completed process with matching exit code and marker. */
    override fun send(e: VaultFailEvent): Boolean = when (val o = runBlocking { runner.run(command(e)) }) {
        is RunOutcome.Completed -> VaultAlertArgv.confirmed(o.result.exitCode, o.result.stdout, e.seq)
        else -> false
    }
}

/** Termux bridge vault-alert sends a notification and journals the event. */
class BridgeTransport(runner: TermuxRunner, ready: () -> String?, install: () -> String, private val paths: MccPaths = MccPaths()) : TermuxVaultTransport(runner, ready, install) {
    override val name = NAME
    override fun command(e: VaultFailEvent) = TermuxCommand(TermuxPaths.PYTHON, VaultAlertArgv.bridge(paths.bridge, install(), e),
        label = "PetronusOperationalCentre vault alert", kind = "vault-alert", mutating = true, timeoutMs = 30_000L)
    companion object { const val NAME = "termux-bridge" }
}

/** Push only the event to journal/<device>/vault-fail.jsonl using a dedicated clone. */
class PushTransport(runner: TermuxRunner, ready: () -> String?, install: () -> String, private val paths: MccPaths = MccPaths()) : TermuxVaultTransport(runner, ready, install) {
    override val name = NAME
    override fun command(e: VaultFailEvent) = TermuxCommand(TermuxPaths.BASH,
        VaultAlertArgv.push(paths.mccHome + "/mcc-capture-push.sh", install(), e, mcc.core.exec.Exec3111.WHITELIST_SHA_ARG),
        label = "PetronusOperationalCentre vault alert (push)", kind = "vault-alert-push", mutating = true, timeoutMs = 120_000L)
    companion object { const val NAME = "capture-push" }
}
