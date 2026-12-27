package mcc.app.ui.screens

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import mcc.core.agenda.AgendaMessage
import mcc.core.agenda.AgendaPlan
import mcc.core.agenda.AgendaPulse
import mcc.core.agenda.AgendaRecord
import mcc.core.agenda.AgendaStep
import mcc.core.board.BoardText
import mcc.core.board.PlanText

// Combine plan states and counts with the dates shown on task and step screens.

internal fun utcTimeWords(iso: String?): String? = iso?.let {
    runCatching { OffsetDateTime.parse(it).withOffsetSameInstant(java.time.ZoneOffset.UTC)
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm 'UTC'", java.util.Locale.ROOT)) }.getOrNull()
}

/** Calendar day of a date or a zoned event in the requested display zone. */
internal fun dayWords(text: String?, zone: ZoneId): String? {
    if (text == null) return null
    val day = runCatching { LocalDate.parse(text) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(text).atZoneSameInstant(zone).toLocalDate() }.getOrNull() ?: return null
    return "%02d.%02d".format(day.dayOfMonth, day.monthValue)
}

/** Format past and current board dates relative to today. Return null for future or invalid dates. */
internal fun daysAgoWords(text: String?, now: Instant, zone: ZoneId): String? {
    if (text == null) return null
    val day = runCatching { LocalDate.parse(text) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(text).atZoneSameInstant(zone).toLocalDate() }.getOrNull() ?: return null
    return when (val days = ChronoUnit.DAYS.between(day, now.atZone(zone).toLocalDate())) {
        0L -> "today"
        1L -> "yesterday"
        else -> if (days > 1) "$days d ago" else null
    }
}

/** Elapsed wall-clock time from a precise source timestamp. A date without an hour has no elapsed time. */
internal fun elapsedWords(iso: String?, now: Instant): String? {
    val since = iso?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() } ?: return null
    if (since.isAfter(now)) return null
    val minutes = Duration.between(since, now).toMinutes()
    if (minutes == 0L) return "less than a minute"
    val days = minutes / (24 * 60)
    val hours = minutes / 60 % 24
    return listOfNotNull("$days d".takeIf { days > 0 },
        "$hours h".takeIf { hours > 0 || days > 0 }, "${minutes % 60} min").joinToString(" ")
}

internal fun stepElapsedWords(step: AgendaStep, now: Instant, running: Boolean = true): String? {
    if (step.status == AgendaStep.WORKING) {
        return elapsedWords(step.startedAt, now)?.let { if (running) "running for $it" else "$it since start" }
    }
    val finish = step.finishedAt?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
    if (finish != null && !finish.isAfter(now)) {
        return elapsedWords(step.startedAt, finish)?.let { "$it remaining" }
    }
    val waiting = step.status == AgendaStep.WAITING_USER || PlanText.tone(step.status) == PlanText.Tone.STALLED
    return elapsedWords(step.startedAt, now)?.takeIf { waiting }
        ?.let { "$it since start" }
}

/** the line under a step in the list of a plan: its state, the moment of it and what the state is known by */
internal fun stepLine(step: AgendaStep, now: Instant, zone: ZoneId, children: Int = 0, running: Boolean = true): String {
    val state = PlanText.status(step.status)
    val parts = when (PlanText.tone(step.status)) {
        PlanText.Tone.DONE -> listOfNotNull(state, whenWords(step.finishedAt ?: step.statusAt, zone),
            PlanText.verdict(step.verdict)?.let { "verdict “$it”" }, "evidence available".takeIf { step.evidence })
        PlanText.Tone.WORK -> listOfNotNull(state, whenWords(step.startedAt, zone)?.let { "started $it" },
            stepElapsedWords(step, now, running), step.executor)
        PlanText.Tone.STALLED -> listOfNotNull(state + (BoardText.waited(step.statusAt, now)?.let { " $it" } ?: ""),
            whenWords(step.startedAt, zone)?.let { "started $it" }, step.executor)
        PlanText.Tone.WAITS -> if (step.status == AgendaStep.WAITING_USER)
            listOfNotNull(state, whenWords(step.statusAt, zone)?.let { "asked $it" })
        else listOfNotNull(state, whenWords(step.statusAt, zone), PlanText.verdict(step.verdict)?.let { "assignee · “$it”" })
        PlanText.Tone.GONE -> listOfNotNull(state, whenWords(step.statusAt, zone))
        PlanText.Tone.PLANNED -> listOfNotNull(state, whenWords(step.deadline, zone)?.let { "due $it" })
    }
    val submission = step.submission?.takeIf {
        !step.withheld && (step.status == AgendaStep.SUBMITTED || step.status == AgendaStep.CONFIRMED)
    }?.let { "submission ${it.id} · criteria revision ${it.criteriaRevision}" }
    return (parts + listOfNotNull(submission, "substeps · $children".takeIf { children > 0 })).joinToString(" · ")
}

/** Show the series and attempt when recorded. */
internal fun attemptsWords(step: AgendaStep): String? = step.attempts?.let { "Series ${it.series}, attempt ${it.attempt}" }

/** a record of a step's log in words: what happened */
internal fun stepRecordKind(kind: String?): String = when (kind) {
    "attempt" -> "Attempt"
    "started" -> "Started"
    "submitted" -> "Submitted for review"
    "question" -> "Question from assignee"
    "answer" -> "Answer"
    "rework" -> "Returned for revision"
    "note" -> "Note"
    else -> kind ?: "Entry"
}

/** Identify the user, Agenda or named chat responsible for the change. */
internal fun byWords(by: String, instrumental: Boolean = false): String = when (by) {
    "user" -> if (instrumental) "by you" else "you"
    "agenda" -> if (instrumental) "by Agenda" else "Agenda"
    else -> by
}

/** a record of the history of a plan: when, who, what */
internal fun planRecordWords(record: AgendaRecord, zone: ZoneId): String =
    if (record.withheld) listOfNotNull(whenWords(record.at, zone), "record hidden by filter").joinToString(" · ")
    else listOfNotNull(whenWords(record.at, zone), record.by?.let { byWords(it) }, record.note).joinToString(" · ")

/** Include plan revision, timestamp and author, plus any pending approval. */
internal fun planFooter(plan: AgendaPlan, zone: ZoneId): String = listOfNotNull("Plan r" + plan.revision,
    whenWords(plan.revisedAt, zone)?.let { "changed $it" }, byWords(plan.revisedBy, instrumental = true),
    "proposed, awaiting your decision".takeIf { plan.proposed }).joinToString(" · ")

// ---- the pulse ------------------------------------------------------------------------------------------------------
/** Derive the task state badge from the current work and plan. */
internal fun taskStateWords(pulse: AgendaPulse?, plan: AgendaPlan?): String? = when {
    pulse != null && pulse.state == AgendaPulse.WAITING_USER -> "Waiting for you"
    pulse != null && PlanText.stalled(pulse.state) -> "In progress · blocked"
    pulse != null -> "In progress"
    plan != null && plan.proposed -> "Plan proposed"
    plan != null -> PlanText.current(plan)?.let { PlanText.status(it.status) }
    else -> null
}

/** Show the latest activity from the heartbeat if available. */
internal fun pulseSeen(pulse: AgendaPulse, now: Instant): String? {
    val latest = listOfNotNull(pulse.chatSeenAt, pulse.itemEventAt).mapNotNull { text ->
        runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull() }.maxOrNull() ?: return null
    val ago = BoardText.waited(latest.toString(), now) ?: return null
    return if (ago == "now") "last action just now" else "last action $ago ago"
}

/** Describe the reason for a pause and expected return, if any. */
internal fun pulseWhy(pulse: AgendaPulse, zone: ZoneId): String? {
    if (pulse.state == AgendaPulse.WORKING) return null
    val note = if (pulse.hiddenNote) "reason hidden by filter" else pulse.note
    return listOfNotNull(PlanText.pulse(pulse.state) + (whenWords(pulse.until, zone)?.let { "· resuming $it" } ?: ""), note).joinToString(". ")
}

/** Show source and measurement time. */
internal fun pulseKnown(pulse: AgendaPulse, zone: ZoneId): String =
    listOfNotNull(pulse.sources.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "Source · ") { PlanText.source(it) },
        whenWords(pulse.measuredAt, zone)?.let { "measured $it" }).joinToString(" · ")

// ---- the thread -----------------------------------------------------------------------------------------------------
/** the line over a message: who, when, about which step, and that it reached the chat */
internal fun messageHead(message: AgendaMessage, plan: AgendaPlan?, zone: ZoneId): String = listOfNotNull(PlanText.from(message),
    whenWords(message.at, zone), message.step?.let { id -> plan?.step(id)?.let { "step " + PlanText.number(plan, it) } ?: "step $id" },
    PlanText.intent(message.intent), "delivered".takeIf { message.from == AgendaMessage.USER && message.deliveredAt != null },
    "in transit".takeIf { message.from == AgendaMessage.USER && message.deliveredAt == null && !message.withheld }).joinToString(" · ")

/** the words of the ways a step is taken back (mcc-agenda-step-cancel-1) */
internal val cancelModes = listOf(
    "finish_current" to ("Finish current work" to "The assignee finishes the current action and stops."),
    "hand_in" to ("Submit work so far" to "The assignee stops and submits the work as it stands."),
    "stop_now" to ("Stop now" to "Work stops immediately without a submission."))

/** the name of a field of a step's conditions over its text */
internal fun passportField(key: String): String = when (key) {
    "goal" -> "Goal"
    "method" -> "Method and tools"
    "inputs" -> "Input"
    "expected" -> "Expected result"
    "accept" -> "Completion criteria"
    else -> key
}
