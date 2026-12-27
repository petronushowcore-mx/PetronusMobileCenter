package mcc.core.v080

/**
 * When cleanup is off, report expired items and wait for a decision. Pending Agenda deletion requests are never
 * purged on a timer.
 */
object TrashPending {
    const val SIGNAL = "awaiting your decision"
    const val KEEP = "Keep"
    fun cleanLabel(n: Int) = "Clear $n records"
    data class Request(val kind: String, val ru: String, val expired: Int) {
        val text get() = "$ru has $expired expired items with automatic cleanup off - $SIGNAL"
    }

    /** Build prompts for supported categories with automatic cleanup off and expired items. */
    fun requests(expired: Map<String, Int>, autoOf: (String) -> Boolean = TrashPeriod::autoOf): List<Request> =
        expired.filter { (k, n) -> n > 0 && k in TrashPeriod.AUTO_KINDS && !autoOf(k) }
            .map { (k, n) -> Request(k, TrashKinds.ALL[k] ?: k, n) }

    /** Read pending_decision or fall back to expired for each service category. */
    fun fromServer(o: kotlinx.serialization.json.JsonObject): Map<String, Int> {
        val out = linkedMapOf<String, Int>()
        (o["pending_decision"] as? kotlinx.serialization.json.JsonArray)?.forEach { r ->
            val x = r as? kotlinx.serialization.json.JsonObject ?: return@forEach
            val k = (x["kind"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@forEach
            val n = (x["expired"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: return@forEach
            if (k in TrashPeriodSource.AUTO_KINDS_SERVER) out[k] = n
        }
        if (out.isEmpty()) (o["kinds"] as? kotlinx.serialization.json.JsonArray)?.forEach { r ->
            val x = r as? kotlinx.serialization.json.JsonObject ?: return@forEach
            val k = (x["kind"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@forEach
            val n = (x["expired"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: return@forEach
            if (k in TrashPeriodSource.AUTO_KINDS_SERVER) out[k] = n
        }
        return out
    }
}
