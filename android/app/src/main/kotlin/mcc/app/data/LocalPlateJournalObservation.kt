package mcc.app.data

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/** A saved journal event from the application-local WebView. The caller supplies the trusted source. */
internal class LocalPlateJournalObservation private constructor(
    val id: String,
    val source: String,
    val endedAt: Instant,
    private val row: JSONObject,
) {
    /** Keep the first snapshot time on replay so the protected store can compare exact bytes. */
    fun encode(snapshotAsOf: Instant): ByteArray {
        require(!snapshotAsOf.isBefore(endedAt))
        val envelope = JSONObject(row.toString())
        envelope.getJSONObject("provenance").put("snapshotAsOf", snapshotAsOf.toString())
        requireNotNull(PlateJournalRecord.parse(envelope, id, source))
        return envelope.toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        private val sourcePattern = Regex("digital-plate:[A-Za-z0-9][A-Za-z0-9._-]{0,79}")
        private val pointFields = setOf("id", "at", "utcOffsetMinutes")
        private val bodyUnits = linkedMapOf(
            "weight" to ("weightKg" to "kg"),
            "waist" to ("waistCm" to "cm"),
            "bodyFat" to ("bodyFatPercent" to "%"),
            "height" to ("heightCm" to "cm"),
        )

        fun parse(raw: JSONObject, trustedSource: String): LocalPlateJournalObservation? = runCatching {
            require(sourcePattern.matches(trustedSource))
            require(raw.keys().asSequence().toSet() == setOf("kind", "record"))
            val record = raw.getJSONObject("record")
            val recordId = record.get("id") as String
            require(validId(recordId))
            val time: JSONObject
            val context: JSONObject
            val measures = JSONObject()
            val type: String
            val format: String
            val end: Instant
            when (raw.get("kind") as String) {
                "appetite" -> {
                    record.fields(pointFields + "kind", setOf("mealId"))
                    val signal = record.get("kind") as String
                    require(signal in setOf("hunger", "thirst", "craving", "unsure"))
                    end = record.instant("at")
                    time = span(end, end, record.offset("utcOffsetMinutes"))
                    type = PlateJournalRecord.APPETITE
                    format = "digital-plate.appetite-signal.v1"
                    context = JSONObject().put("kind", "appetite").put("signal", signal)
                    if (record.has("mealId")) {
                        val mealId = record.get("mealId") as String
                        require(signal == "hunger" && validId(mealId))
                        context.put("mealObservationId", identity(trustedSource, "nutrition.meal", mealId))
                    }
                }
                "fasting" -> {
                    record.fields(setOf("id", "startedAt", "endedAt", "startUtcOffsetMinutes", "endUtcOffsetMinutes"))
                    val start = record.instant("startedAt")
                    end = record.instant("endedAt")
                    require(!end.isBefore(start))
                    val elapsed = Duration.between(start, end)
                    val seconds = BigDecimal.valueOf(elapsed.seconds) + BigDecimal.valueOf(elapsed.nano.toLong(), 9)
                    time = span(start, end, record.offset("startUtcOffsetMinutes"))
                        .put("endOffsetMinutes", record.offset("endUtcOffsetMinutes"))
                    type = PlateJournalRecord.FASTING
                    format = "digital-plate.fasting-interval.v1"
                    context = JSONObject().put("kind", "fasting").put("state", "completed")
                    measures.put("duration", JSONObject().put("unit", "s").put("value", seconds))
                }
                "measurement" -> {
                    record.fields(pointFields, bodyUnits.values.map { it.first }.toSet())
                    end = record.instant("at")
                    time = span(end, end, record.offset("utcOffsetMinutes"))
                    type = PlateJournalRecord.MEASUREMENT
                    format = "digital-plate.body-measurement.v1"
                    context = JSONObject().put("kind", "measurement")
                    for ((measure, fieldUnit) in bodyUnits) {
                        val (field, unit) = fieldUnit
                        val value = if (!record.has(field)) JSONObject.NULL else record.get(field) as Number
                        measures.put(measure, JSONObject().put("unit", unit).put("value", value))
                    }
                }
                else -> error("Unsupported journal record")
            }
            val id = identity(trustedSource, type, recordId)
            val normalized = JSONObject().put("schema", "operator.observation.v1")
                .put("kind", type).put("source", trustedSource).put("id", id).put("time", time)
                .put("quality", JSONObject().put("method", "self-reported").put("capture", "explicit-action"))
                .put("context", context).put("measures", measures)
                .put("provenance", JSONObject().put("format", format).put("revision", 1))
            LocalPlateJournalObservation(id, trustedSource, end, normalized).also { it.encode(end) }
        }.getOrNull()

        private fun span(start: Instant, end: Instant, offset: Int) = JSONObject()
            .put("startUtc", start.toString()).put("endUtc", end.toString()).put("startOffsetMinutes", offset)

        private fun JSONObject.fields(required: Set<String>, optional: Set<String> = emptySet()) {
            val present = keys().asSequence().toSet()
            require(present.containsAll(required) && present.all { it in required || it in optional })
        }

        private fun JSONObject.instant(key: String): Instant {
            val value = get(key) as String
            require(value.endsWith('Z') && value.length <= 40)
            return Instant.parse(value)
        }

        private fun JSONObject.offset(key: String): Int =
            (get(key) as Number).toString().toBigDecimal().intValueExact().also { require(it in -840..840) }

        private fun validId(value: String): Boolean =
            value.isNotBlank() && value.length <= 160 && value.none { it.isISOControl() }
                && Charsets.UTF_8.newEncoder().canEncode(value)

        private fun identity(source: String, kind: String, id: String): String {
            val key = JSONArray().put(source).put(kind).put(id).toString().toByteArray(Charsets.UTF_8)
            return MessageDigest.getInstance("SHA-256").digest(key)
                .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        }
    }
}
