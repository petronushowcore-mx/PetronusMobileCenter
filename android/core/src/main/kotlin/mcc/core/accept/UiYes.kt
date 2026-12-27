package mcc.core.accept

import mcc.core.termux.TermuxCommand
import mcc.core.termux.TermuxPaths

/**
 * Only a button or an exact phrase from the app chat can approve a proposal. Keyboard and push-to-talk
 * use [decide] with the same closed vocabulary [UiConsent.YES]. Ask again on ambiguity, uncertain recognition or
 * a changed proposal hash. Require an open question and a unique target, selected by card or explicit ID. One
 * approval applies once, even after retries. Reject or cancel with a negative answer. Allow revocation until the
 * writer applies the approval. Show the accepted title via [acceptedText]. The UI journal stores the input
 * source and at most [PHRASE_MAX] characters, outside capture and the vault. Sign [UiRecord.canonical] in
 * Android Keystore and send only the public key via stdin. Pairing remains pending until the owner checks
 * [UiSig.code] in Termux and confirms it.
 */
object UiYes {
    const val FORMAT = "mcc-app-accept-2"
    const val PHRASE_MAX = 40
    const val BRIDGE_CMD = "accept-ui"
    const val PAIR_CMD = "accept-ui-pair"
    const val OK_MARK = "accept-ui-ok id="
    /** The bridge already holds an approval for this task and hash. Do not add a duplicate journal entry. */
    const val DUP_MARK = "accept-ui-dup id="
    /** A withdrawal after application has no effect. */
    const val APPLIED_MARK = "accept-ui-applied id="
    /** Only the owner runs this, by hand in Termux, with the code from the app screen; the app never sends it */
    const val CONFIRM_CMD = "accept-ui-confirm"

    enum class Source(val wire: String) { BUTTON("button"), CHAT_UI("chat_ui") }
    enum class Input(val wire: String) { BUTTON("button"), KEYBOARD("keyboard"), VOICE("voice") }
    enum class Action(val wire: String) { APPROVE("approve"), REJECT("reject"), REVOKE("revoke") }

    /** an Agenda proposal as the card shows it: task, revision, and the sha (content_digest) of that revision */
    data class Proposal(val taskId: String, val revisionId: String, val sha: String, val title: String)

    /** what the owner typed / said in the chat UI, or the button he pressed on a card */
    data class UserInput(val text: String, val source: Source, val input: Input, val confidence: Float? = null) {
        init { require((source == Source.BUTTON) == (input == Input.BUTTON)) { "A button source requires button input" } }
    }

    sealed class Decision {
        /** Bind the decision to one proposal and the exact hash shown to the owner. */
        data class Approve(val proposal: Proposal, val phrase: String) : Decision()
        data class Reject(val proposal: Proposal, val phrase: String) : Decision()
        /** No decision recorded. Show [text] again with the possible [candidates]. */
        data class ReAsk(val text: String, val candidates: List<Proposal> = emptyList()) : Decision()
        /** The proposal already has a decision for this hash. Stay on the same proposal. */
        data class Already(val proposal: Proposal) : Decision()
        /** Treat chat as ordinary input when no approval question is open. */
        object NotApproval : Decision()
        /** Ignore a second tap or reply while a previous answer is on its way to Termux. */
        object Busy : Decision()
    }

    const val ASK_AGAIN = "I couldn't tell. Answer yes or no."
    const val ASK_WHICH = "Which proposal? No approval has been recorded."
    const val ASK_CHANGED = "The proposal changed after the question. Review the new version and answer again."

    /**
     * @param asked the open approval questions (the proposal at the sha shown when it was asked), newest last
     * @param current the proposals as they are now (fresh from MCC): the sha the owner was asked about must still be the sha
     * @param explicitId the task id of the card the input belongs to (the button is always on one card), or null
     * @param decided (taskId, sha) pairs that already have a decision
     */
    fun decide(inp: UserInput, asked: List<Proposal>, current: List<Proposal>, explicitId: String? = null,
               decided: Set<Pair<String, String>> = emptySet()): Decision {
        if (asked.isEmpty()) return Decision.NotApproval                                  // No open question.
        val target = when {
            explicitId != null -> asked.lastOrNull { it.taskId == explicitId } ?: return Decision.NotApproval
            asked.size == 1 -> asked.single()
            else -> return Decision.ReAsk(ASK_WHICH, asked)                               // The target is ambiguous.
        }
        val now = current.firstOrNull { it.taskId == target.taskId }
        if (now == null || now.sha != target.sha || now.revisionId != target.revisionId) return Decision.ReAsk(ASK_CHANGED)   // The proposal changed.
        if ((target.taskId to target.sha) in decided) return Decision.Already(target)   // A decision already exists.
        val phrase = if (inp.source == Source.BUTTON) "" else inp.text.trim()
        val kind = if (inp.source == Source.BUTTON) UiConsent.Kind.YES else UiConsent.classify(inp.text, inp.confidence)
        return when (kind) {
            UiConsent.Kind.YES -> Decision.Approve(target, phrase)
            UiConsent.Kind.NO -> Decision.Reject(target, phrase)
            UiConsent.Kind.UNCLEAR -> Decision.ReAsk(ASK_AGAIN)                           // Ask for an explicit answer.
        }
    }

    /** Acceptance message for the selected proposal. */
    fun acceptedText(title: String) = "Accepted · $title"
    fun rejectedText(title: String) = "Rejected · $title"
    fun revokedText(title: String) = "Approval withdrawn · $title"
    /** Report the applied state when withdrawal comes too late. */
    fun alreadyAppliedText(title: String) = "Already applied · $title. Approval cannot be withdrawn."
    /** The bridge has already accepted this task and hash. */
    fun dupText(title: String) = "Already approved · $title. It will only be applied once."

    /** Cap the single-line phrase after filtering Cf/Cc/Zl/Zp characters and fillers. */
    fun capPhrase(s: String): String = UiPhraseFilter.clean(s).trim().take(PHRASE_MAX)

    fun record(d: Decision, source: Source, input: Input, id: String, at: Long): UiRecord = when (d) {
        is Decision.Approve -> UiRecord(id, Action.APPROVE, source, input, d.proposal.taskId, d.proposal.revisionId, d.proposal.sha, capPhrase(d.phrase), at, "")
        is Decision.Reject -> UiRecord(id, Action.REJECT, source, input, d.proposal.taskId, d.proposal.revisionId, d.proposal.sha, capPhrase(d.phrase), at, "")
        else -> throw IllegalArgumentException("Only yes or no can be recorded")
    }

    /** The card button can withdraw an approval before the writer applies it. */
    fun revoke(of: UiRecord, id: String, at: Long): UiRecord {
        require(of.action == Action.APPROVE) { "Only approvals can be withdrawn" }
        return UiRecord(id, Action.REVOKE, Source.BUTTON, Input.BUTTON, of.taskId, of.revisionId, of.sha, "", at, of.id)
    }
}

/** Match the entire phrase after case folding and trimming spaces and final punctuation. */
object UiConsent {
    val YES: List<String> = listOf("yes")
    /** Negative answers cancel the request. */
    val NO: List<String> = listOf("no", "cancel")
    /** Below this the recogniser is unsure -> ask back (null = keyboard, exact text) */
    const val MIN_CONFIDENCE = 0.8f

    enum class Kind { YES, NO, UNCLEAR }

    /**
     * With no recognition confidence score, show a confirmation button for an exact match and count only
     * the button press. Otherwise ask again.
     */
    fun confirmCard(text: String, confidence: Float?): Kind? =
        if (confidence != null) null else classify(text, null).takeIf { it != Kind.UNCLEAR }

    fun normalize(s: String): String = s.trim().lowercase().trimEnd('.', '!').trim()

    fun classify(text: String, confidence: Float? = null): Kind {
        val raw = text.trim()
        if (raw.isEmpty() || raw.length > UiYes.PHRASE_MAX || '?' in raw) return Kind.UNCLEAR
        if (confidence != null && !(confidence >= MIN_CONFIDENCE)) return Kind.UNCLEAR
        val n = normalize(raw)
        return when (n) {
            in YES -> Kind.YES
            in NO -> Kind.NO
            else -> Kind.UNCLEAR
        }
    }
}

/** one UI decision as the bridge journals it; sig = ECDSA P-256 of [canonical] by the app's Keystore key */
data class UiRecord(val id: String, val action: UiYes.Action, val source: UiYes.Source, val input: UiYes.Input,
                    val taskId: String, val revisionId: String, val sha: String, val phrase: String, val at: Long, val ref: String) {
    init {
        require(Regex("[0-9a-f]{32}").matches(id)) { "id" }
        require(Regex("[0-9a-f]{64}").matches(sha)) { "sha" }
        require(phrase.length <= UiYes.PHRASE_MAX) { "phrase" }
        require((source == UiYes.Source.CHAT_UI) == phrase.isNotBlank()) { "A phrase is required for chat input only" }
    }
    /** The first line names the format. The remaining lines encode the record in the order expected by the bridge. */
    fun canonical(): String = listOf(UiYes.FORMAT, UiYes.FORMAT, id, action.wire, source.wire, input.wire, taskId, revisionId, sha,
        phrase, at.toString(), ref).joinToString("\n")

    /** Encode the low-s signature r||s as 128 hexadecimal characters. */
    fun sig(signer: UiSigner): String = UiSig.sign(signer, canonical().toByteArray(Charsets.UTF_8))

    fun bridgeArgs(sig: String): List<String> = listOf("--id=$id", "--action=${action.wire}", "--source=${source.wire}",
        "--input=${input.wire}", "--task=$taskId", "--revision=$revisionId", "--sha=$sha",
        "--phrase-hex=" + phrase.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }, "--at=$at", "--ref=$ref", "--sig=$sig")

    fun command(bridge: String, sig: String) = TermuxCommand(TermuxPaths.PYTHON, listOf(bridge, UiYes.BRIDGE_CMD) + bridgeArgs(sig),
        label = "MCC approval from app", kind = UiYes.BRIDGE_CMD, mutating = true, timeoutMs = 30_000L)
}

/** Listen for a single utterance after each tap. The microphone stays off until the next tap. */
class MicPress {
    var listening: Boolean = false
        private set
    /** the user pressed the mic: true = start ONE recognition now */
    fun press(): Boolean { if (listening) return false; listening = true; return true }
    /** the recogniser returned (result, error or cancel): the mic is off until the next press */
    fun done() { listening = false }
}

/** Approval status displayed on the card. */
enum class CardYes(val ru: String) { INBOX("in inbox"), YES("yes"), AT_WRITER("with writer"), APPLIED("applied"), REVOKED("withdrawn"), REJECTED("rejected") }

object UiYesStatus {
    /**
     * @param local the app's own last decision for this proposal (null = none) and whether the bridge confirmed it
     * @param applied MCC already applied an acceptance (task planned / proposal accepted)
     */
    fun of(local: UiRecord?, delivered: Boolean, applied: Boolean): CardYes = when {
        applied -> CardYes.APPLIED
        local == null -> CardYes.INBOX
        local.action == UiYes.Action.REVOKE -> CardYes.REVOKED
        local.action == UiYes.Action.REJECT -> CardYes.REJECTED
        delivered -> CardYes.AT_WRITER
        else -> CardYes.YES
    }
    /** Revoke only while the writer has not applied it */
    fun canRevoke(s: CardYes) = s == CardYes.YES || s == CardYes.AT_WRITER
}
