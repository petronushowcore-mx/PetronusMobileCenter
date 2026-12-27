package mcc.core.audio

/** Record Opus in Ogg. Read audio.opus_bitrate_kbps from paths.json through [PathsJson]. */
object RecordingFormat {
    /** Input to whisper.cpp after server decoding. */
    const val SAMPLE_RATE = 16_000
    const val CHANNELS = 1

    const val CODEC = "Opus"
    const val CONTAINER = "Ogg"
    const val MIME = "audio/ogg"
    /** MediaCodec encoder MIME type. */
    const val ENCODER_MIME = "audio/opus"
    const val EXT = "opus"

    const val NAME_PREFIX = "mcc-"
    const val NAME_TIME_PATTERN = "yyyyMMdd-HHmmss"

    fun fileName(stamp: String) = "$NAME_PREFIX$stamp.$EXT"

    /**
     * Only case-sensitive mcc-<time>.opus files count as recordings. Exclude OP2TEST and unrelated names from
     * recording lists and trash.
     */
    private val OWN = Regex("^" + Regex.escape(NAME_PREFIX) + "[0-9]{8}-[0-9]{6}(?: \\([0-9]{1,3}\\))?\\." + Regex.escape(EXT) + "$")
    fun isOwnRecording(name: String?): Boolean = name != null && OWN.matches(name)

    /** Display the Opus bitrate in kbit/s from paths.json. */
    fun label(pathsJson: String = PathsJson.load()) = "$CODEC ${PathsJson.opusBitrateKbps(pathsJson)} kbps"

    /** Estimated MB per hour for the recording limit hint. */
    fun megabytesPerHour(pathsJson: String = PathsJson.load()) = PathsJson.opusBitrateKbps(pathsJson) * 1000 / 8 * 3600 / 1_000_000
}

/** Per-recording Opus encoder parameters from paths.json. */
data class OpusEncoderConfig(val mime: String, val sampleRate: Int, val channels: Int, val bitrateBps: Int) {
    companion object {
        fun fromPaths(pathsJson: String = PathsJson.load()) = OpusEncoderConfig(
            RecordingFormat.ENCODER_MIME, RecordingFormat.SAMPLE_RATE, RecordingFormat.CHANNELS,
            PathsJson.opusBitrateKbps(pathsJson) * 1000)
    }
}

/** Store Opus recordings in Download/MCC. Map legacy internal-storage preferences to that folder. */
enum class RecordingStorage(val code: String, val ru: String) {
    DOWNLOAD_MCC("download", "Download/MCC (shared folder visible to Termux)");

    companion object {
        val DEFAULT = DOWNLOAD_MCC
        fun parse(s: String?) = entries.firstOrNull { it.code == s } ?: DEFAULT
        const val REL_DIR = "Download/MCC/"
        const val SHARED_DIR = "/storage/emulated/0/Download/MCC"
        /** Path the app can pass to the bridge. */
        val pathRegex = Regex("^" + Regex.escape(SHARED_DIR) + "/[A-Za-z0-9_.-]{1,80}\\.(" + RecordingFormat.EXT + "|ogg)$")
    }
}
