package mcc.app.ui.screens

import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import mcc.app.data.OurAgendaRequest
import mcc.core.agenda.AgendaJournalEntry
import mcc.core.agenda.AgendaSeal
import mcc.core.agenda.AutoAnswerRule
import mcc.core.agenda.AutoAnswerState
import mcc.core.agenda.DeliveryForecast
import mcc.core.mcc.RuText

// Shared labels and time formatting for requests, tasks and automatic replies.

/** “21:40” or “21:40:31” by the given zone */
internal fun clockWords(at: Instant, zone: ZoneId, seconds: Boolean): String {
    val t = at.atZone(zone)
    return if (seconds) "%02d:%02d:%02d".format(t.hour, t.minute, t.second) else "%02d:%02d".format(t.hour, t.minute)
}

/** Show elapsed time to two units. Clamp negative intervals to zero. */
internal fun lasted(d: Duration): String {
    val s = d.seconds.coerceAtLeast(0)
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min ${s % 60} s"
        else -> "${s / 3600} h ${s % 3600 / 60} min"
    }
}

/** a time of the board by the given zone: “19.11, 11:24”; the text itself when it is not a time; null without one */
internal fun whenWords(iso: String?, zone: ZoneId, seconds: Boolean = false): String? = iso?.let { text ->
    runCatching { OffsetDateTime.parse(text).atZoneSameInstant(zone) }.getOrNull()?.let { t ->
        "%02d.%02d, ".format(t.dayOfMonth, t.monthValue) + clockWords(t.toInstant(), zone, seconds)
    } ?: text
}

/** the line of the moments of a request and whether it took longer than the user's threshold */
internal data class RequestTiming(val text: String, val late: Boolean)

/** Show known snapshot, request and response times. Omit the line without timing data. */
internal fun requestTiming(r: OurAgendaRequest, now: Instant, freshMinutes: Int, zone: ZoneId): RequestTiming? {
    val created = r.times.created ?: return null
    val answered = r.times.answered?.takeIf { r.completed }
    val took = Duration.between(created, answered ?: now)
    val late = took > Duration.ofMinutes(freshMinutes.toLong())
    val moments = listOfNotNull(r.times.snapshot?.let { "snapshot " + clockWords(it, zone, false) },
        "request " + clockWords(created, zone, true), answered?.let { "reply " + clockWords(it, zone, true) })
    val tail = if (answered != null) lasted(took) + (if (late) ", taking longer than expected" else "") else "in transit " + lasted(took)
    return RequestTiming(moments.joinToString(" → ") + " · " + tail, late)
}

/** how long a request of this phone usually takes; a forecast is never a promise, and without one nothing is made up */
internal fun forecastWords(f: DeliveryForecast): String = when (f) {
    is DeliveryForecast.Usual -> "Typical delivery time is " + lasted(f.usual) + " (based on the last " + f.of + " " +
        RuText.plural(f.of, "delivery", "deliveries", "deliveries") + "). Delivery times may vary."
    DeliveryForecast.Unknown -> "No delivery estimate yet."
}

/** a condition field of a task in the user's words */
internal fun fieldWord(name: String): String = when (name) {
    "title" -> "text"
    "details" -> "details"
    "product" -> "product"
    "chat" -> "chat"
    "deadline" -> "due date"
    "anchor" -> "name"
    else -> name
}

/** the canary's signal by its strength: a change of the conditions is not yet a fault */
internal fun canaryWords(strength: String?): String = when (strength) {
    "suspicion" -> "Possible issue"
    "violation" -> "Check found a violation"
    else -> "Criteria changed"
}

/** said under the canary's signal while it is only a change */
internal const val CANARY_CHANGE_NOTE = "A change does not necessarily mean something broke. The assignee checks the work against the new version."

/** what a record of the course of a task says by its kind */
internal fun journalKindWords(kind: String): String = when (kind) {
    "taken" -> "claimed"
    "edited" -> "criteria changed"
    AgendaJournalEntry.CANARY -> "canary · seal mismatch"
    "paused" -> "assignee paused"
    "reading" -> "assignee reviewing task progress"
    "resumed" -> "resumed with new version"
    "reverted" -> "criteria restored"
    "stopped" -> "assignee stopped"
    "released" -> "assignee removed from task"
    else -> kind
}

/** one record of the course of a task in a line: the time, what happened, who, the fields it touched, the note. A
 *  canary says its strength; a record whose event the seal already accounts for is marked so. */
internal fun journalWords(e: AgendaJournalEntry, seal: AgendaSeal?, zone: ZoneId): String {
    val at = runCatching { OffsetDateTime.parse(e.at).toInstant() }.getOrNull()?.let { clockWords(it, zone, true) } ?: e.at
    val what = if (e.kind == AgendaJournalEntry.CANARY && e.strength != null)
        "canary · " + canaryWords(e.strength).replaceFirstChar { it.lowercase() } else journalKindWords(e.kind)
    val fields = e.affected.takeIf { it.isNotEmpty() }?.joinToString(", ") { fieldWord(it) }
    val covered = e.event != null && seal?.covered?.contains(e.event) == true
    return listOfNotNull(at, what, e.by, fields, e.note, "covered by new seal".takeIf { covered }).joinToString(" · ")
}

/** what the executor does now, by the last record of the course of the task that is about him */
internal fun executorState(journal: List<AgendaJournalEntry>): String =
    when (journal.lastOrNull { it.kind != AgendaJournalEntry.CANARY && it.kind != "edited" && it.kind != "taken" }?.kind) {
        "paused" -> "Assignee paused pending your decision"
        "reading" -> "Assignee reviewing task progress"
        "resumed" -> "Assignee resumed with the new version"
        "reverted" -> "Criteria restored"
        "stopped" -> "Assignee stopped"
        "released" -> "Assignee removed from task"
        else -> "Alert sent to assignee"
    }

/** who asked or was answered: the kind of chat and its name come from the data, never from a literal in the code */
internal fun whoWords(client: String, chat: String): String =
    client.replaceFirstChar { it.uppercase() } + (chat.takeIf { it.isNotBlank() }?.let { " · “$it”" } ?: "")

/** the line of the auto-answer for the board and the screen of the decisions; null while it is off or the computer has none */
internal fun autoAnswerWords(auto: AutoAnswerState?): String? {
    if (auto == null || !auto.supported || !auto.enabled) return null
    val rules = auto.rules.size
    return "Auto-reply on · " + rules + " " + RuText.plural(rules, "rule", "rules", "rules") +
        (auto.answeredToday?.let { " · replies today $it" } ?: "")
}

/** the kind of questions a rule answers, in words */
internal fun autoKindWords(kind: String): String = when (kind) {
    "yes_no" -> "Yes or no question"
    "recommended" -> "Choice with a chat recommendation"
    else -> kind
}

/** the answer a rule gives, in words */
internal fun autoChoiceWords(answer: String): String = when (answer) {
    "yes" -> "Always yes"
    "recommended" -> "Recommended"
    else -> answer
}

/** how long a rule waits for the user before it answers: the seconds and their words */
internal val autoDelays = listOf(0 to "Immediately", 60 to "After 1 min", 300 to "After 5 min", 600 to "After 10 min", 1800 to "After 30 min")

/** the kind of chat of a rule in words */
internal fun clientWords(client: String): String =
    if (client == AutoAnswerRule.ANY) "All clients" else client.replaceFirstChar { it.uppercase() }

/** where a rule works: the kind of chat and the chat */
internal fun ruleWhere(rule: AutoAnswerRule): String =
    clientWords(rule.client) + " · " + (if (rule.chat == AutoAnswerRule.ANY) "all chats" else "“" + rule.chat + "”")

/** a new rule with a name no rule of the set has: for the first kind of questions the computer answers (null when it
 *  names none), ten minutes of waiting, the answer that goes with the kind */
internal fun newAutoRule(existing: List<AutoAnswerRule>, kinds: List<String>, client: String = AutoAnswerRule.ANY,
                         chat: String = AutoAnswerRule.ANY): AutoAnswerRule? {
    val kind = kinds.firstOrNull() ?: return null
    val id = generateSequence(1) { it + 1 }.map { "r-$it" }.first { name -> existing.none { it.id == name } }
    return AutoAnswerRule(id, client, chat, kind, if (kind == "yes_no") "yes" else "recommended", 600)
}
