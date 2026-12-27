package mcc.app.data

import android.content.ContentValues
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import mcc.core.ideas.PwBox
import mcc.core.ideas.VaultGate
import mcc.core.ideas.VaultKeys
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey

/** One verified observation per call. The caller supplies its exact bytes and an app-private no-backup file. */
internal class PersonalObservationVault(
    private val file: File,
    private val session: VaultGate.Session,
    private val enrolledProfile: () -> String?,
    private val enrolledPublicKey: () -> PublicKey?,
) {
    enum class Status { APPLIED, UNCHANGED, CONFLICT, LOCKED, WRONG_PROFILE, INVALID, UNAVAILABLE }
    data class Receipt(val status: Status, val sha256: String? = null, val audioSha256: String? = null)
    data class AudioRecord(val normalized: ByteArray, val audio: ByteArray)
    data class JournalRef(val observationId: String, val source: String)
    private data class Stored(val bytes: ByteArray, val digest: String, val audioSha256: String? = null)

    fun commit(profileId: String, observationId: String, normalized: ByteArray): Receipt =
        commitRecord(profileId, observationId, normalized, journal = null)

    /** expectedSource is supplied by the enrolled native caller, independently of the observation. */
    fun commitJournal(profileId: String, expectedSource: String, observationId: String, normalized: ByteArray): Receipt =
        commitRecord(profileId, observationId, normalized, JournalRef(observationId, expectedSource))

    /** Local storage entry. The transport remains responsible for authenticating its source. */
    fun commitWithAudio(profileId: String, observationId: String, normalized: ByteArray, audio: ByteArray): Receipt =
        commitRecord(profileId, observationId, normalized, journal = null, audio = audio)

    private fun commitRecord(profileId: String, observationId: String, normalized: ByteArray,
                             journal: JournalRef?, audio: ByteArray? = null): Receipt {
        if (!validId(profileId) || !validId(observationId) || normalized.size !in 1..MAX_BYTES ||
            (audio != null && audio.size !in 1..MAX_AUDIO_BYTES)) {
            return Receipt(Status.INVALID)
        }
        return try {
            session.withOpenKey { privateKey ->
                val publicKey = recipient(profileId, privateKey) ?: return@withOpenKey Receipt(Status.WRONG_PROFILE)
                val bytes = normalized.copyOf()
                val sound = audio?.copyOf()
                try {
                    if (journal != null && !validJournal(bytes, journal, profileId)) return@withOpenKey Receipt(Status.INVALID)
                    persist(profileId, slot(profileId, observationId), bytes, publicKey, privateKey, journal, sound)
                } finally {
                    bytes.fill(0)
                    sound?.fill(0)
                }
            } ?: Receipt(Status.LOCKED)
        } catch (_: Exception) {
            Receipt(Status.UNAVAILABLE)
        }
    }

    private fun validJournal(bytes: ByteArray, ref: JournalRef, profile: String): Boolean {
        if (!validJournalSource(profile, ref.source)) return false
        return try {
            val raw = JSONObject(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
            if (ref.source == LocalVoiceThoughtJournal.SOURCE) {
                LocalVoiceThoughtJournal.decode(raw, profile, ref.observationId) != null
            } else {
                PlateJournalRecord.parse(raw, ref.observationId, ref.source) != null
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun validJournalSource(profile: String, source: String): Boolean =
        if (LocalVoiceThoughtJournal.isLocalProfile(profile)) {
            source == LocalVoiceThoughtJournal.SOURCE
        } else {
            validId(source) && source.startsWith("digital-plate:") && source != "digital-plate:"
        }

    fun readback(profileId: String, observationId: String): ByteArray? {
        if (!validId(profileId) || !validId(observationId)) return null
        var result: ByteArray? = null
        try {
            session.withOpenKey { privateKey ->
                if (recipient(profileId, privateKey) != null && file.isFile) {
                    open(SQLiteDatabase.OPEN_READONLY).use { db ->
                        val rowSlot = slot(profileId, observationId)
                        val stored = read(db, rowSlot, privateKey) ?: return@use
                        result = stored.bytes
                        if (stored.audioSha256 != null) {
                            val audio = readAudio(db, rowSlot, stored.digest, privateKey) ?: error("Missing observation audio")
                            try { check(audio.digest == stored.audioSha256) } finally { audio.bytes.fill(0) }
                        }
                    }
                }
                Unit
            }
        } catch (_: Exception) {
            result?.fill(0)
            return null
        }
        return result
    }

    /** Calls from playback must receive metadata and its exact original together. */
    fun readbackWithAudio(profileId: String, observationId: String): AudioRecord? {
        if (!validId(profileId) || !validId(observationId)) return null
        var result: AudioRecord? = null
        try {
            session.withOpenKey { key ->
                if (recipient(profileId, key) != null && file.isFile) {
                    open(SQLiteDatabase.OPEN_READONLY).use { db ->
                        val rowSlot = slot(profileId, observationId)
                        val stored = read(db, rowSlot, key) ?: return@use
                        try {
                            val expected = stored.audioSha256 ?: return@use
                            val audio = readAudio(db, rowSlot, stored.digest, key) ?: return@use
                            if (audio.digest != expected) {
                                audio.bytes.fill(0)
                                return@use
                            }
                            result = AudioRecord(stored.bytes, audio.bytes)
                        } finally {
                            if (result == null) stored.bytes.fill(0)
                        }
                    }
                }
                Unit
            }
        } catch (_: Exception) {
            result?.normalized?.fill(0)
            result?.audio?.fill(0)
            return null
        }
        return result
    }

    /** Read this owner's encrypted index without holding the session monitor across the scan. */
    fun readJournal(profileId: String, epoch: Long = session.accessEpoch.value): List<JournalRef> {
        if (!validId(profileId) || !file.isFile || !journalScope(profileId, epoch)) return emptyList()
        return open(SQLiteDatabase.OPEN_READONLY).use database@ { db ->
            val exists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(JOURNAL)).use {
                it.moveToFirst()
            }
            if (!exists) return@database emptyList()
            val references = ArrayList<JournalRef>()
            db.rawQuery("SELECT slot, sealed FROM $JOURNAL WHERE owner = ? ORDER BY slot",
                arrayOf(journalOwner(profileId))).use { cursor ->
                while (cursor.moveToNext()) {
                    val rowSlot = cursor.getString(0)
                    val sealed = cursor.getBlob(1)
                    val reference = session.withOpenKey { key ->
                        Result.success(
                            if (session.accessEpoch.value == epoch) openRef(profileId, rowSlot, sealed, key)
                            else null
                        )
                    }?.getOrNull() ?: return@database emptyList()
                    references.add(reference)
                }
            }
            if (journalScope(profileId, epoch)) references else emptyList()
        }
    }

    private fun journalScope(profile: String, epoch: Long): Boolean =
        session.withOpenKey { key ->
            session.accessEpoch.value == epoch && recipient(profile, key) != null
        } == true

    private fun recipient(profile: String, privateKey: PrivateKey): PublicKey? {
        if (profile != enrolledProfile()) return null
        return enrolledPublicKey()?.takeIf { VaultKeys.isPair(it, privateKey) }
    }

    private fun persist(profileId: String, slot: String, bytes: ByteArray,
                        publicKey: PublicKey, privateKey: PrivateKey, journal: JournalRef?, audio: ByteArray?): Receipt {
        val audioDigest = audio?.let(::digest)
        val metadataDigest = digest(bytes)
        val status = open(SQLiteDatabase.CREATE_IF_NECESSARY).use { db ->
            db.beginTransaction()
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS personal_observations (" +
                    "slot TEXT PRIMARY KEY NOT NULL, digest TEXT NOT NULL, sealed BLOB NOT NULL)")
                val prior = read(db, slot, privateKey)
                var outcome = if (prior == null) {
                    val header = if (audioDigest == null) slot.toByteArray(Charsets.US_ASCII)
                        else audioMetaPrefix(slot) + audioDigest.toByteArray(Charsets.US_ASCII)
                    val bound = header + bytes
                    val sealed = try { PwBox.seal(publicKey, bound) } finally { bound.fill(0) }
                    val row = ContentValues().apply {
                        put("slot", slot)
                        put("digest", metadataDigest)
                        put("sealed", sealed)
                    }
                    db.insertOrThrow("personal_observations", null, row)
                    Status.APPLIED
                } else {
                    try {
                        if (prior.bytes.contentEquals(bytes)) Status.UNCHANGED else Status.CONFLICT
                    } finally {
                        prior.bytes.fill(0)
                    }
                }
                if (outcome != Status.CONFLICT) {
                    val previousAudio = readAudio(db, slot, metadataDigest, privateKey)
                    try {
                        check(prior?.audioSha256 == previousAudio?.digest) { "Observation audio commitment mismatch" }
                        if (previousAudio != null) {
                            if (audio == null || !previousAudio.bytes.contentEquals(audio)) outcome = Status.CONFLICT
                        } else if (audio != null) {
                            if (outcome != Status.APPLIED) {
                                outcome = Status.CONFLICT
                            } else {
                                writeAudio(db, slot, metadataDigest, publicKey, audio)
                                check(verifiedDigest(db, slot, bytes, privateKey, audioDigest) != null &&
                                    verifiedAudio(db, slot, metadataDigest, privateKey, audio, requireNotNull(audioDigest)))
                            }
                        }
                    } finally {
                        previousAudio?.bytes?.fill(0)
                    }
                }
                if (journal != null && outcome != Status.CONFLICT) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS $JOURNAL (owner TEXT NOT NULL, slot TEXT NOT NULL, " +
                        "sealed BLOB NOT NULL, PRIMARY KEY(owner, slot)) WITHOUT ROWID")
                    val existing = refAt(db, profileId, slot, privateKey)
                    if (existing == null) {
                        val bound = (REF_PREFIX + slot + "\n" + journal.observationId + "\n" + journal.source).toByteArray(Charsets.UTF_8)
                        val sealed = try { PwBox.seal(publicKey, bound) } finally { bound.fill(0) }
                        val row = ContentValues().apply {
                            put("owner", journalOwner(profileId))
                            put("slot", slot)
                            put("sealed", sealed)
                        }
                        db.insertOrThrow(JOURNAL, null, row)
                        outcome = Status.APPLIED
                    } else {
                        check(existing == journal) { "Journal reference differs" }
                    }
                    if (outcome == Status.APPLIED) {
                        check(refAt(db, profileId, slot, privateKey) == journal && verifiedDigest(db, slot, bytes, privateKey) != null)
                    }
                }
                db.setTransactionSuccessful()
                outcome
            } finally {
                db.endTransaction()
            }
        }
        if (status == Status.CONFLICT) return Receipt(status)
        return open(SQLiteDatabase.OPEN_READONLY).use { db ->
            if (journal != null && refAt(db, profileId, slot, privateKey) != journal) return@use Receipt(Status.UNAVAILABLE)
            val digest = verifiedDigest(db, slot, bytes, privateKey, audioDigest) ?: return@use Receipt(Status.UNAVAILABLE)
            if (audio != null && !verifiedAudio(db, slot, digest, privateKey, audio, requireNotNull(audioDigest))) {
                return@use Receipt(Status.UNAVAILABLE)
            }
            Receipt(status, digest, audioDigest)
        }
    }

    private fun verifiedDigest(db: SQLiteDatabase, slot: String, bytes: ByteArray, key: PrivateKey,
                               audioDigest: String? = null): String? {
        val saved = read(db, slot, key) ?: return null
        return try {
            saved.digest.takeIf { saved.audioSha256 == audioDigest && saved.bytes.contentEquals(bytes) }
        } finally {
            saved.bytes.fill(0)
        }
    }

    private fun refAt(db: SQLiteDatabase, profile: String, slot: String, key: PrivateKey): JournalRef? =
        db.rawQuery("SELECT sealed FROM $JOURNAL WHERE owner = ? AND slot = ?", arrayOf(journalOwner(profile), slot)).use {
            if (it.moveToFirst()) openRef(profile, slot, it.getBlob(0), key) else null
        }

    private fun openRef(profile: String, rowSlot: String, ciphertext: ByteArray, key: PrivateKey): JournalRef {
        val bytes = PwBox.open(key, ciphertext) ?: error("Unreadable journal reference")
        return try {
            val parts = bytes.toString(Charsets.UTF_8).split('\n', limit = 3)
            check(parts.size == 3 && parts[0] == REF_PREFIX + rowSlot && slot(profile, parts[1]) == rowSlot)
            check(validJournalSource(profile, parts[2]))
            JournalRef(parts[1], parts[2])
        } finally {
            bytes.fill(0)
        }
    }

    private fun read(db: SQLiteDatabase, slot: String, privateKey: PrivateKey): Stored? =
        db.rawQuery("SELECT digest, sealed FROM personal_observations WHERE slot = ?", arrayOf(slot)).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val value = PwBox.open(privateKey, cursor.getBlob(1)) ?: error("Unreadable sealed observation")
            try {
                val legacy = slot.toByteArray(Charsets.US_ASCII)
                val attached = audioMetaPrefix(slot)
                val audioSha256: String?
                val payloadStart: Int
                if (hasPrefix(value, attached)) {
                    payloadStart = attached.size + 64
                    check(value.size >= payloadStart)
                    audioSha256 = String(value, attached.size, 64, Charsets.US_ASCII)
                    check(audioSha256.all { it in '0'..'9' || it in 'a'..'f' })
                } else {
                    check(hasPrefix(value, legacy))
                    audioSha256 = null
                    payloadStart = legacy.size
                }
                check(value.size in (payloadStart + 1)..(payloadStart + MAX_BYTES))
                val bytes = value.copyOfRange(payloadStart, value.size)
                val digest = digest(bytes)
                if (digest != cursor.getString(0)) {
                    bytes.fill(0)
                    error("Observation digest mismatch")
                }
                Stored(bytes, digest, audioSha256)
            } finally {
                value.fill(0)
            }
        }

    private fun writeAudio(db: SQLiteDatabase, slot: String, metadataDigest: String, key: PublicKey, audio: ByteArray) {
        db.execSQL("CREATE TABLE IF NOT EXISTS $AUDIO_TABLE (slot TEXT NOT NULL, part INTEGER NOT NULL, " +
            "sealed BLOB NOT NULL, PRIMARY KEY(slot, part)) WITHOUT ROWID")
        val bound = audioHeader(slot, metadataDigest) + audio
        val ciphertext = try { PwBox.seal(key, bound) } finally { bound.fill(0) }
        for ((part, start) in ciphertext.indices.step(AUDIO_CHUNK).withIndex()) {
            val row = ContentValues().apply {
                put("slot", slot)
                put("part", part)
                put("sealed", ciphertext.copyOfRange(start, minOf(start + AUDIO_CHUNK, ciphertext.size)))
            }
            db.insertOrThrow(AUDIO_TABLE, null, row)
        }
    }

    private fun readAudio(db: SQLiteDatabase, slot: String, metadataDigest: String, key: PrivateKey): Stored? {
        val exists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(AUDIO_TABLE)).use {
            it.moveToFirst()
        }
        if (!exists) return null
        val sealed = ByteArrayOutputStream()
        db.rawQuery("SELECT part, sealed FROM $AUDIO_TABLE WHERE slot = ? ORDER BY part LIMIT $AUDIO_PART_LIMIT",
            arrayOf(slot)).use { cursor ->
            var expected = 0
            var previousSize = AUDIO_CHUNK
            while (cursor.moveToNext()) {
                check(cursor.getInt(0) == expected++ && previousSize == AUDIO_CHUNK)
                val part = cursor.getBlob(1)
                check(part.size in 1..AUDIO_CHUNK && sealed.size() <= MAX_SEALED_AUDIO - part.size)
                sealed.write(part)
                previousSize = part.size
            }
        }
        if (sealed.size() == 0) return null
        val value = PwBox.open(key, sealed.toByteArray()) ?: error("Unreadable observation audio")
        return try {
            val header = audioHeader(slot, metadataDigest)
            check(value.size in (header.size + 1)..(header.size + MAX_AUDIO_BYTES))
            check(hasPrefix(value, header)) { "Observation audio belongs to another record" }
            val audio = value.copyOfRange(header.size, value.size)
            Stored(audio, digest(audio))
        } finally {
            value.fill(0)
        }
    }

    private fun verifiedAudio(db: SQLiteDatabase, slot: String, metadataDigest: String,
                              key: PrivateKey, expected: ByteArray, expectedDigest: String): Boolean {
        val stored = readAudio(db, slot, metadataDigest, key) ?: return false
        return try { stored.digest == expectedDigest && stored.bytes.contentEquals(expected) } finally { stored.bytes.fill(0) }
    }

    private fun hasPrefix(bytes: ByteArray, header: ByteArray): Boolean =
        bytes.size >= header.size && header.indices.all { bytes[it] == header[it] }

    private fun audioMetaPrefix(slot: String): ByteArray =
        ("mcc.observation.audio-meta.v1:" + slot + ":").toByteArray(Charsets.US_ASCII)

    private fun audioHeader(slot: String, metadataDigest: String): ByteArray =
        ("mcc.observation.audio.v1:" + slot + ":" + metadataDigest + ":").toByteArray(Charsets.US_ASCII)

    private fun open(flags: Int): SQLiteDatabase = SQLiteDatabase.openDatabase(file.absolutePath, null, flags,
        DatabaseErrorHandler { throw SQLiteDatabaseCorruptException("Observation database is corrupt") })

    private fun slot(profile: String, id: String): String =
        digest(("mcc.observation.slot.v1\u0000" + profile + "\u0000" + id).toByteArray(Charsets.UTF_8))

    private fun journalOwner(profile: String): String =
        digest(("mcc.observation.journal-owner.v1\u0000" + profile).toByteArray(Charsets.UTF_8))

    private fun validId(value: String) = value.isNotBlank() && value.length <= 512 &&
        value.none { it.isISOControl() } && Charsets.UTF_8.newEncoder().canEncode(value)

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    private companion object {
        const val MAX_BYTES = 512 * 1024
        const val MAX_AUDIO_BYTES = 2 * 1024 * 1024
        const val AUDIO_CHUNK = 256 * 1024
        const val MAX_SEALED_AUDIO = MAX_AUDIO_BYTES + 4096
        const val AUDIO_PART_LIMIT = MAX_SEALED_AUDIO / AUDIO_CHUNK + 2
        const val AUDIO_TABLE = "personal_observation_audio"
        const val JOURNAL = "personal_journal_refs"
        const val REF_PREFIX = "mcc.observation.journal-ref.v1:"
    }
}
