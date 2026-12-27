package mcc.core.agenda

import kotlinx.serialization.json.*

data class AgendaObstacle(val reason: String, val unblocker: String)

data class AgendaFinding(val id: String, val witness: String, val optics: String, val subject: String,
                         val summary: String, val evidenceRef: String, val observedAt: String, val verdict: String?)

/** The computer evaluates the requirements. The phone reads their stable IDs and never infers completion locally. */
data class AgendaManagement(
    val missing: List<String> = emptyList(), val revisitAt: Map<String, String> = emptyMap(),
    val blocked: AgendaObstacle? = null, val impossible: AgendaObstacle? = null,
    val findings: List<AgendaFinding> = emptyList(), val currentStep: String? = null, val nextAction: String? = null,
    val errors: List<String> = emptyList(),
) {
    companion object {
        private val fieldId = Regex("[a-z][a-z0-9_.:/-]{0,95}")
        private val ref = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,95}")

        private fun JsonElement.word(): String = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException()
        private fun JsonObject.line(key: String, max: Int) = requireNotNull(AgendaParts.row(this[key], max))
        private fun JsonObject.required(key: String): String = getValue(key).word()
        private fun obstacle(element: JsonElement): AgendaObstacle = element.jsonObject.let {
            AgendaObstacle(it.line("reason", 300), it.line("unblocker", 80))
        }

        fun read(row: JsonObject): AgendaManagement {
            val errors = mutableListOf<String>()
            fun <T> part(key: String, parse: (JsonElement) -> T): T? {
                val element = row[key]?.takeUnless { it == JsonNull } ?: return null
                return try { parse(element) } catch (_: RuntimeException) { errors.add(key); null }
            }
            val missing = part("missing") { value -> value.jsonArray.also { require(it.size <= 128) }
                .map { it.word().also { id -> require(fieldId.matches(id)) } }.also { require(it.distinct().size == it.size) } }
            val revisit = part("revisit_at") { value -> value.jsonObject.also { require(it.size <= 128) }
                .mapValues { (field, at) -> require(fieldId.matches(field)); requireNotNull(AgendaParts.time(at)) } }
            val blocked = part("blocked", ::obstacle)
            val impossible = part("impossible", ::obstacle)
            val conflicting = blocked != null && impossible != null
            if (conflicting) errors.add("conflicting_status")
            val findings = part("witness_findings") { value ->
                value.jsonArray.also { require(it.size <= 12) }.map { entry ->
                    val item = entry.jsonObject
                    fun id(key: String) = item.required(key).also { require(ref.matches(it)) }
                    val verdict = item.text("verdict")?.also { require(it in setOf("confirmed", "dismissed", "partial")) }
                    AgendaFinding(id("id"), id("witness"), item.line("optics", 120), item.line("subject", 200),
                        item.line("summary", 300), id("evidence_ref"), requireNotNull(AgendaParts.time(item["observed_at"])), verdict)
                }.also { list -> require(list.distinctBy { it.id }.size == list.size) }
            }
            val current = part("current_step") { it.word().also { id -> require(AgendaStep.ID.matches(id)) } }
            val next = part("next_action") { requireNotNull(AgendaParts.row(it, 300)) }
            return AgendaManagement(missing.orEmpty(), revisit.orEmpty(), blocked.takeUnless { conflicting },
                impossible.takeUnless { conflicting }, findings.orEmpty(), current, next, errors)
        }
    }
}
