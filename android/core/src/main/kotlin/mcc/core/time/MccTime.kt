package mcc.core.time

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * v0.6.1: times of MCC 3.1.8.2. Storage and comparison are UTC (`*_at`, ISO 8601 with Z); the app only DISPLAYS them in
 * the user's zone (default Europe/Warsaw). A missing or unreadable time is [UNKNOWN], never invented.
 */
object MccTime {
    const val DEFAULT_ZONE = "Europe/Warsaw"
    const val UNKNOWN = "unknown time"

    private val COMPACT = Regex("^(\\d{4})(\\d{2})(\\d{2})T(\\d{2})(\\d{2})(\\d{2})?Z$")
    private val DM = DateTimeFormatter.ofPattern("dd.MM HH:mm")
    private val DMY = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

    /** ISO with Z or offset, ISO without a zone (= UTC, the storage zone), compact 20261026T0900Z; anything else null */
    fun parse(s: String?): Instant? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        runCatching { return Instant.parse(t) }
        runCatching { return OffsetDateTime.parse(t).toInstant() }
        runCatching { return LocalDateTime.parse(t).toInstant(ZoneOffset.UTC) }
        COMPACT.matchEntire(t)?.let { m ->
            val (y, mo, d, h, mi) = m.destructured
            val sec = m.groupValues[6].ifEmpty { "00" }
            return runCatching { Instant.parse("$y-$mo-${d}T$h:$mi:${sec}Z") }.getOrNull()
        }
        return null
    }

    fun isValidZone(id: String?): Boolean = !id.isNullOrBlank() && runCatching { ZoneId.of(id) }.isSuccess

    fun zone(id: String?): ZoneId = id?.takeIf { isValidZone(it) }?.let { ZoneId.of(it) } ?: ZoneId.of(DEFAULT_ZONE)

    /** "26.10 10:03" in [zone]; another year than now: "26.10.2025 10:03" (as MCC's own *_display) */
    fun format(i: Instant, zone: ZoneId, now: Instant = Instant.now()): String {
        val z = i.atZone(zone)
        return if (z.year == now.atZone(zone).year) DM.format(z) else DMY.format(z)
    }

    fun display(at: String?, zone: ZoneId, now: Instant = Instant.now()): String = parse(at)?.let { format(it, zone, now) } ?: UNKNOWN

    /** Format elapsed minutes, hours or days. Clamp clock skew to zero and use [UNKNOWN] for missing start times. */
    fun span(from: Instant?, to: Instant): String {
        if (from == null) return UNKNOWN
        val m = Duration.between(from, to).toMinutes().coerceAtLeast(0)
        return when {
            m < 60 -> "$m min"
            m < 24 * 60 -> "${m / 60} h" + (if (m % 60 > 0) " ${m % 60} min" else "")
            else -> "${m / 1440} d" + (if ((m % 1440) / 60 > 0) " ${(m % 1440) / 60} h" else "")
        }
    }

    /** "UTC+1", "UTC+5:30", "UTC" for the offset of [zone] at [now] */
    fun offset(zone: ZoneId, now: Instant = Instant.now()): String {
        val s = zone.rules.getOffset(now).totalSeconds
        if (s == 0) return "UTC"
        val a = Math.abs(s)
        return "UTC" + (if (s > 0) "+" else "-") + (a / 3600) + (if (a % 3600 != 0) ":" + "%02d".format((a % 3600) / 60) else "")
    }

    /** the IANA region names (Area/City, plus UTC), sorted; no legacy aliases like "EST5EDT" or "SystemV/..." */
    val ZONES: List<String> by lazy {
        (ZoneId.getAvailableZoneIds().filter { z ->
            '/' in z && !z.startsWith("SystemV/") && !z.startsWith("Etc/") && z.first().isUpperCase()
        } + "UTC").distinct().sorted()
    }

    /** search by part of the name, any case, space = underscore ("new york", "kyiv", "warsaw") */
    fun searchZones(q: String, all: List<String> = ZONES): List<String> {
        val n = q.trim().lowercase().replace(' ', '_')
        if (n.isEmpty()) return all
        return all.filter { it.lowercase().contains(n) }.sortedBy { z -> if (z.substringAfterLast('/').lowercase().startsWith(n)) 0 else 1 }
    }
}
