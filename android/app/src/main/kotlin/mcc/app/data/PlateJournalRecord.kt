package mcc.app.data

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.json.JSONObject

/** Only the three journal observations exported by the paired Digital Plate producer. */
internal sealed interface PlateJournalDetail {
    data class Appetite(val signal: String) : PlateJournalDetail
    data class Fast(val end: OffsetDateTime, val seconds: BigDecimal) : PlateJournalDetail
    data class Measurement(val values: Map<String, BigDecimal>) : PlateJournalDetail
}

internal data class PlateJournalRecord(val start: OffsetDateTime, val detail: PlateJournalDetail) {
    companion object {
        const val APPETITE = "nutrition.appetite_signal"
        const val FASTING = "nutrition.fasting_interval"
        const val MEASUREMENT = "body.measurement"
        const val SOURCE = "digital-plate:mcc-synthetic-pc"
        private val formats = mapOf(
            APPETITE to "digital-plate.appetite-signal.v1",
            FASTING to "digital-plate.fasting-interval.v1",
            MEASUREMENT to "digital-plate.body-measurement.v1",
        )
        private val units = mapOf("weight" to "kg", "waist" to "cm", "bodyFat" to "%", "height" to "cm")
        private val digest = Regex("[0-9a-f]{64}")

        fun supports(kind: String): Boolean = kind in formats

        fun parse(row: JSONObject, expectedId: String, expectedSource: String = SOURCE): PlateJournalRecord? = try {
            require(row.opt("schema") == "operator.observation.v1" && row.opt("source") == expectedSource)
            require(digest.matches(expectedId) && row.opt("id") == expectedId)
            val kind = row.getString("kind")
            val expectedFormat = formats.getValue(kind)
            val quality = row.getJSONObject("quality")
            require(quality.opt("method") == "self-reported" && quality.opt("capture") == "explicit-action")
            val provenance = row.getJSONObject("provenance")
            require(provenance.opt("format") == expectedFormat && provenance.number("revision").compareTo(BigDecimal.ONE) == 0)
            val snapshot = provenance.utc("snapshotAsOf")
            val time = row.getJSONObject("time")
            val start = time.utc("startUtc").atOffset(time.offset("startOffsetMinutes"))
            val end = time.utc("endUtc")
            require(!end.isAfter(snapshot) && !end.isBefore(start.toInstant()))
            if (kind != FASTING) require(start.toInstant() == end)
            val context = row.getJSONObject("context")
            val measures = row.getJSONObject("measures")
            val detail = when (kind) {
                APPETITE -> {
                    require(context.opt("kind") == "appetite" && measures.length() == 0)
                    val signal = context.getString("signal")
                    require(signal in setOf("hunger", "thirst", "craving", "unsure"))
                    if (context.has("mealObservationId")) {
                        require(signal == "hunger" && digest.matches(context.getString("mealObservationId")))
                    }
                    PlateJournalDetail.Appetite(signal)
                }
                FASTING -> {
                    require(context.opt("kind") == "fasting" && context.opt("state") == "completed")
                    val duration = Duration.between(start.toInstant(), end)
                    val seconds = BigDecimal.valueOf(duration.seconds) + BigDecimal.valueOf(duration.nano.toLong(), 9)
                    val reported = measures.getJSONObject("duration")
                    require(measures.length() == 1 && reported.opt("unit") == "s" && reported.number("value").compareTo(seconds) == 0)
                    PlateJournalDetail.Fast(end.atOffset(time.offset("endOffsetMinutes")), seconds)
                }
                else -> {
                    require(context.opt("kind") == "measurement" && measures.length() == units.size)
                    val values = linkedMapOf<String, BigDecimal>()
                    for ((key, unit) in units) {
                        val measure = measures.getJSONObject(key)
                        require(measure.opt("unit") == unit && measure.has("value"))
                        if (!measure.isNull("value")) {
                            val value = measure.number("value")
                            val valid = when (key) {
                                "weight" -> value.signum() > 0 && value <= BigDecimal(1500)
                                "waist" -> value.signum() > 0 && value <= BigDecimal(1000)
                                "bodyFat" -> value.signum() >= 0 && value <= BigDecimal(100)
                                else -> value.signum() > 0 && value <= BigDecimal(300)
                            }
                            require(valid)
                            values[key] = value
                        }
                    }
                    require(values.isNotEmpty())
                    PlateJournalDetail.Measurement(values)
                }
            }
            PlateJournalRecord(start, detail)
        } catch (_: Exception) {
            null
        }

        private fun JSONObject.utc(key: String): Instant {
            val value = get(key) as String
            require(value.endsWith('Z'))
            return Instant.parse(value)
        }

        private fun JSONObject.number(key: String): BigDecimal = (get(key) as Number).toString().toBigDecimal()

        private fun JSONObject.offset(key: String): ZoneOffset {
            val minutes = number(key).intValueExact()
            require(minutes in -840..840)
            return ZoneOffset.ofTotalSeconds(minutes * 60)
        }
    }
}
