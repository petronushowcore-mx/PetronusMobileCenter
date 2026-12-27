package mcc.core.mcc

/**
 * Deletion uses the configured trash retention period. Distinguish phone-local records from tasks already sent,
 * claimed or handed to Coura and tasks without a bridge.
 */
sealed class DeletePlan {
    data object Bridge : DeletePlan()
    data object Local : DeletePlan()
    data class Refuse(val reason: String) : DeletePlan()

    companion object {
        /** TrashPeriod uses the user setting and the default from trash_period.json. */
        val DAYS: Int get() = mcc.core.v080.TrashPeriod.days
        /** bridge versions that write [DAYS] themselves */
        const val BRIDGE_365 = "0.5.0"

        fun choose(item: CaptureItem, bridgeCmds: Set<String>): DeletePlan {
            if (item.isTrashed) return Refuse("already in holding area")
            if (mcc.core.ideas.IdeaStore.isLocal(item.id)) return Local   // Local ideas use app trash only.
            if (item.status == "pushed" || item.pushedAt != null) return Refuse("Already sent. The phone cannot delete this recording.")
            if (item.promotedAt != null) return Refuse("Work has started on the idea. Delete the task instead.")
            if (item.revision?.receipt != null) return Refuse("Already sent to Coura. The phone cannot delete this recording.")
            if (item.status != "queued" && item.status != "pending") return Refuse("Recording is not on the phone (status ${item.status})")
            if ("trash" in bridgeCmds && (item.status == "queued" || "trash-pending" in bridgeCmds)) return Bridge
            if (item.kind.isIdeaLike) return Local
            return Refuse(Wording.BRIDGE_OLD)
        }
    }
}
