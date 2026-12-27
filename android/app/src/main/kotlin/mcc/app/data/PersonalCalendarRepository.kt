package mcc.app.data

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import mcc.app.vault.KeystoreLineCipher
import mcc.core.ideas.LineCipher
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

internal class CalendarPhoneProfile private constructor(
    val endpoint: URI,
    val certificateSha256: ByteArray,
    val token: String,
) {
    // Only stored inside the encrypted snapshot. Re-pairing with another token, endpoint or pin invalidates it.
    val cacheIdentity: String by lazy {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(endpoint.toASCIIString().toByteArray(Charsets.UTF_8))
        hash.update(0.toByte())
        hash.update(certificateSha256)
        Base64.getEncoder().encodeToString(hash.digest(token.toByteArray(Charsets.US_ASCII)))
    }

    internal fun openPairedHttps(uri: URI): HttpsURLConnection {
        require(uri.scheme == endpoint.scheme && uri.host == endpoint.host && uri.port == endpoint.port)
        require(uri.rawUserInfo == null && uri.rawFragment == null)
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                throw CertificateException("Client certificates are not used.")
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                val certificate = chain.firstOrNull() ?: throw CertificateException("Missing certificate.")
                val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                if (!MessageDigest.isEqual(certificateSha256, digest)) {
                    throw CertificateException("Server certificate differs from the paired certificate.")
                }
                certificate.checkValidity()
            }
        }
        val factory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
        return (uri.toURL().openConnection(Proxy.NO_PROXY) as HttpsURLConnection).apply {
            sslSocketFactory = factory
            connectTimeout = 5_000
            readTimeout = 5_000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Authorization", "Bearer " + token)
        }
    }


    companion object {
        fun parse(raw: String): CalendarPhoneProfile {
            val obj = JSONObject(raw)
            require(obj.getString("format") == "agenda-calendar-phone-1")
            val uri = URI(obj.getString("url"))
            require(uri.scheme == "https" && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
            require(uri.port in 1..65535 && uri.rawPath == "/api/calendar")
            val octets = uri.host.orEmpty().split(".").map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
            require(octets.size == 4 && octets.none { it == null })
            val address = InetAddress.getByAddress(octets.map { it!!.toByte() }.toByteArray())
            require(address.isSiteLocalAddress || address.isLoopbackAddress)
            require(address.hostAddress == uri.host)
            val pin = obj.getString("certificate_sha256")
            val token = obj.getString("token")
            require(pin.matches(Regex("[a-f0-9]{64}")) && token.matches(Regex("[A-Za-z0-9_-]{43,128}")))
            return CalendarPhoneProfile(uri, pin.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), token)
        }
    }
}

internal data class PersonalCalendarEntry(
    val id: String,
    val revision: Int,
    val day: LocalDate,
    val time: String,
    val title: String,
    val notes: String,
    val startsAtUtc: Instant? = null,
    val eventTimezone: ZoneId? = null,
    val originalDay: LocalDate? = null,
    val originalTime: LocalTime? = null,
)

internal data class PersonalCalendarMonth(
    val month: YearMonth,
    val today: LocalDate,
    val measuredAt: Instant,
    val revision: String,
    val entries: List<PersonalCalendarEntry>,
    val calendarTime: OffsetDateTime? = null,
    val calendarTimezone: ZoneId? = null,
    val clockSource: String? = null,
    val viewTimezone: ZoneId? = null,
    val viewTime: OffsetDateTime? = null,
) {
    val displayZone: ZoneId? get() = viewTimezone ?: calendarTimezone

    companion object {
        fun parse(raw: String, requested: YearMonth?, expectedView: ZoneId? = null): PersonalCalendarMonth {
            val obj = JSONObject(raw)
            require(obj.getString("format") == "agenda-calendar-events-1")
            val month = YearMonth.parse(obj.getString("month"))
            require(requested == null || month == requested)
            require(obj.getString("from") == month.atDay(1).toString() && obj.getString("to") == month.atEndOfMonth().toString())
            val today = LocalDate.parse(obj.getString("today"))
            val measured = Instant.parse(obj.getString("as_of_utc"))
            val clock = obj.optionalText("calendar_time")?.let(OffsetDateTime::parse)
            val zone = obj.optionalText("calendar_timezone")?.let(ZoneId::of)
            val source = obj.optionalText("clock_source")
            val view = obj.optionalText("view_timezone")?.let(ZoneId::of)
            val shown = obj.optionalText("view_time")?.let(OffsetDateTime::parse)
            require((view == null) == (shown == null))
            require(view == null || expectedView == null || view == expectedView)
            require(clock == null || clock.toInstant() == measured)
            if (zone != null && clock != null) require(measured.atZone(zone).offset == clock.offset)
            if (shown != null && view != null) {
                require(shown.toInstant() == measured && shown.toLocalDate() == today)
                require(measured.atZone(view).offset == shown.offset)
                if (requested == null && expectedView != null) require(YearMonth.from(today) == month)
            } else {
                require(clock == null || clock.toLocalDate() == today)
                if (zone != null) require(measured.atZone(zone).toLocalDate() == today)
            }

            val list = obj.getJSONArray("entries")
            val entries = List(list.length()) { index ->
                val row = list.getJSONObject(index)
                val day = LocalDate.parse(row.getString("day"))
                val id = row.getString("id")
                val time = row.getString("time")
                val version = row.getInt("revision")
                val title = row.getString("title")
                val notes = row.getString("notes")
                require(YearMonth.from(day) == month && version > 0 && id.matches(Regex("[a-f0-9]{32}")))
                require(time.isEmpty() || time.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")))
                require(title.isNotBlank() && title.length <= 280 && notes.length <= 8000)
                val start = row.optionalText("starts_at_utc")?.let(Instant::parse)
                val eventZone = row.optionalText("event_timezone")?.let(ZoneId::of)
                val originalDay = row.optionalText("original_day")?.let(LocalDate::parse)
                val originalTime = row.optionalText("original_time")?.let(LocalTime::parse)
                val originals = listOf(eventZone, originalDay, originalTime)
                require(if (start == null) originals.all { it == null } else originals.all { it != null } && time.isNotEmpty())
                PersonalCalendarEntry(id, version, day, time, title, notes, start, eventZone, originalDay, originalTime)
            }
            require(entries.map { it.id }.distinct().size == entries.size)
            val revision = obj.getString("revision")
            require(revision.matches(Regex("[a-f0-9]{64}")))
            return PersonalCalendarMonth(month, today, measured, revision, entries, clock, zone, source, view, shown)
        }
    }
}

internal class PersonalCalendarRepository(
    context: Context,
    private val cipher: LineCipher = KeystoreLineCipher("mcc_personal_calendar_v1"),
) {
    private val app = context.applicationContext
    private val profileFile = AtomicFile(File(app.noBackupFilesDir, "personal-calendar-pairing"))
    private val snapshotFile = AtomicFile(File(app.noBackupFilesDir, "personal-calendar-last-month"))

    companion object {
        private const val MAX_MONTH_BYTES = 1024 * 1024
        // Screens have separate repository instances and can overlap during a pairing change.
        private val storage = Any()
        private var lastRead = 0L
    }

    private fun read(file: AtomicFile, limit: Int): String? {
        val sealed = try {
            file.openRead().use { it.readTextLimited(limit) }
        } catch (_: FileNotFoundException) {
            return null
        }
        return cipher.open(sealed) ?: error("Saved calendar data unavailable.")
    }

    private fun write(file: AtomicFile, text: String) {
        val sealed = cipher.seal(text).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    fun profile(): CalendarPhoneProfile? = synchronized(storage) {
        read(profileFile, 16 * 1024)?.let(CalendarPhoneProfile::parse)
    }

    fun firstProfileAvailable(): Boolean = synchronized(storage) {
        val base = profileFile.baseFile
        !base.exists() && !File(base.path + ".new").exists() && !File(base.path + ".bak").exists()
    }

    fun readProfileDocument(uri: Uri): String =
        app.contentResolver.openInputStream(uri)?.use { it.readTextLimited(4096) }
            ?: error("Could not read the calendar profile.")

    fun installFirstProfile(raw: String): Boolean {
        val incoming = CalendarPhoneProfile.parse(raw)
        return synchronized(storage) {
            if (!firstProfileAvailable()) return@synchronized false
            write(profileFile, raw)
            lastRead++
            profile()?.cacheIdentity == incoming.cacheIdentity
        }
    }

    fun importProfile(uri: Uri): CalendarPhoneProfile {
        val raw = readProfileDocument(uri)
        val incoming = CalendarPhoneProfile.parse(raw)
        synchronized(storage) {
            val previous = runCatching { profile()?.cacheIdentity }.getOrNull()
            write(profileFile, raw)
            lastRead++
            if (previous != incoming.cacheIdentity) snapshotFile.delete()
        }
        return incoming
    }

    fun forgetProfile() = synchronized(storage) {
        lastRead++
        snapshotFile.delete()
        profileFile.delete()
        check(!profileFile.baseFile.exists() && !snapshotFile.baseFile.exists()) { "Could not delete local calendar data." }
    }

    fun cached(profile: CalendarPhoneProfile): PersonalCalendarMonth? = synchronized(storage) {
        if (profile.cacheIdentity != this.profile()?.cacheIdentity) return@synchronized null
        val saved = read(snapshotFile, MAX_MONTH_BYTES * 2) ?: return@synchronized null
        val prefix = profile.cacheIdentity + "\n"
        if (!saved.startsWith(prefix)) return@synchronized null
        PersonalCalendarMonth.parse(saved.substring(prefix.length), null)
    }

    internal fun accept(profile: CalendarPhoneProfile, raw: String, requested: YearMonth?): PersonalCalendarMonth =
        accept(profile, raw, requested, synchronized(storage) { ++lastRead })

    private fun accept(
        profile: CalendarPhoneProfile, raw: String, requested: YearMonth?, readId: Long, expectedView: ZoneId? = null,
    ): PersonalCalendarMonth {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_MONTH_BYTES)
        val parsed = PersonalCalendarMonth.parse(raw, requested, expectedView)
        synchronized(storage) {
            check(this.profile()?.cacheIdentity == profile.cacheIdentity) { "Calendar pairing changed." }
            if (readId == lastRead) write(snapshotFile, profile.cacheIdentity + "\n" + raw)
        }
        return parsed
    }

    fun load(profile: CalendarPhoneProfile, month: YearMonth?, view: ZoneId? = null): PersonalCalendarMonth {
        val readId = synchronized(storage) { ++lastRead }
        fun fetch(zone: ZoneId?): PersonalCalendarMonth? {
            val parameters = listOfNotNull(month?.let { "month=$it" }, zone?.let { "view_zone=" + Uri.encode(it.id) })
            val query = if (parameters.isEmpty()) "" else parameters.joinToString("&", prefix = "?")
            val connection = profile.openPairedHttps(URI(profile.endpoint.toString() + query))
            try {
                val code = connection.responseCode
                // The previous calendar endpoint rejects requests carrying both query parameters.
                if (code == 400 && month != null && zone != null) return null
                check(code == 200) { "Calendar HTTP $code" }
                return accept(profile, connection.inputStream.use { it.readTextLimited(MAX_MONTH_BYTES) }, month, readId, zone)
            } finally {
                connection.disconnect()
            }
        }
        return fetch(view) ?: checkNotNull(fetch(null))
    }
}

private fun JSONObject.optionalText(key: String): String? = if (isNull(key)) null else get(key) as String

private fun InputStream.readTextLimited(limit: Int): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(count <= limit - out.size())
        out.write(buffer, 0, count)
    }
    return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString()
}
