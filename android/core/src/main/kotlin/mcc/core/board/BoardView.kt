package mcc.core.board

import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import mcc.core.agenda.DecisionItem
import mcc.core.agenda.OurAgendaItem
import mcc.core.mcc.RuText

/** 0.8.24: how the cards of a window are grouped. The choice is the user's and is kept between launches. */
enum class BoardGrouping(val code: String, val label: String) {
    PRODUCT("product", "By product"), CHAT("chat", "By chat"), NONE("none", "No grouping");

    companion object {
        /** an unknown or missing code is the grouping the board always had */
        fun parse(code: String?): BoardGrouping = entries.firstOrNull { it.code == code } ?: PRODUCT
    }
}

/** An empty filter accepts every card. */
data class BoardFilter(val search: String = "", val product: String? = null, val chat: String? = null, val mine: Boolean = false) {
    /** Active filter count for the filter badge and Reset control. */
    val activeCount: Int get() = listOf(search.isNotBlank(), product != null, chat != null, mine).count { it }
}

/** Grouping and filters selected in the view panel. */
data class BoardLook(val grouping: BoardGrouping = BoardGrouping.PRODUCT, val filter: BoardFilter = BoardFilter()) {
    /** Update saved chat filters after a registry rename, preserving other filters. */
    fun renamed(registry: List<mcc.core.agenda.ChatName>): BoardLook {
        val now = mcc.core.agenda.ChatName.current(filter.chat, registry)
        return if (now == filter.chat) this else copy(filter = filter.copy(chat = now))
    }
}

/** 0.8.25: the numbers of the one row on the very top of the board */
data class BoardSummary(val total: Int, val inWork: Int, val paused: Int, val waits: Int, val unsorted: Int)

/** Return groups for user cards. Automatic cards belong on the Automation screen. */
object BoardView {
    const val NO_PRODUCT = "No product"
    const val NO_CHAT = "No chat"
    const val WITHHELD = "Hidden on phone"

    /** the products of an item, each once, by name; a withheld item names none */
    fun products(item: OurAgendaItem): List<String> = if (item.withheld) emptyList()
        else (listOfNotNull(item.product) + item.products).filter { it.isNotBlank() }.distinct().sorted()

    /** the chat that leads an item; a blank name is no chat, and a withheld item names none */
    fun chat(item: OurAgendaItem): String? = if (item.withheld) null else item.chat?.takeIf { it.isNotBlank() }

    /** whether the filter lets the item through. The search looks into the task's text and what stands next to it on
     *  the card (chat, executor, anchor, products); of a withheld item it sees only the words the board shows. */
    fun passes(item: OurAgendaItem, filter: BoardFilter): Boolean {
        if (filter.product != null && filter.product !in products(item)) return false
        if (filter.chat != null && chat(item) != filter.chat) return false
        if (filter.mine && item.waitsForMe != true) return false
        val words = filter.search.trim()
        if (words.isEmpty()) return true
        val texts = if (item.withheld) listOf(WITHHELD)
            else listOfNotNull(item.title, item.chat, item.executor, item.anchor) + products(item)
        return texts.any { it.contains(words, ignoreCase = true) }
    }

    /** Matching user cards in board order. When [now] is available, exclude active pauses. */
    fun visible(items: List<OurAgendaItem>, filter: BoardFilter, now: Instant? = null): List<OurAgendaItem> =
        items.filter { it.kind == "user" && passes(it, filter) && (now == null || !it.pausedAt(now)) }

    /** Paused user cards at [now] in board order, displayed in their own row. */
    fun paused(items: List<OurAgendaItem>, now: Instant): List<OurAgendaItem> = items.filter { it.kind == "user" && it.pausedAt(now) }

    fun overdue(items: List<OurAgendaItem>, now: Instant): List<OurAgendaItem> =
        items.filter { it.kind == "user" && !it.withheld && it.overdueAt(now) }
            .sortedBy { it.deadlineInstant }

    /**
     * Summarise all user tasks before filtering. Active claims count as work in progress. Unsorted tasks lack a
     * quadrant or require clarification.
     */
    fun summary(items: List<OurAgendaItem>, waiting: Int, now: Instant): BoardSummary {
        val mine = items.filter { it.kind == "user" }
        val standing = mine.filterNot { it.pausedAt(now) }
        return BoardSummary(total = mine.size, inWork = inWork(items, now).size, paused = mine.size - standing.size,
            waits = waiting, unsorted = standing.count { it.clarify || it.quadrant == null })
    }

    /** A board flag can name a waiting task even when the publisher supplied no question for it. */
    fun unlinkedWaits(items: List<OurAgendaItem>, decisions: mcc.core.agenda.OurAgendaDecisions?): List<OurAgendaItem> =
        items.filter { it.kind == "user" && !it.withheld && it.waitsForMe == true && decisions?.forCard(it).orEmpty().isEmpty() }

    /** the user's tasks an executor holds now: the claim is active and the task is not on a pause. A task hidden on
     *  the phone is still a task in work: its card says that it is hidden */
    fun inWork(items: List<OurAgendaItem>, now: Instant): List<OurAgendaItem> =
        items.filter { it.kind == "user" && it.claimActive == true && !it.pausedAt(now) }

    /** the group a card stands under, null when the cards are not grouped. An item without a product goes to
     *  [NO_PRODUCT], without a chat to [NO_CHAT]; an item of several products stands under all their names, and
     *  under the chosen one while the filter names a product. */
    fun group(item: OurAgendaItem, look: BoardLook): String? = when {
        look.grouping == BoardGrouping.NONE -> null
        item.withheld -> WITHHELD
        look.grouping == BoardGrouping.CHAT -> chat(item) ?: NO_CHAT
        else -> look.filter.product ?: products(item).joinToString(" · ").ifBlank { NO_PRODUCT }
    }

    /** rows under their groups: a group stands where its first row stood and the rows keep their order, so a list of
     *  the newest first gives the groups by their newest card */
    fun <T> grouped(rows: List<T>, name: (T) -> String?): List<Pair<String?, List<T>>> = rows.groupBy(name).toList()

    /** the products the filter offers: those of the cards on the board */
    fun productChoices(items: List<OurAgendaItem>): List<String> =
        items.filter { it.kind == "user" }.flatMap { products(it) }.distinct().sorted()

    /** the chats the filter offers: those of the cards on the board */
    fun chatChoices(items: List<OurAgendaItem>): List<String> =
        items.filter { it.kind == "user" }.mapNotNull { chat(it) }.distinct().sorted()

    /** Enable the waiting-for-user filter only when the board reports this field. */
    fun mineKnown(items: List<OurAgendaItem>): Boolean = items.any { it.kind == "user" && it.waitsForMe != null }
}

/** 0.8.24: the short lines of the board's rows, in the user's words */
object BoardText {
    /** Report discrepancies and items in transit, or show No discrepancies. */
    fun requests(divergences: Int, inTransit: Int): String {
        val parts = listOfNotNull(
            divergences.takeIf { it > 0 }?.let { "$it " + RuText.plural(it, "discrepancy", "discrepancies", "discrepancies") },
            inTransit.takeIf { it > 0 }?.let { "$it in transit" })
        return parts.joinToString(" · ").ifEmpty { "No discrepancies" }
    }

    /** Show pending markers and open tasks. Distinguish an unavailable measurement from zero. */
    fun automation(pending: Int?, open: Int?): String {
        val markers = if (pending == null) "pending marker count unavailable"
            else "$pending " + RuText.plural(pending, "marker awaiting", "markers awaiting", "markers awaiting") + " distribution"
        return markers + " · open tasks " + (open?.toString() ?: "unavailable")
    }

    /** Check for dispatchable markers using the request validation rule. */
    fun dispatchable(pending: Int?, open: Int?): Boolean = pending != null && (pending > 0 || (open ?: 0) > 0)

    /**
     * Question preview with a potentially truncated [head] and an untruncated [choice]. Hide the choice for
     * filtered questions.
     */
    data class QuestionLine(val head: String, val choice: String?) {
        val text: String get() = head + (choice?.let { " · $it" } ?: "")
    }

    fun question(item: DecisionItem): QuestionLine {
        if (item.withheld) return QuestionLine("Question hidden by filter", null)
        val first = item.questions.firstOrNull() ?: return QuestionLine("Question has no text", null)
        val count = item.questions.size
        if (count > 1) return QuestionLine(first.question, "$count " + RuText.plural(count, "question", "questions", "questions"))
        val labels = first.options.map { it.label.trim() }
        val choice = if (labels.size == 2 && labels.all { it.length <= SHORT_LABEL }) labels.joinToString(" / ") { it.lowercase() }
            else labels.size.toString() + " " + RuText.plural(labels.size, "option", "options", "options")
        return QuestionLine(first.question, choice)
    }

    /** Name both options when short enough, otherwise display their count. */
    const val SHORT_LABEL = 12

    /** Elapsed wait in minutes, hours or days. Unknown timestamps yield null. */
    fun waited(askedAt: String?, now: Instant): String? {
        val asked = askedAt?.let { text ->
            runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull() ?: runCatching { Instant.parse(text) }.getOrNull()
        } ?: return null
        val minutes = Duration.between(asked, now).toMinutes()
        return when {
            minutes < 1 -> "now"
            minutes < 60 -> "$minutes min"
            minutes < 1440 -> "${minutes / 60} h ${minutes % 60} min"
            else -> "${minutes / 1440} d"
        }
    }
}
