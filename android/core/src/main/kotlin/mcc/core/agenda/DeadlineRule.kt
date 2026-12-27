package mcc.core.agenda

import java.time.Duration
import java.time.ZonedDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Run the deadline check from sufficiency.json before asking for confirmation. Allow the estimated effort plus
 * the assignee's queue. The phone uses the board's lower effort bound or min_estimate_min for missing estimates
 * and assumes zero queue time. The computer checks independently after application. Show any disagreement on the
 * board.
 */
object DeadlineRule {
    const val RESOURCE = "/sufficiency/sufficiency.json"

    data class Verdict(val fits: Boolean, val leftMin: Long, val needMin: Int, val estimateMin: Int,
                       val estimateKnown: Boolean, val queueMin: Int) {
        /** what the rule found, short, for the request's history and a disagreement with the computer; the reasons are
         *  in [warning] before the question */
        val words: String get() = (if (fits) "on track" else "behind schedule") + " · $leftMin min left, $needMin min needed" +
            (if (estimateKnown) "" else " (minimum used because no estimate is available)")
    }

    fun load(): String = (DeadlineRule::class.java.getResourceAsStream(RESOURCE)
        ?: throw IllegalStateException("$RESOURCE missing from build")).use { it.readBytes().decodeToString() }

    /** thresholds.min_estimate_min of the rule; a missing rule or value is an error, not a silent default */
    fun minEstimateMin(text: String = load()): Int {
        val doc = Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("Expected an object in sufficiency.json")
        val checks = doc["checks"] as? JsonArray ?: throw IllegalArgumentException("Missing checks in sufficiency.json")
        require(checks.any { (it as? JsonObject)?.get("id") == JsonPrimitive("deadline") }) { "Missing deadline rule in sufficiency.json" }
        val t = doc["thresholds"] as? JsonObject ?: throw IllegalArgumentException("Missing thresholds in sufficiency.json")
        val v = (t["min_estimate_min"] as? JsonPrimitive)?.intOrNull
            ?: throw IllegalArgumentException("Missing thresholds.min_estimate_min in sufficiency.json")
        require(v > 0) { "min_estimate_min=$v must be positive in sufficiency.json" }
        return v
    }

    /** check_deadline: need = estimate + queue minutes; the deadline does not fit when less time than that is left */
    fun check(deadline: ZonedDateTime, now: ZonedDateTime, effortMin: Int?, minEstimate: Int, queueMin: Int = 0): Verdict {
        val known = effortMin != null && effortMin > 0
        val estimate = if (known) effortMin!! else minEstimate
        val need = estimate + queueMin
        val leftMs = Duration.between(now, deadline).toMillis()
        return Verdict(leftMs >= need * 60_000L, maxOf(0L, leftMs / 60_000L), need, estimate, known, queueMin)
    }

    /** Display text for an item without an estimate. */
    const val NO_ESTIMATE = "No effort estimate, so the minimum was used"

    /** the words before the question; null when the deadline fits */
    fun warning(v: Verdict): String? = if (v.fits) null else
        "The deadline rule predicts a delay. There are ${v.leftMin} min left and ${v.needMin} min needed (" +
            (if (v.estimateKnown) "estimated work ${v.estimateMin} min" else "$NO_ESTIMATE, ${v.estimateMin} min") +
            ". The phone cannot see the assignee's queue and assumes ${v.queueMin} min)."

    /** a deadline that fits only on the rule's minimum says so under the question; null with an estimate, and when it
     *  does not fit ([warning] says it there) */
    fun minimumNote(v: Verdict): String? = if (v.fits && !v.estimateKnown) "Deadline rule · $NO_ESTIMATE, ${v.estimateMin} min." else null

    /** the computer's verdicts (agenda_policy.feasibility) that mean “does not make it” */
    val LATE = setOf("infeasible", "at_risk", "overdue")

    /** a disagreement between the phone's rule before sending and the computer's verdict after applying; null when they
     *  agree or the computer has not measured */
    fun disagreement(phoneFits: Boolean?, phoneWords: String?, computerVerdict: String?, computerLabel: String?): String? {
        if (phoneFits == null || computerVerdict == null || computerVerdict == "unknown") return null
        val computerLate = computerVerdict in LATE
        if (phoneFits == !computerLate) return null
        val computer = computerLabel ?: computerVerdict
        return "Estimates differ. Phone before sending - " + (phoneWords ?: if (phoneFits) "on track" else "behind schedule") +
            ". Computer after applying - $computer."
    }
}
