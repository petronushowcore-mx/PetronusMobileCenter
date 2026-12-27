package mcc.core.ideas

import mcc.core.mcc.CaptureItem

/** One idea for the list: the MCC item (read-only) plus what the app keeps locally. */
data class IdeaView(val item: CaptureItem, val local: IdeaLocal) {
    val id get() = item.id
    /** local title if the user set one, else MCC's summary, else the text */
    val title: String get() = local.title ?: item.summary ?: item.text
    /** effective quadrant: phone-local choice, else MCC's, else "unsorted" */
    val quadrantCode: String get() = mcc.core.mcc.Eisenhower.effective(item, local.quadrant)
}

/** Null accepts every value. [NOT_SET] restricts the result to ideas missing that value. */
data class IdeaFilter(
    val horizon: String? = null,
    val type: String? = null,
    val quadrant: String? = null,
    val sort: Sort = Sort.NEWEST,
) {
    enum class Sort(val ru: String) { NEWEST("newest first"), OLDEST("oldest first"), QUADRANT("by quadrant") }

    val active: Boolean get() = horizon != null || type != null || quadrant != null

    /** v0.5: number of active filters for the compact row (the sort order is not a filter) */
    val activeCount: Int get() = listOf(horizon, type, quadrant).count { it != null }

    /** Short labels for the active filters. */
    fun summary(types: List<IdeaType>): List<String> = buildList {
        quadrant?.let { add(mcc.core.mcc.Eisenhower.LABELS[it] ?: it) }
        horizon?.let { h -> add(if (h == NOT_SET) "no time horizon" else IdeaHorizon.parse(h)?.ru ?: h) }
        type?.let { t -> add(if (t == NOT_SET) "no type" else types.firstOrNull { it.code == t }?.ru ?: t) }
    }

    fun matches(v: IdeaView): Boolean =
        match(horizon, v.local.horizon?.code) && match(type, v.local.type) && match(if (quadrant == "unsorted") NOT_SET else quadrant, v.quadrantCode.takeIf { it != "unsorted" })

    fun apply(list: List<IdeaView>): List<IdeaView> {
        val f = list.filter { matches(it) }
        return when (sort) {
            Sort.NEWEST -> f.sortedByDescending { it.item.created ?: "" }
            Sort.OLDEST -> f.sortedBy { it.item.created ?: "" }
            Sort.QUADRANT -> f.sortedWith(compareBy<IdeaView> { mcc.core.mcc.Eisenhower.rank(it.quadrantCode) }
                .thenByDescending { it.item.created ?: "" })
        }
    }

    companion object {
        const val NOT_SET = "_not_set"
        /** the user's priority order (one constant for the whole app) */
        val QUAD_ORDER get() = mcc.core.mcc.Eisenhower.ORDER
        private fun match(want: String?, have: String?) = when (want) {
            null -> true
            NOT_SET -> have == null
            else -> want == have
        }
    }
}

/** Task filters include waiting for a response and a single quadrant. */
data class TaskFilter(val answerOnly: Boolean = false, val quadrant: String? = null) {
    val activeCount: Int get() = (if (answerOnly) 1 else 0) + (if (quadrant != null) 1 else 0)
    fun summary(): List<String> = buildList {
        if (answerOnly) add("awaiting a reply")
        quadrant?.let { add(mcc.core.mcc.Eisenhower.LABELS[it] ?: it) }
    }
    fun matches(item: CaptureItem, quadrantOf: (CaptureItem) -> String): Boolean =
        (!answerOnly || item.needsAnswer) && (quadrant == null || quadrantOf(item) == quadrant)
}
