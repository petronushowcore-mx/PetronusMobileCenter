package mcc.core.v080

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * All trash categories for the cleanup panel. The service manages its own folders. IdeaStore and FileOps manage
 * local expiry.
 */
object TrashKinds {
    /** Keep the automatic cleanup caveat consistent with MCC-WIKI-EN.md. */
    const val AUTO_CAVEAT = "when selected"

    val MCC: Map<String, String> = linkedMapOf(
        "mcc" to "Service trash (~/mcc/trash)",
        "exec" to "Execution trash (~/mcc/exec-trash)",
        "task" to "Agenda task trash (mcc-task-trash-1)",
        "app" to "App recordings in service trash (trash_until)",
        "revisions" to "Task additions trash (~/mcc/trash/revisions)",
        "agents" to "Agent trash (~/mcc/agents-trash)",
        "vocab" to "Vocabulary trash (~/mcc/trash/vocab)",
    )
    val ALL: Map<String, String> = MCC + TrashPeriod.APP_KINDS

    /** Format counts for items removed and recent items from trash-clean. */
    fun cleanedRu(o: JsonObject): String {
        val c = (o["cleaned"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return "done"
        fun n(k: String) = (c[k] as? JsonPrimitive)?.contentOrNull ?: "?"
        val purged = (c["purged"] as? JsonArray)?.size?.toString() ?: n("purged")
        return "removed $purged, recent ${n("kept")}"
    }
}
