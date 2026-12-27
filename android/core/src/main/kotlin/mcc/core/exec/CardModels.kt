package mcc.core.exec

/**
 * v0.6.2: the meaning card mcc-card-1 of MCC 3.1.9 (`mcc-exec.sh card <id> --json`). The app only shows what MCC
 * wrote and sends the user's answers; it never changes the raw text, facts or tasks and never guesses.
 */
data class Span(val start: Int?, val end: Int?, val quote: String)
data class QPart(val kind: String, val count: String)
data class Quantity(val total: String?, val unit: String?, val parts: List<QPart>, val remainderCount: String?, val remainderNote: String?) {
    /** Summarise totals, named groups and unspecified items. */
    fun ru(): String = buildString {
        if (total != null) append("total ").append(total).append(unit?.let { " $it" } ?: "")
        if (parts.isNotEmpty()) { if (isNotEmpty()) append(": "); append(parts.joinToString(", ") { it.count + " " + it.kind }) }
        if (remainderCount != null) { if (isNotEmpty()) append("; "); append(remainderNote ?: "unspecified").append(": ").append(remainderCount) }
    }
}
data class CardFact(val id: String, val text: String, val quantity: Quantity?, val needsClarification: Boolean, val spans: List<Span>)
data class CardGroup(val name: String, val facts: List<CardFact>, val id: String? = null)
data class CardItem(val id: String, val name: String, val quantity: Quantity?, val spans: List<Span>)
data class CardTask(
    val id: String, val n: Int?, val title: String, val items: List<CardItem>, val priorityWords: List<String>,
    val quadrant: String?, val targetAgent: String?, val needsClarification: Boolean, val after: List<String>, val spans: List<Span>,
)
data class Clarification(
    val id: String, val kind: String, val question: String, val options: List<String>, val spans: List<Span>,
    val blocks: List<String>, val answerText: String?, val answerOption: Int?, val status: String,
    val answeredAt: String?, val answeredDisplay: String?, val reason: String?,
    /** MCC 3.1.9: the producer's own name of the kind when it differs (examples include misheard, unclear, quantity_remainder) */
    val kindGiven: String? = null,
    /** who asked: mcc (MCC's own checks), composer, reader, splitter, ... (MCC's `by`; a list is joined with +) */
    val askedBy: String? = null,
    /** 0.6.2.1 (MCC 3.1.9.1): `asked_by` as a list, a merged question of two roles (["reader", "splitter"]) */
    val askedByList: List<String> = emptyList(),
    /** agreement of the roles: both, reader_only, splitter_only, ... (shown as is when unknown) */
    val agreement: String? = null,
    /** the roles' own kind names, e.g. ["misheard", "unclear"] */
    val kinds: List<String> = emptyList(),
    /** the second role's wording of the same question */
    val otherQuestion: OtherQuestion? = null,
    /** 1-based option numbers that x_mccpipe.options_not_in_text marks (same id, same place, same text) */
    val notInText: Set<Int> = emptySet(),
) {
    val open: Boolean get() = status != "answered"
    val kindRu: String get() = (CardLabels.KIND_RU[kind] ?: kind) +
        (kindGiven?.takeIf { it != kind }?.let { g -> " (" + (CardLabels.KIND_RU[g] ?: g) + ")" } ?: "")
    /** the roles that asked; a list wins, else MCC's `by` (split on +) */
    val askers: List<String> get() = askedByList.ifEmpty { askedBy?.split("+")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList() }
    val askedByRu: String? get() = askers.takeIf { it.isNotEmpty() }?.joinToString(", ") { CardLabels.ASKED_RU[it] ?: it }
    /** Name the roles that asked the question. */
    val askedLineRu: String? get() = askedByRu?.let { (if (askers.size > 1) "asked by both · " else "asked by · ") + it }
    val agreementRu: String? get() = agreement?.let { "agreement · " + (CardLabels.AGREEMENT_RU[it] ?: it) }
    /** the roles' kind names when they say more than [kindRu] */
    val kindsRu: String? get() = kinds.filter { it != kind && it != kindGiven }.distinct()
        .takeIf { it.isNotEmpty() }?.joinToString(", ") { CardLabels.KIND_RU[it] ?: it }?.let { "types by role · $it" }
    fun optionNotInText(index1: Int): Boolean = index1 in notInText
}
data class OtherQuestion(val by: String?, val kind: String?, val question: String) {
    val ru: String get() = "question " + (by?.let { CardLabels.ASKED_RU[it] ?: it } ?: "second role") + ": " + question
}
/** 0.6.2.1 (MCC 3.1.9.1): a bucket - words that are on purpose neither a task nor a fact (framing, idea_on_phone, declined) */
data class CardBucket(val name: String, val spans: List<Span>, val id: String? = null) {
    val nameRu: String get() = CardLabels.BUCKET_RU[name] ?: name
}
data class CardEvent(val at: String?, val event: String, val display: String?, val text: String)
data class CardChecks(val ok: Boolean, val words: Int?, val uncovered: Int, val openClarifications: Int)
data class MeaningCard(
    val format: String, val captureId: String, val rawText: String, val rawSha256: String?, val punctuatedText: String?,
    val punctState: String?, val punctReason: String?, val producedKind: String?, val producedModel: String?,
    val gist: String?, val deadlineText: String?, val groups: List<CardGroup>, val tasks: List<CardTask>,
    val clarifications: List<Clarification>, val checks: CardChecks?, val warnings: List<String>,
    val history: List<CardEvent>, val createdDisplay: String?,
    val buckets: List<CardBucket> = emptyList(),
    /** Optional suggestions and suggestion status supplied by the card service. */
    val suggestions: List<CardSuggestion> = emptyList(), val suggest: String? = null,
) {
    /** open clarifications first (they are shown at the top), answered after, each in MCC's order */
    val clarificationsTopFirst: List<Clarification> get() = clarifications.filter { it.open } + clarifications.filter { !it.open }
    val openCount: Int get() = clarifications.count { it.open }
}
/** `card` / `card-answer` / `card-compose` reply: card null = MCC has no card for this record yet */
data class CardReply(val captureId: String?, val card: MeaningCard?, val cardHistoryCount: Int, val rawText: String?,
                     val punctuatedText: String?, val composeError: String?, val answeredDisplay: String?)

object CardLabels {
    val KIND_RU = mapOf(
        "contradiction" to "contradiction", "implausible" to "implausible", "unclear_word" to "unclear word",
        "missing_quantity" to "missing quantity", "ambiguous_ref" to "unclear subject", "uncovered" to "omitted from card",
        // Map external labels to MCC kinds and preserve the original name in kind_given.
        "misheard" to "recognition error", "unclear" to "unclear", "quantity_remainder" to "remaining quantity",
    )
    val ASKED_RU = mapOf("mcc" to "MCC check", "composer" to "MCC editor", "reader" to "reader", "splitter" to "splitter",
        "server_model" to "server model", "baseline_composer" to "MCC editor")
    val PUNCT_RU = mapOf(
        "ok" to "punctuation added", "mismatch" to "punctuation rejected because words changed", "off" to "punctuation disabled",
        "unavailable" to "model unavailable, showing raw text", "error" to "error, showing raw text", "not_run" to "punctuation not attempted",
        "skipped" to "punctuation unnecessary",
    )
    /** MCC 3.1.9 punct.reason codes in words (an unknown code is shown as is) */
    val PUNCT_REASON_RU = mapOf(
        "punct.skipped.typed" to "typed text", "punct.skipped.already" to "already punctuated",
        "punct.skipped.short" to "short text", "punct.mismatch" to "model changed the words",
    )
    fun punctRu(state: String?, reason: String?): String =
        (PUNCT_RU[state] ?: state ?: "no data") + (reason?.let { " (" + (PUNCT_REASON_RU[it] ?: it) + ")" } ?: "")
    val PRODUCED_RU = mapOf("baseline_composer" to "basic MCC editor", "server_model" to "server model", "splitter" to "splitter",
        "rules_only" to "MCC rules only (no model)")
    const val OTHER_ANSWER = "Your own answer"
    val AGREEMENT_RU = mapOf("both" to "both asked", "reader_only" to "reader only", "splitter_only" to "splitter only")
    val BUCKET_RU = mapOf("framing" to "system speech", "idea_on_phone" to "idea for phone", "declined" to "rejected", "context" to "context")
    const val NOT_IN_TEXT = "missing from text"
}
