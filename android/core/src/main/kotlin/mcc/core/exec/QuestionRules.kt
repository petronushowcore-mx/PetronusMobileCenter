package mcc.core.exec

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** push buttons: where one plan question (answered from the notification) stands on this phone. MCC stays the truth. */
enum class QState {
    OPEN, POSTPONED, SENDING, YES, NO, CLOSED, STALE, EXPIRED;

    /** no answer is taken for this question any more on this phone */
    val isFinal: Boolean get() = this == YES || this == NO || this == CLOSED || this == STALE || this == EXPIRED
}

/**
 * Reserve one answer per question through [claim]. Open and postponed questions can accept a reply. The server
 * supplies expiry and postponement cannot extend it.
 */
object QuestionRules {
    enum class Act(val wire: String) { YES("yes"), NO("no"), POSTPONE("postpone"), REPHRASE("rephrase") }
    enum class Claim { GO, ALREADY, STALE, EXPIRED, STORAGE_FAILED }
    enum class Option { HOUR, EVENING, TOMORROW, DAY, CUSTOM }

    const val MAX_REMINDERS = 3
    const val EVENING_HOUR = 19
    const val TOMORROW_HOUR = 9
    const val DAY_HOURS = 24L
    /** After this interval, a send whose callback was lost is eligible for status readback. */
    const val SENDING_MAX_MS = 5 * 60_000L
    /** How long to keep a result visible in the notification shade. */
    const val RESULT_MS = 30 * 60_000L

    fun act(wire: String?): Act? = Act.entries.firstOrNull { it.wire == wire }

    /** the one-shot check of a tap on a question in [s] */
    fun claim(s: QState): Claim {
        return when (s) {
            QState.OPEN, QState.POSTPONED -> Claim.GO
            QState.SENDING, QState.YES, QState.NO, QState.CLOSED -> Claim.ALREADY
            QState.STALE -> Claim.STALE
            QState.EXPIRED -> Claim.EXPIRED
        }
    }

    /**
     * Update state after [act]. Success closes the question. Use the refusal reason to distinguish a replacement
     * plan from a terminal answer.
     */
    fun after(act: Act, ok: Boolean, reason: String?, before: QState, executed: Boolean = false): QState {
        if (ok) return when (act) { Act.YES -> QState.YES; Act.NO -> QState.NO; Act.POSTPONE -> QState.POSTPONED; Act.REPHRASE -> QState.OPEN }
        if (executed && act == Act.YES) return QState.YES
        return when (reason) {
            "stale_plan", "plan_changed" -> QState.STALE
            "not_waiting", "plan_tampered", "unknown_task" -> QState.CLOSED
            "repeat" -> when (act) { Act.POSTPONE -> QState.POSTPONED; Act.REPHRASE -> before; else -> QState.CLOSED }
            "expired" -> QState.EXPIRED
            "no_more_wordings" -> QState.OPEN
            else -> before
        }
    }

    /** the time [opt] means at [now] in [zone], whole seconds (MCC takes YYYY-MM-DDTHH:MM:SSZ); CUSTOM has none */
    fun untilOf(opt: Option, now: Instant, zone: ZoneId): Instant? {
        val z = ZonedDateTime.ofInstant(now, zone)
        val at = when (opt) {
            Option.HOUR -> now.plus(Duration.ofHours(1))
            Option.DAY -> now.plus(Duration.ofHours(DAY_HOURS))
            Option.EVENING -> z.toLocalDate().atTime(LocalTime.of(EVENING_HOUR, 0)).atZone(zone).let { if (it.isAfter(z)) it else it.plusDays(1) }.toInstant()
            Option.TOMORROW -> z.toLocalDate().plusDays(1).atTime(LocalTime.of(TOMORROW_HOUR, 0)).atZone(zone).toInstant()
            Option.CUSTOM -> return null
        }
        return at.truncatedTo(ChronoUnit.SECONDS)
    }

    /** a postpone time the user may send: after [now] and before [expires] (MCC refuses the rest, the end itself
     *  included: bad_until) */
    fun custom(at: Instant, now: Instant, expires: Instant): Instant? =
        at.truncatedTo(ChronoUnit.SECONDS).takeIf { it.isAfter(now) && it.isBefore(expires) }

    /** Offer postponement only while the phone has reminders left under [MAX_REMINDERS]. */
    fun postponeLeft(reminders: Int): Boolean = reminders < MAX_REMINDERS

    /** the picker: every option with its time, only times after [now] and before [expires]; CUSTOM while a minute is left */
    fun options(now: Instant, zone: ZoneId, expires: Instant): List<Pair<Option, Instant?>> = Option.entries.mapNotNull { o ->
        if (o == Option.CUSTOM) (o to null).takeIf { expires.isAfter(now.plusSeconds(60)) }
        else untilOf(o, now, zone)?.let { custom(it, now, expires) }?.let { o to it }
    }

    /** the question is over at [now]: MCC's expires_utc, never moved by a postponement */
    fun expired(now: Instant, expires: Instant): Boolean = !now.isBefore(expires)

    /** MCC's zone (from its envelope), else the phone's */
    fun zone(mcc: String?): ZoneId = mcc?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

    /** “14:35” for a time today in [zone], else “15.11 14:35” (as MCC's own display) */
    fun shortTime(at: Instant, now: Instant, zone: ZoneId): String =
        if (at.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()) hhmm(at, zone) else mcc.core.time.MccTime.format(at, zone, now)

    fun hhmm(at: Instant, zone: ZoneId): String = DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(at)

    /** “19:00”, “9:00” in the option labels */
    fun hourLabel(h: Int): String = "$h:00"
}
