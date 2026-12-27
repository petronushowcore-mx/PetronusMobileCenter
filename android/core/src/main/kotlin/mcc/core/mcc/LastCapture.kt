package mcc.core.mcc

/** Store last capture details only for tasks, excluding ideas. */
object LastCapture {
    fun persistable(item: CaptureItem?): Boolean = item != null && item.isTask

    /** Return JSON for tasks and null to clear other captures. */
    fun toStore(item: CaptureItem?, raw: String?): String? =
        if (persistable(item)) raw?.lines()?.lastOrNull { it.trim().startsWith("{") } else null
}
