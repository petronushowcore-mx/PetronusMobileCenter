package mcc.core.accept

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import mcc.core.termux.RunOutcome
import mcc.core.termux.TermuxCommand
import mcc.core.termux.TermuxPaths
import mcc.core.termux.TermuxRunner
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [ask] opens a proposal. [UiYes.decide] evaluates a card button or a keyboard or voice reply in [chat].
 * Only approval, rejection and withdrawal create records. A non-exportable Keystore key signs them, and the
 * paired bridge journals them through accept-ui. Keep these out of the vault and capture. Failed delivery leaves
 * no record. Disable all answer controls during delivery.
 */
class UiYesService(private val runner: TermuxRunner, private val bridge: String, private val signer: () -> UiSigner,
                   private val ids: () -> String, private val now: () -> Long) {
    /** the app's last answer for a proposal - kept ONLY after the bridge returned its OK mark (fail-closed: a failed or unconfirmed
     *  delivery leaves no local record). [appliedKnown] means the bridge reports that MCC already applied the approval. */
    data class Local(val record: UiRecord, val title: String, val appliedKnown: Boolean = false)
    /** Pairing details from Termux. [state] is pending or confirmed. [code] identifies the app key. */
    data class Pairing(val state: String, val code: String)

    private val _asked = MutableStateFlow<List<UiYes.Proposal>>(emptyList())
    val asked: StateFlow<List<UiYes.Proposal>> = _asked
    private val _local = MutableStateFlow<Map<String, Local>>(emptyMap())
    val local: StateFlow<Map<String, Local>> = _local
    private val _message = MutableStateFlow<String?>(null)
    /** Show acceptance, the repeated question or the previous decision. */
    val message: StateFlow<String?> = _message
    private val _candidates = MutableStateFlow<List<UiYes.Proposal>>(emptyList())
    /** Possible targets of an ambiguous answer. */
    val candidates: StateFlow<List<UiYes.Proposal>> = _candidates
    private val flight = AtomicBoolean(false)
    private val _busy = MutableStateFlow(false)
    /** Disable answers and withdrawal while delivery is in progress. */
    val busy: StateFlow<Boolean> = _busy
    private val _pairing = MutableStateFlow<Pairing?>(null)
    /** The pairing state + the code to compare in Termux (null = not asked yet) */
    val pairing: StateFlow<Pairing?> = _pairing

    /** Open an approval question. Without an open question, an affirmative answer carries no consent. */
    fun ask(p: UiYes.Proposal) { _asked.value = _asked.value.filter { it.taskId != p.taskId } + p }
    fun close(taskId: String) { _asked.value = _asked.value.filter { it.taskId != taskId } }

    /**
     * Track approvals by proposal hash. Withdrawal releases the hash. Rejection closes the question until a new
     * one opens.
     */
    fun decided(): Set<Pair<String, String>> = _local.value.values
        .filter { it.record.action == UiYes.Action.APPROVE }.map { it.record.taskId to it.record.sha }.toSet()

    fun status(taskId: String, applied: Boolean): CardYes = _local.value[taskId].let {
        UiYesStatus.of(it?.record, it != null, applied || it?.appliedKnown == true)
    }

    /** The app's own short code (what the owner must see in Termux too) */
    fun ownCode(): String = UiSig.code(signer().publicPoint())

    /** Return [UiYes.Decision.Busy] if another tap or phrase arrives while delivery is in progress. */
    private suspend fun <T> single(busyValue: T, block: suspend () -> T): T {
        if (!flight.compareAndSet(false, true)) return busyValue
        _busy.value = true
        try { return block() } finally { _busy.value = false; flight.set(false) }
    }

    suspend fun button(p: UiYes.Proposal, current: List<UiYes.Proposal>, yes: Boolean = true): UiYes.Decision = single(UiYes.Decision.Busy) {
        // Treat the No button as a negative answer and record its button source without a phrase.
        val inp = if (yes) UiYes.UserInput("", UiYes.Source.BUTTON, UiYes.Input.BUTTON)
                  else UiYes.UserInput("no", UiYes.Source.CHAT_UI, UiYes.Input.KEYBOARD)
        val d = UiYes.decide(inp, _asked.value, current, p.taskId, decided())
        act(d, UiYes.Source.BUTTON, UiYes.Input.BUTTON, "")
    }

    suspend fun chat(text: String, input: UiYes.Input, confidence: Float?, current: List<UiYes.Proposal>, explicitId: String? = null): UiYes.Decision {
        require(input != UiYes.Input.BUTTON)
        return single(UiYes.Decision.Busy) {
            val d = UiYes.decide(UiYes.UserInput(text, UiYes.Source.CHAT_UI, input, confidence), _asked.value, current, explicitId, decided())
            act(d, UiYes.Source.CHAT_UI, input, null)
        }
    }

    /** Allow withdrawal before application. The bridge reports when application has already finished. */
    suspend fun revoke(taskId: String, applied: Boolean): Boolean = single(false) {
        val l = _local.value[taskId]
        if (l == null || !UiYesStatus.canRevoke(UiYesStatus.of(l.record, true, applied || l.appliedKnown)) || l.record.action != UiYes.Action.APPROVE) {
            _message.value = "There is no pending approval to withdraw."; false
        } else {
            val rv = UiYes.revoke(l.record, ids(), now())
            when (send(rv)) {
                Sent.OK -> {
                    _local.value = _local.value + (taskId to Local(rv, l.title))
                    _message.value = UiYes.revokedText(l.title); true
                }
                Sent.APPLIED -> {
                    _local.value = _local.value + (taskId to l.copy(appliedKnown = true))
                    _message.value = UiYes.alreadyAppliedText(l.title); false
                }
                else -> false
            }
        }
    }

    private suspend fun act(d: UiYes.Decision, src: UiYes.Source, input: UiYes.Input, forcePhrase: String?): UiYes.Decision {
        _candidates.value = emptyList()
        when (d) {
            is UiYes.Decision.Approve, is UiYes.Decision.Reject -> {
                val dd = if (forcePhrase == null) d else if (d is UiYes.Decision.Approve) d.copy(phrase = forcePhrase)
                         else (d as UiYes.Decision.Reject).copy(phrase = forcePhrase)
                val rec = UiYes.record(dd, src, input, ids(), now())
                val p = if (d is UiYes.Decision.Approve) d.proposal else (d as UiYes.Decision.Reject).proposal
                when (send(rec)) {
                    Sent.OK -> {}
                    Sent.DUP -> { close(p.taskId); _message.value = UiYes.dupText(p.title); return UiYes.Decision.Already(p) }
                    else -> return d
                }
                _local.value = _local.value + (p.taskId to Local(rec, p.title))
                close(p.taskId)
                _message.value = if (d is UiYes.Decision.Approve) UiYes.acceptedText(p.title) else UiYes.rejectedText(p.title)
            }
            is UiYes.Decision.ReAsk -> { _message.value = d.text; _candidates.value = d.candidates }
            is UiYes.Decision.Already -> _message.value = "Already accepted · ${d.proposal.title}. It will only be applied once."
            UiYes.Decision.NotApproval -> _message.value = NOT_A_QUESTION
            UiYes.Decision.Busy -> {}
        }
        return d
    }

    private enum class Sent { OK, DUP, APPLIED, FAIL }

    /**
     * Check every key code in an OK response against the app's code. A missing or mismatched code
     * invalidates pairing and the record. Check DUP and APPLIED codes when present. On delivery failure clear
     * the cache and query pairing again if Termux responded. This detects a replaced key but cannot protect
     * against a process rewriting the bridge under the Termux UID.
     */
    private suspend fun send(rec: UiRecord): Sent {
        if (!pair()) return Sent.FAIL
        val own = ownCode()
        val o = runner.run(rec.command(bridge, rec.sig(signer())))
        val out = (o as? RunOutcome.Completed)?.result?.takeIf { it.exitCode == 0 }?.stdout.orEmpty()
        val sent = when {
            out.contains(UiYes.OK_MARK + rec.id) -> Sent.OK
            out.contains(UiYes.DUP_MARK + rec.id) -> Sent.DUP
            out.contains(UiYes.APPLIED_MARK + rec.id) -> Sent.APPLIED
            else -> Sent.FAIL
        }
        if (sent != Sent.FAIL) {
            val codes = CODE.findAll(out).map { it.groupValues[1] }.toSet()        // every code in the answer, not only the first
            if (codes == setOf(own) || (codes.isEmpty() && sent != Sent.OK)) return sent
            val got = codes.firstOrNull { it != own }
            _pairing.value = null
            _message.value = if (got == null) "Approval was not recorded. The bridge did not return a key code. The app code is $own. Try again."
                else otherKeyText(got, own)
            return Sent.FAIL
        }
        val failed = "Approval was not recorded. " + reason(o) + ". Nothing was accepted. Try again."
        _pairing.value = null
        if (o !is RunOutcome.Completed || pair()) _message.value = failed      // the same key is still confirmed: the plain failure
        return Sent.FAIL
    }

    /** Send the public key to Termux on stdin. The owner must confirm the same code there. */
    private suspend fun pair(): Boolean {
        if (_pairing.value?.state == "confirmed") return true
        val pub = signer().publicPoint()
        val own = UiSig.code(pub)
        val o = runner.run(TermuxCommand(TermuxPaths.PYTHON, listOf(bridge, UiYes.PAIR_CMD, "--pub-stdin"), stdin = UiSig.hex(pub) + "\n",
            label = "MCC public approval key", kind = UiYes.PAIR_CMD, mutating = true, timeoutMs = 30_000L))
        val out = (o as? RunOutcome.Completed)?.result?.stdout.orEmpty()
        val state = PAIRED.find(out)?.groupValues?.get(1)
        val code = CODE.find(out)?.groupValues?.get(1)
        val rc0 = o is RunOutcome.Completed && o.result.exitCode == 0
        when {
            rc0 && state == "confirmed" && code == own -> { _pairing.value = Pairing("confirmed", own); return true }
            rc0 && state == "pending" && code == own -> {
                _pairing.value = Pairing("pending", own)
                _message.value = pendingText(own, bridge)
            }
            code != null && code != own -> {
                _pairing.value = null
                _message.value = otherKeyText(code, own)
            }
            else -> _message.value = "Could not send the approval key to Termux. " + reason(o) + ". Nothing was accepted."
        }
        return false
    }

    private fun reason(o: RunOutcome) = when (o) {
        is RunOutcome.Completed -> "The bridge returned code ${o.result.exitCode}"
        is RunOutcome.NotDelivered -> o.reason
        RunOutcome.TimedOut -> "No response from Termux"
    }

    companion object {
        const val NOT_A_QUESTION = "There is no approval question right now. Open the proposal and tap Approve."
        private val PAIRED = Regex("\"paired\"\\s*:\\s*\"(pending|confirmed)\"")
        private val CODE = Regex("\"code\"\\s*:\\s*\"([0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4})\"")
        /** One-time pairing steps on the phone. */
        fun otherKeyText(code: String, own: String) = "Termux uses a different approval key (code $code). The app code is $own. Nothing was accepted. " +
            "You can only reset an unfamiliar key manually in Termux."
        fun pendingText(code: String, bridge: String) = "Pair approval keys. Check the app code $code in Termux and confirm " +
            "with python $bridge ${UiYes.CONFIRM_CMD} --code=$code . Approvals are disabled until you verify the code in Termux."
    }
}
