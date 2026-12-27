package mcc.core.audio

/**
 * Move legacy WAV files from Download/MCC to the recoverable .MCC-Trash folder once. Use the retention period in
 * trash_period.json. Leave ~/mcc/capture and non-WAV files untouched. Do not read audio or log paths. Report
 * counts only and set the migration marker after a successful pass.
 */
interface LegacyAudioStore {
    /** Short name for the summary, such as Download/MCC. */
    val label: String
    /** List filenames without reading file contents. */
    fun listNames(): List<String>
    /** Return true when the file reaches trash. */
    fun moveToTrash(name: String): Boolean
    /** Permanent deletion. Migration must never call this method. */
    fun delete(name: String): Boolean
}

interface MigrationMarker {
    fun isDone(): Boolean
    fun markDone()
}

data class MigrationResult(val ran: Boolean, val moved: Int, val failed: Int, val skippedNonWav: Int) {
    /** Show only counts to the user. */
    val ru: String get() = if (!ran) "Legacy WAV migration is complete" else
        "Legacy WAV files moved to MCC trash · $moved" + (if (failed > 0) ", $failed failed (will retry on next launch)" else "")
}

object LegacyWavMigration {
    const val EXT = ".wav"
    fun isLegacy(name: String) = name.lowercase().endsWith(EXT)

    fun run(stores: List<LegacyAudioStore>, marker: MigrationMarker): MigrationResult {
        if (marker.isDone()) return MigrationResult(false, 0, 0, 0)
        var moved = 0; var failed = 0; var other = 0
        for (s in stores) {
            for (n in s.listNames()) {
                if (!isLegacy(n)) { other++; continue }
                if (s.moveToTrash(n)) moved++ else failed++
            }
        }
        if (failed == 0) marker.markDone()        // Retry unfinished moves on the next launch.
        return MigrationResult(true, moved, failed, other)
    }
}
