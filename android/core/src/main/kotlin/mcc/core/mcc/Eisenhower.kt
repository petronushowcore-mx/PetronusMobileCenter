package mcc.core.mcc

/**
 * Use a consistent priority order for task sections and filters. [LABELS] supplies the grouping labels from
 * QuadrantNames.
 */
object Eisenhower {
    val ORDER: List<String> = listOf("q1", "q3", "q2", "q4", "unsorted")

    /** chip / header labels in [ORDER] order */
    val LABELS: Map<String, String> = linkedMapOf(
        "q1" to "important and urgent", "q3" to "urgent but not important", "q2" to "important but not urgent",
        "q4" to "neither important nor urgent", "unsorted" to "unsorted",
    )

    fun rank(code: String?): Int = ORDER.indexOf(code ?: "unsorted").let { if (it < 0) ORDER.size else it }

    /**
     * The quadrant the app shows: the user's phone-local choice when set (MCC has no --quadrant yet),
     * else what MCC wrote, else "unsorted".
     */
    fun effective(item: CaptureItem, local: String?): String =
        local?.takeIf { it in ORDER } ?: RuText.quadrantCode(item.quadrant) ?: "unsorted"

    /**
     * Within a group, sort by task status and then newest first. Show local proposals directly after planned
     * items without counting them as planned.
     */
    val withinSection: Comparator<CaptureItem> = compareBy<CaptureItem> { statusRank(it.taskStatus) }
        .thenByDescending { it.created ?: "" }

    fun statusRank(s: TaskStatus?): Int = if (s == null) TaskStatus.ORDER.indexOf(TaskStatus.PLANNED) * 2 + 1 else TaskStatus.ORDER.indexOf(s) * 2

    /** sections in [ORDER] order (empty sections dropped), each sorted with [withinSection] */
    fun group(items: List<CaptureItem>, localOf: (String) -> String? = { null }): LinkedHashMap<String, List<CaptureItem>> {
        val by = items.groupBy { effective(it, localOf(it.id)) }
        val out = LinkedHashMap<String, List<CaptureItem>>()
        ORDER.forEach { q -> by[q]?.takeIf { it.isNotEmpty() }?.let { out[q] = it.sortedWith(withinSection) } }
        return out
    }
}
