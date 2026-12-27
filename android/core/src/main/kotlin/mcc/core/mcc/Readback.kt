package mcc.core.mcc

/** What the app reads back aloud (Android TTS en-US) after a capture. */
object Readback {
    /** MCC's own read-back line when the bridge returned it, else one composed from the item. */
    fun speech(o: CaptureOutcome): String {
        o.said.firstOrNull { it.isNotBlank() }?.let { return RuText.clean(it) }
        val it = o.item ?: return if (o.ok) "Saved." else "Not saved. " + (o.error ?: "")
        return compose(it)
    }

    fun compose(it: CaptureItem): String {
        val parts = mutableListOf<String>()
        if (it.unclearWords.isNotEmpty()) parts += "Uncertain words · ${it.unclearWords.joinToString(", ")}."
        val head = buildList {
            add(it.kind.ru.replaceFirstChar { c -> c.uppercase() })
            RuText.quadrant(it.quadrant)?.let { q -> add(q) }
            it.productLabel?.let { p -> add(p) }
            (it.deadlineRaw ?: it.deadline)?.let { d -> add(d) }
        }.joinToString(", ")
        parts += "$head: ${it.summary ?: it.text}."
        if (it.isTask && !it.readbackOk) parts += "Is this correct?"
        return RuText.clean(parts.joinToString(" "))
    }
}

/** Splitting the record list for the screens. "confirmed" shows up only if a record says so. */
object Lists {
    fun tasks(items: List<CaptureItem>): Map<TaskStatus, List<CaptureItem>> =
        items.filter { it.isTask && !it.isCancelled }
            .groupBy { it.taskStatus ?: TaskStatus.PLANNED }
            .toSortedMap(compareBy { TaskStatus.ORDER.indexOf(it) })

    fun ideas(items: List<CaptureItem>): List<CaptureItem> = items.filter { it.isOnPhoneIdea }
    /** Items moved to trash by the app and retained by the service until trash_until. */
    fun trash(items: List<CaptureItem>): List<CaptureItem> = items.filter { it.isTrashed }
    fun needsAnswer(items: List<CaptureItem>): List<CaptureItem> = items.filter { it.needsAnswer }
}
