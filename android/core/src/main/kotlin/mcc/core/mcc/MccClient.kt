package mcc.core.mcc

import mcc.core.termux.RunOutcome
import mcc.core.termux.TermuxResult
import mcc.core.termux.TermuxSetup
import mcc.core.termux.TermuxRunner

/** Result of anything the app asked MCC: either a value or an English error the UI can show as is. */
sealed class MccResult<out T> {
    data class Ok<T>(val value: T) : MccResult<T>()
    data class Fail(val message: String, val detail: String? = null) : MccResult<Nothing>()

    fun getOrNull(): T? = (this as? Ok<T>)?.value
}

/** Plain-text reply of a direct MCC CLI call (--ok, --promote, --vocab-add, --vocab-del ...). */
data class CliReply(val exit: Int?, val lines: List<String>) {
    val success: Boolean get() = exit == 0
    /** Clean the first line and use [Wording] for approval replies. */
    val message: String get() = Wording.mcc(RuText.clean(lines.firstOrNull { it.isNotBlank() }?.trim() ?: if (success) "done" else "error"))
    /** Display the service's Coura transport receipt verbatim. */
    val couraLine: String? get() = lines.map { it.trim() }.firstOrNull { "Coura: " in it }
        ?.let { RuText.clean(it.substring(it.indexOf("Coura: "))) }

    companion object {
        /** exit codes of --promote / --coura (MCC 3.1.5) */
        fun exitRu(exit: Int?): String = when (exit) {
            0 -> "done"
            1 -> "not started"
            2 -> "No recording matches this ID, or the ID matches more than one"
            else -> "error (code $exit)"
        }
    }
}

/** High-level MCC calls on top of a [TermuxRunner]. No retries of mutating calls: a tap is one call. */
class MccClient(private val runner: TermuxRunner, private val paths: MccPaths = MccPaths()) {

    suspend fun raw(cmd: MccCommand): MccResult<TermuxResult> = when (val o = runner.run(cmd.toTermux(paths))) {
        is RunOutcome.NotDelivered -> TermuxSetup.classify(o, MccCommand.PING_TOKEN).let {
            MccResult.Fail("Termux rejected the command. ${it.title}", it.fix + "\n(" + o.reason + ")") }
        RunOutcome.TimedOut -> MccResult.Fail("No reply from Termux (${cmd.timeoutMs / 1000} s)",
            "Open Termux and leave it running, then try again. If a model is loading, wait for it to finish.")
        is RunOutcome.Completed -> if (!o.result.ran) TermuxSetup.classify(o, MccCommand.PING_TOKEN).let {
            MccResult.Fail("Termux could not run the command. ${it.title}", it.fix + "\n(" + (o.result.errmsg ?: "code ${o.result.err}") + ")") }
        else MccResult.Ok(o.result)
    }

    /** v0.5: the Termux self-check (harmless echo through RUN_COMMAND with a result PendingIntent) */
    suspend fun probe(): TermuxSetup.Status = TermuxSetup.classify(runner.run(MccCommand.Ping.toTermux(paths)), MccCommand.PING_TOKEN)

    suspend fun ping(): MccResult<Unit> = when (val r = raw(MccCommand.Ping)) {
        is MccResult.Fail -> r
        is MccResult.Ok -> if (r.value.stdout.contains(MccCommand.PING_TOKEN)) MccResult.Ok(Unit)
        else MccResult.Fail("Unexpected reply from Termux", r.value.stderr.take(300))
    }

    suspend fun doctor() = bridge(MccCommand.Doctor) { BridgeParser.doctor(it) }
    suspend fun items(limit: Int = 150) = bridge(MccCommand.Items(limit)) { BridgeParser.items(it) }
    suspend fun vocab() = bridge(MccCommand.Vocab) { BridgeParser.vocab(it) }
    suspend fun captureText(text: String, autostart: Boolean) = capture(MccCommand.CaptureText(text, autostart))
    suspend fun captureAudio(path: String, autostart: Boolean) = capture(MccCommand.CaptureAudio(path, autostart))

    suspend fun capture(cmd: MccCommand) = bridge(cmd) { BridgeParser.capture(it) }

    suspend fun ok(id: String) = cli(MccCommand.Ok(id))
    suspend fun promote(id: String) = cli(MccCommand.Promote(id))
    /** MCC's own safe retry; refused locally if this MCC has no --coura */
    suspend fun couraRetry(id: String, caps: Set<String>) = gated(MccCommand.CouraRetry(id), caps)
    suspend fun vocabAdd(correct: String, heard: String? = null) = cli(MccCommand.VocabAdd(correct, heard))
    suspend fun vocabDel(word: String) = cli(MccCommand.VocabDel(word))

    /** Reject commands locally when the installed service omits the required flag from [caps]. */
    suspend fun gated(cmd: MccCommand, caps: Set<String>): MccResult<CliReply> {
        val need = cmd.requiresFlag
        if (need != null && need !in caps) return MccResult.Fail("MCC version lacks $need", "Update the MCC service in Termux to a version that supports $need.")
        return cli(cmd)
    }

    suspend fun cli(cmd: MccCommand): MccResult<CliReply> = when (val r = raw(cmd)) {
        is MccResult.Fail -> r
        is MccResult.Ok -> {
            val reply = CliReply(r.value.exitCode, (r.value.stdout + "\n" + r.value.stderr).lines().filter { it.isNotBlank() })
            if (reply.success) MccResult.Ok(reply) else MccResult.Fail(reply.message, r.value.stderr.takeLast(500))
        }
    }

    // ---- bridge 0.3 item commands (refused locally when the installed bridge does not list them) -------------
    suspend fun itemFull(id: String, bridgeCmds: Set<String>) =
        bridgeGated(MccCommand.ItemFull(id), bridgeCmds) { BridgeParser.fullItem(it) }
    suspend fun revise(id: String, text: String, bridgeCmds: Set<String>, autostart: Boolean = false) =
        bridgeGated(MccCommand.Revise(id, text, autostart), bridgeCmds) { BridgeParser.correction(it) }
    suspend fun readbackUndo(id: String, bridgeCmds: Set<String>) =
        bridgeGated(MccCommand.ReadbackUndo(id), bridgeCmds) { BridgeParser.itemChange(it) }
    suspend fun trash(id: String, bridgeCmds: Set<String>) =
        bridgeGated(MccCommand.Trash(id), bridgeCmds) { BridgeParser.itemChange(it) }
    suspend fun restore(id: String, bridgeCmds: Set<String>) =
        bridgeGated(MccCommand.Restore(id), bridgeCmds) { BridgeParser.itemChange(it) }

    suspend fun <T> bridgeGated(cmd: MccCommand, bridgeCmds: Set<String>, parse: (String) -> T): MccResult<T> {
        val need = cmd.requiresBridge
        if (need != null && need !in bridgeCmds) return MccResult.Fail(Wording.BRIDGE_OLD, "The bridge needs command $need (bridge ${if (need in BRIDGE_04) "0.4.0" else "0.3.0"})")
        return bridge(cmd, parse)
    }

    // Vocabulary commands require a bridge that advertises support for them.
    suspend fun vocabList(bridgeCmds: Set<String>) = bridgeGated(MccCommand.VocabList, bridgeCmds) { mcc.core.vocab.VocabJson.list(it) }
    suspend fun vocabSearch(q: String, bridgeCmds: Set<String>) = bridgeGated(MccCommand.VocabSearch(q), bridgeCmds) { mcc.core.vocab.VocabJson.search(it) }

    /** bridge `vocab-edit` (one MCC save) when installed, else CLI add-new-then-del-old with rollback */
    suspend fun vocabEdit(old: mcc.core.vocab.VocabTerm, new: mcc.core.vocab.VocabTerm, bridgeCmds: Set<String>): mcc.core.vocab.VocabEditResult {
        if ("vocab-edit" in bridgeCmds) {
            val cmd = try { MccCommand.VocabEdit(old.term, new.term, new.aliases, new.section) } catch (e: InvalidCommandArgument) {
                return mcc.core.vocab.VocabEditResult.Failed(e.message ?: "Invalid word", false, null)
            }
            return when (val r = bridge(cmd) { mcc.core.vocab.VocabJson.edit(it) }) {
                is MccResult.Ok -> mcc.core.vocab.VocabEditResult.Done("bridge", null)
                is MccResult.Fail -> mcc.core.vocab.VocabEditResult.Failed(r.message, false, null)
            }
        }
        return mcc.core.vocab.VocabEditor { c -> cli(c) }.viaCli(old, new)
    }
    suspend fun vocabAddIn(section: String, term: String, heard: String?) = cli(MccCommand.VocabAddIn(section, term, heard))

    // ---- bridge 0.4: stage + stack (refused locally with an older bridge) ------------------------------------
    suspend fun stage(bridgeCmds: Set<String>) = bridgeGated(MccCommand.Stage, bridgeCmds) { BridgeParser.stage(it) }
    suspend fun stack(cmd: MccCommand, bridgeCmds: Set<String>) = bridgeGated(cmd, bridgeCmds) { BridgeParser.stack(it) }

    /** v0.5: a bridge-less stack action (Direct); Fail only when Termux itself did not run it */
    suspend fun direct(cmd: MccCommand): MccResult<Direct.Reply> = when (val r = raw(cmd)) {
        is MccResult.Fail -> r
        is MccResult.Ok -> MccResult.Ok(Direct.parse(r.value.stdout, r.value.stderr, r.value.exitCode))
    }

    suspend fun installBridge(script: String) = cli(MccCommand.InstallBridge(script))

    private suspend fun <T> bridge(cmd: MccCommand, parse: (String) -> T): MccResult<T> = when (val r = raw(cmd)) {
        is MccResult.Fail -> r
        is MccResult.Ok -> parseResult(r.value, parse)
    }

    companion object {
        const val SETUP_HINT = "Settings → Check Termux"
        /** Version of the MCC bridge included in the APK. */
        const val BUNDLED_BRIDGE = "0.7.8"   // Bridge supports signed accept-ui, stdin pairing, explicit pairing confirmation, proposal revisions, canonical counters, vault notifications and output filtering.
        /** true if the installed bridge is older than the one in the APK (null = unknown/not installed) */
        fun bridgeOutdated(installed: String?): Boolean {
            if (installed.isNullOrBlank()) return true
            fun v(s: String) = s.split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
            val a = v(installed); val b = v(BUNDLED_BRIDGE)
            for (i in 0 until 3) if (a[i] != b[i]) return a[i] < b[i]
            return false
        }
        val BRIDGE_04 = setOf("stage", "stack-status", "model-start", "model-stop", "mcp-start", "mcp-stop", "stack-up")

        /** Also used by the result receiver for capture replies that come back after the app was closed. */
        fun <T> parseResult(res: TermuxResult, parse: (String) -> T): MccResult<T> {
            if (res.stdout.isBlank()) {
                val err = res.stderr.trim()
                return if (err.contains("No such file") && err.contains("mcc_app_bridge"))
                    MccResult.Fail("Bridge not installed", "Settings → Install bridge")
                else MccResult.Fail("Empty reply (code ${res.exitCode})", err.takeLast(500))
            }
            return try {
                MccResult.Ok(parse(res.stdout))
            } catch (e: BridgeParseException) {
                MccResult.Fail(e.message ?: "Unreadable reply", res.stderr.takeLast(500))
            }
        }
    }
}
