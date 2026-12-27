package mcc.core.agenda

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class AgendaWitnessStage(val wire: String) {
    NOT_VIEWED("not_viewed"), VIEWED("viewed"), PREPARING_VERDICT("preparing_verdict"), VERDICT_AVAILABLE("verdict_available")
}

enum class AgendaFinalVerdict(val wire: String) { ACCEPTED("accepted"), REWORK("rework"), INCONCLUSIVE("inconclusive") }

sealed interface AgendaFinalization {
    data object Unavailable : AgendaFinalization

    data class Report(
        val planRevision: Int, val mapRecorded: Boolean, val witness: AgendaWitnessStage,
        val verdict: AgendaFinalVerdict?, val acceptanceCompleted: Boolean,
    ) : AgendaFinalization

    companion object {
        private val fields = setOf("plan_revision", "navigation_map", "witness", "acceptance")

        internal fun read(value: JsonElement?, plan: AgendaPlan?): AgendaFinalization? {
            if (value == null) return null
            val obj = value as? JsonObject ?: return Unavailable
            if (plan == null || obj["plan_revision"] != JsonPrimitive(plan.revision) ||
                (obj.keys != fields && obj.keys != fields + "verdict")) return Unavailable
            fun word(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val mapRecorded = when (word("navigation_map")) {
                "recorded" -> true
                "pending" -> false
                else -> return Unavailable
            }
            val witness = AgendaWitnessStage.entries.firstOrNull { it.wire == word("witness") } ?: return Unavailable
            val verdict = if ("verdict" in obj) {
                if (witness != AgendaWitnessStage.VERDICT_AVAILABLE) return Unavailable
                AgendaFinalVerdict.entries.firstOrNull { it.wire == word("verdict") } ?: return Unavailable
            } else null
            val completed = when (word("acceptance")) {
                "pending" -> false
                "completed" -> if (mapRecorded && verdict == AgendaFinalVerdict.ACCEPTED) true else return Unavailable
                else -> return Unavailable
            }
            return Report(plan.revision, mapRecorded, witness, verdict, completed)
        }
    }
}
