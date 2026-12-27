package mcc.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import mcc.core.mcc.MccCommand
import mcc.core.mcc.StackWords
import mcc.core.mcc.SvcState
import mcc.core.mcc.DoctorReport
import mcc.core.mcc.ItemsPage
import mcc.core.mcc.MccClient
import mcc.core.mcc.MccResult

data class Loadable<T>(val value: T? = null, val loading: Boolean = false, val error: String? = null, val at: Long = 0)

/** localhost health as the app measures it itself (8080 GET /health, 8765 POST /mcp ping) */
data class Status(val llm: SvcState? = null, val mcp: SvcState? = null, val at: Long = 0)

/** a running or finished stack action ("Start all", Start/Stop); only ever started by a tap */
data class StackOp(val running: String? = null, val message: String? = null, val error: Boolean = false, val mcpByApp: Boolean = false)

/** Read side: everything here is read-only (bridge items/vocab/doctor, localhost probes). */
class MccRepository(private val scope: CoroutineScope, private val client: MccClient, private val settings: Settings) {
    val items = MutableStateFlow(Loadable<ItemsPage>())
    val vocab = MutableStateFlow(Loadable<List<String>>())
    /** Structured terms from vocab-list, falling back to --vocab output on an older bridge. */
    val vocabTerms = MutableStateFlow(Loadable<List<mcc.core.vocab.VocabTerm>>())
    val doctor = MutableStateFlow(Loadable<DoctorReport>())
    val status = MutableStateFlow(Status())
    val stackOp = MutableStateFlow(StackOp())
    /** the Termux self-check result (setup card only on failure, else green "Termux connected") */
    val termux = MutableStateFlow(mcc.core.termux.TermuxSetup.status(mcc.core.termux.TermuxSetup.State.UNKNOWN))
    /** bridge install progress/result for Settings and Home */
    val bridgeOp = MutableStateFlow(StackOp())

    /**
     * Probe Termux through RUN_COMMAND and refresh the cached bridge commands on success.
     */
    fun probeTermux(withDoctor: Boolean = true) = scope.launch { probeTermuxNow(withDoctor) }

    suspend fun probeTermuxNow(withDoctor: Boolean = true): mcc.core.termux.TermuxSetup.Status {
        if (termux.value.state == mcc.core.termux.TermuxSetup.State.CHECKING) return termux.value
        val prev = termux.value
        termux.value = mcc.core.termux.TermuxSetup.CHECKING
        val st = try { client.probe() } catch (e: Exception) {
            mcc.core.termux.TermuxSetup.status(mcc.core.termux.TermuxSetup.State.TERMUX_ERROR, e.message) }
        termux.value = st
        if (st.ok && withDoctor && (doctor.value.at == 0L || !prev.ok)) refreshDoctorNow()
        return st
    }

    /** "Install bridge" with visible progress and the result (Settings card + outdated banner) */
    fun installBridge(script: String) {
        if (bridgeOp.value.running != null) return
        bridgeOp.value = StackOp(running = "Installing bridge ${MccClient.BUNDLED_BRIDGE}…")
        scope.launch { installBridgeNow(script) }
    }

    /** the body of [installBridge]; “Start all” runs it too and reads the result */
    private suspend fun installBridgeNow(script: String): StackOp {
        val t = if (termux.value.ok) termux.value else probeTermuxNow(withDoctor = false)
        if (!t.ok) return StackOp(message = "Bridge not installed. Termux · ${t.title}." + (t.fix?.let { " $it" } ?: ""), error = true).also { bridgeOp.value = it }
        val r = client.installBridge(script)
        return when (r) {
            is MccResult.Ok -> { refreshDoctorNow()
                val v = doctor.value.value?.bridgeVersion
                StackOp(message = r.value.message.ifBlank { "Bridge installed" } + (v?.let { " (version $it)" } ?: ""), error = false) }
            is MccResult.Fail -> StackOp(message = "Bridge not installed · " + r.message + (r.detail?.let { "\n$it" } ?: ""), error = true)
        }.also { bridgeOp.value = it }
    }

    /** make sure the cached bridge command list is fresh before a gated tap (one doctor run if needed) */
    suspend fun bridgeCmdsFor(need: String?): Set<String> {
        if (need == null || need in settings.bridgeCmds) return settings.bridgeCmds
        refreshDoctorNow()
        return settings.bridgeCmds
    }

    suspend fun refreshItems(): ItemsPage? {
        items.value = items.value.copy(loading = true)
        return when (val r = client.items()) {
            is MccResult.Ok -> { items.value = Loadable(r.value, at = System.currentTimeMillis()); r.value }
            is MccResult.Fail -> { items.value = items.value.copy(loading = false, error = r.message + (r.detail?.let { "\n$it" } ?: "")); null }
        }
    }

    fun refreshItemsSoon() { scope.launch { refreshItems() } }

    /** short English results of a manual tap ("Refresh"), shown as a snackbar by Root */
    val notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)

    private fun firstLine(s: String?) = s?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(160) ?: "unknown reason"

    /** “Refresh” tapped again while the same read runs starts nothing (OneAtATime) */
    private val once = OneAtATime()

    /** the refresh button: same fetch, plus a visible result even when the list did not change */
    fun refreshItemsByUser(): kotlinx.coroutines.Job = once.launch("items", ITEMS_RUNNING) {
        notices.tryEmit(ITEMS_RUNNING)
        scope.launch {
            val r = refreshItems()
            notices.tryEmit(if (r != null) "List updated · ${r.items.size} items" else "Update failed · " + firstLine(items.value.error))
        }
    }

    fun refreshVocabByUser(): kotlinx.coroutines.Job = once.launch("vocab", VOCAB_RUNNING) {
        notices.tryEmit(VOCAB_RUNNING)
        scope.launch {
            refreshVocab().join()
            val v = vocabTerms.value
            notices.tryEmit(if (v.error == null && v.value != null) "Vocabulary updated · ${v.value.size} terms" else "Update failed · " + firstLine(v.error))
        }
    }

    fun refreshVocab() = scope.launch {
        vocabTerms.value = vocabTerms.value.copy(loading = true)
        if ("vocab-list" in settings.bridgeCmds) {
            when (val r = client.vocabList(settings.bridgeCmds)) {
                is MccResult.Ok -> { vocabTerms.value = Loadable(r.value, at = System.currentTimeMillis()); return@launch }
                is MccResult.Fail -> Unit // fall back to the text listing below
            }
        }
        vocab.value = vocab.value.copy(loading = true)
        vocab.value = when (val r = client.vocab()) {
            is MccResult.Ok -> Loadable(r.value, at = System.currentTimeMillis())
            is MccResult.Fail -> vocab.value.copy(loading = false, error = r.message)
        }
        vocabTerms.value = when (val v = vocab.value.value) {
            null -> vocabTerms.value.copy(loading = false, error = vocab.value.error)
            else -> Loadable(fromText(v), error = vocab.value.error, at = System.currentTimeMillis())
        }
    }

    /** old bridge: "--vocab" text -> terms; the section is guessed from the heading */
    private fun fromText(lines: List<String>): List<mcc.core.vocab.VocabTerm> =
        mcc.core.mcc.VocabParser.parse(lines).flatMap { sec ->
            val t = sec.title.lowercase()
            val code = mcc.core.vocab.VocabRules.SECTIONS.firstOrNull { c -> c in t || (mcc.core.vocab.VocabRules.SECTION_RU[c]?.let { it in t } == true) } ?: "misc"
            sec.entries.map { mcc.core.vocab.VocabTerm(code, it.term, it.aliases) }
        }

    fun refreshDoctor() = scope.launch { refreshDoctorNow() }

    suspend fun refreshDoctorNow() {
        doctor.value = doctor.value.copy(loading = true, error = null)
        doctor.value = when (val r = client.doctor()) {
            is MccResult.Ok -> {
                settings.caps = r.value.flags; settings.bridgeCmds = r.value.bridgeCommands
                settings.bridgeVersion = r.value.bridgeVersion
                Loadable(r.value, at = System.currentTimeMillis())
            }
            is MccResult.Fail -> doctor.value.copy(loading = false, error = r.message + (r.detail?.let { "\n$it" } ?: ""))
        }
    }

    fun refreshStatus() = scope.launch { refreshStatusNow() }

    suspend fun refreshStatusNow() {
        status.value = Status(StatusProbe.llm(), StatusProbe.mcp(), System.currentTimeMillis())
    }

    /**
     * Runs one bridge 0.4 stack command (user tap only). While it runs the local health is polled every 3 s,
     * so the screen shows real progress (8080 busy -> up). One action at a time.
     */
    /** which tap a result belongs to (the same Termux reason under two buttons must still read differently) */
    private fun actionRu(cmd: MccCommand) = when (cmd) {
        is MccCommand.McpStart, is MccCommand.McpStartDirect -> "Starting 8765"
        is MccCommand.McpStop -> "Stopping 8765"
        is MccCommand.StackUp -> StackWords.UP_ALL
        is MccCommand.ModelStart, is MccCommand.ModelStartDirect -> "Starting model"
        is MccCommand.ModelStop -> "Stopping model"
        else -> "Command"
    }

    fun stack(cmd: MccCommand, progress: String) {
        if (stackOp.value.running != null) return
        stackOp.value = stackOp.value.copy(running = progress, message = null, error = false)
        scope.launch { stackOp.value = stackNow(cmd) }
    }

    /** the body of [stack], its result as a value; “Start all” ends with it */
    private suspend fun stackNow(cmd: MccCommand): StackOp {
        // no silent buttons - if Termux itself is not reachable, say exactly why and how to fix it
        val t = if (termux.value.ok) termux.value else probeTermuxNow(withDoctor = false)
        if (!t.ok) return StackOp(message = actionRu(cmd) + " failed. Termux · ${t.title}." + (t.fix?.let { " $it" } ?: "") + (t.detail?.let { "\n$it" } ?: ""),
            error = true, mcpByApp = stackOp.value.mcpByApp)
        val cmds = bridgeCmdsFor(cmd.requiresBridge)
        val directOk = cmd is MccCommand.McpStart || cmd is MccCommand.ModelStart || cmd is MccCommand.StackUp
        // no bridge (or an old one) - the same action through MCC's own scripts, then the app probes the port
        if (directOk && cmd.requiresBridge !in cmds) return directStack(cmd)
        val poll = scope.launch { while (isActive) { delay(3000); refreshStatusNow() } }
        val r = try { client.stack(cmd, cmds) } finally { poll.cancel() }
        refreshStatusNow()
        if (directOk && r is MccResult.Fail && (r.message == mcc.core.mcc.Wording.BRIDGE_OLD || r.message == "Bridge not installed")) return directStack(cmd)
        return when (r) {
            is MccResult.Ok -> StackOp(message = StackWords.summary(r.value), error = !r.value.ok,
                mcpByApp = r.value.stack?.mcpByApp ?: stackOp.value.mcpByApp)
            is MccResult.Fail -> StackOp(message = r.message + (r.detail?.let { "\n$it" } ?: "") +
                (doctor.value.error?.takeIf { r.message == mcc.core.mcc.Wording.BRIDGE_OLD }?.let { "\nDiagnostics · $it" } ?: ""), error = true,
                mcpByApp = stackOp.value.mcpByApp)
        }
    }

    /** Start all prepares Termux, the bridge and services. Keep diagnostics independently accessible. */
    fun raiseAll(withMcp: Boolean, langs: (suspend () -> mcc.core.mcc.RaiseAll.Line)? = null, bridgeScript: () -> String) {
        if (stackOp.value.running != null) return
        val up = MccCommand.StackUp(withMcp)
        stackOp.value = stackOp.value.copy(running = "Checking Termux…", message = null, error = false)
        scope.launch {
            val t = if (termux.value.ok) termux.value else probeTermuxNow(withDoctor = false)
            if (!t.ok) { stackOp.value = stackNow(up); return@launch }   // the same English reason as before
            val lines = mutableListOf<mcc.core.mcc.RaiseAll.Line>()
            stackOp.value = stackOp.value.copy(running = "Checking the bridge, MCC and Whisper…")
            refreshDoctorNow()
            when (val step = mcc.core.mcc.RaiseAll.bridgeStep(doctor.value.value, doctor.value.error)) {
                mcc.core.mcc.RaiseAll.Step.INSTALL, mcc.core.mcc.RaiseAll.Step.UPDATE -> {
                    val before = doctor.value.value?.bridgeVersion
                    stackOp.value = stackOp.value.copy(running = "Installing bridge ${MccClient.BUNDLED_BRIDGE}…")
                    bridgeOp.value = StackOp(running = "Installing bridge ${MccClient.BUNDLED_BRIDGE}…")
                    val b = installBridgeNow(bridgeScript())   // a good install runs the check again
                    lines += mcc.core.mcc.RaiseAll.bridgeLine(step, before, error = b.message?.takeIf { b.error })
                }
                else -> lines += mcc.core.mcc.RaiseAll.bridgeLine(step, doctor.value.value?.bridgeVersion, why = doctor.value.error)
            }
            val why = doctor.value.error
            lines += mcc.core.mcc.RaiseAll.mccLine(doctor.value.value)
            when (val step = mcc.core.mcc.RaiseAll.whisperStep(doctor.value.value)) {
                mcc.core.mcc.RaiseAll.Step.INSTALL -> {
                    whisperOp.value = StackOp(running = "Installing Whisper in Termux…")
                    val mirror = scope.launch { whisperOp.collect { w -> w.running?.let { stackOp.value = stackOp.value.copy(running = it) } } }
                    val w = try { installWhisperNow() } finally { mirror.cancel() }
                    lines += mcc.core.mcc.RaiseAll.whisperLine(step, error = w.message?.takeIf { w.error })
                }
                else -> lines += mcc.core.mcc.RaiseAll.whisperLine(step, why = why)
            }
            if (langs != null) {
                stackOp.value = stackOp.value.copy(running = "Checking vocabulary languages…")
                lines += langs()
            }
            stackOp.value = stackOp.value.copy(running = "Starting model" + if (withMcp) " and 8765" else "")
            val s = stackNow(up)
            s.message?.lines()?.filter { it.isNotBlank() }?.forEach { lines += mcc.core.mcc.RaiseAll.Line(it, failed = s.error) }
            stackOp.value = stackOp.value.copy(running = "Post-install diagnostics…")
            refreshDoctorNow()
            lines += mcc.core.mcc.RaiseAll.doctorLine(doctor.value.value, doctor.value.error)
            stackOp.value = StackOp(message = mcc.core.mcc.RaiseAll.summary(lines), error = mcc.core.mcc.RaiseAll.failed(lines), mcpByApp = s.mcpByApp)
        }
    }

    /** probes, replaceable in tests (the real ones talk to 127.0.0.1 only) */
    var mcpProbe: suspend () -> SvcState = { StatusProbe.mcp() }
    var llmProbe: suspend () -> SvcState = { StatusProbe.llm() }
    var mcpWaitSeconds = mcc.core.mcc.Direct.MCP_PROBE_SECONDS
    var llmWaitSeconds = mcc.core.mcc.Direct.LLM_PROBE_SECONDS

    private suspend fun waitFor(seconds: Int, label: String, probe: suspend () -> SvcState): Boolean {
        for (i in 0 until seconds) {
            if (probe().running) return true
            stackOp.value = stackOp.value.copy(running = "$label · waiting for a response, ${i + 1} of $seconds s")
            delay(1000)
        }
        return probe().running
    }

    /** bridge-less start: MCC 3.1.6 scripts through RUN_COMMAND (Direct), then a real port probe */
    private suspend fun directStack(cmd: MccCommand): StackOp {
        val parts = mutableListOf<String>()
        var bad = false
        val wantModel = cmd is MccCommand.ModelStart || cmd is MccCommand.StackUp
        val wantMcp = cmd is MccCommand.McpStart || (cmd as? MccCommand.StackUp)?.mcp == true
        val alias = (cmd as? MccCommand.ModelStart)?.alias ?: (cmd as? MccCommand.StackUp)?.alias ?: "fast"
        if (wantModel) {
            if (llmProbe().running) parts += "Model already running"
            else {
                stackOp.value = stackOp.value.copy(running = "Starting model ($alias) via mcc-model.sh…")
                when (val r = client.direct(MccCommand.ModelStartDirect(alias))) {
                    is MccResult.Fail -> { bad = true; parts += "Model · " + r.message + (r.detail?.let { "\n$it" } ?: "") }
                    is MccResult.Ok -> if (!r.value.ok) { bad = true; parts += mcc.core.mcc.Direct.explain("Model", r.value) }
                        else if (waitFor(llmWaitSeconds, "Model on 8080", llmProbe)) parts += "Model started"
                        else { bad = true; parts += mcc.core.mcc.Direct.llmNoAnswer(llmWaitSeconds) }
                }
            }
        }
        if (wantMcp) {
            if (mcpProbe().running) parts += "Server on 8765 already running"
            else {
                stackOp.value = stackOp.value.copy(running = "Starting read-only server on 8765 in Termux (mcc_mcp.py --read-only)…")
                when (val r = client.direct(MccCommand.McpStartDirect)) {
                    is MccResult.Fail -> { bad = true; parts += "Server on 8765 · " + r.message + (r.detail?.let { "\n$it" } ?: "") }
                    is MccResult.Ok -> if (!r.value.ok) { bad = true; parts += mcc.core.mcc.Direct.explain("Server on 8765", r.value) }
                        else if (waitFor(mcpWaitSeconds, "Server on 8765", mcpProbe)) parts += "Read-only server running on 8765"
                        else { bad = true; parts += mcc.core.mcc.Direct.mcpNoAnswer(mcpWaitSeconds) }
                }
            }
        }
        refreshStatusNow()
        return StackOp(message = parts.joinToString("\n"), error = bad, mcpByApp = wantMcp && !bad || stackOp.value.mcpByApp)
    }

    /** "Install model" (Whisper): mcc-whisper-setup.sh in Termux, with elapsed time as progress */
    val whisperOp = MutableStateFlow(StackOp())

    fun installWhisper() {
        if (whisperOp.value.running != null) return
        whisperOp.value = StackOp(running = "Installing Whisper in Termux…")
        scope.launch { installWhisperNow() }
    }

    /** the body of [installWhisper]; “Start all” runs it too and reads the result */
    private suspend fun installWhisperNow(): StackOp {
        val t = if (termux.value.ok) termux.value else probeTermuxNow(withDoctor = false)
        if (!t.ok) return StackOp(message = "Model not installed. Termux · ${t.title}." + (t.fix?.let { " $it" } ?: ""), error = true).also { whisperOp.value = it }
        val started = System.currentTimeMillis()
        val tick = scope.launch { while (isActive) { delay(5000)
            val min = (System.currentTimeMillis() - started) / 60000
            whisperOp.value = whisperOp.value.copy(running = "Installing Whisper · $min min elapsed. Build and download can take up to 30 min. See ~/mcc/state/whisper-setup.log") } }
        val r = try { client.direct(MccCommand.WhisperInstall) } finally { tick.cancel() }
        val op = when (r) {
            is MccResult.Fail -> StackOp(message = "Model not installed · " + r.message + (r.detail?.let { "\n$it" } ?: ""), error = true)
            is MccResult.Ok -> StackOp(message = mcc.core.mcc.Direct.explain("Whisper model", r.value), error = !r.value.ok)
        }
        whisperOp.value = op
        if (r is MccResult.Ok && r.value.ok) refreshDoctorNow()
        return op
    }

    /** stack-status through the bridge (knows whether 8765 was started by the app) */
    fun refreshStack() = scope.launch {
        if ("stack-status" !in bridgeCmdsFor("stack-status")) return@launch
        (client.stack(MccCommand.StackStatusCmd, settings.bridgeCmds) as? MccResult.Ok)?.value?.stack?.let { st ->
            status.value = Status(st.llm, st.mcp, System.currentTimeMillis())
            stackOp.value = stackOp.value.copy(mcpByApp = st.mcpByApp)
        }
    }

    companion object {
        const val ITEMS_RUNNING = "Updating list…"
        const val VOCAB_RUNNING = "Updating vocabulary…"
    }
}
