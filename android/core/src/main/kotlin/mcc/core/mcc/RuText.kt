package mcc.core.mcc

/** Normalise dashes in displayed and spoken text. */
object RuText {
    private val dashes = Regex("[\u2010\u2011\u2012\u2013\u2014\u2015\u2212]")

    fun clean(s: String): String = s.replace(dashes, "-")

    /** Accept MCC quadrant codes Q1 through Q4, their lowercase forms and "unsorted".
     *  Use lowercase labels from mcc.core.agenda.QuadrantNames in running text. */
    val QUADRANT = LinkedHashMap<String, String>().apply {
        mcc.core.agenda.QuadrantNames.CANON.forEach { (code, name) -> put(code.lowercase(), name.lowercase()) }
        put("unsorted", "unsorted")
    }
    val STATUS = mapOf(
        "pending" to "waiting", "queued" to "on phone", "cancelled" to "cancelled", "pushed" to "sent",
    )

    fun quadrant(q: String?) = q?.trim()?.takeIf { it.isNotEmpty() }?.let { QUADRANT[it.lowercase()] ?: it }
    fun quadrantCode(q: String?): String? = q?.trim()?.lowercase()?.takeIf { it in QUADRANT }
    fun status(s: String?) = s?.let { STATUS[it] ?: it } ?: "unknown"

    fun plural(n: Int, one: String, few: String, many: String): String = when (n) {
        1 -> one
        in 2..4 -> few
        else -> many
    }
}
