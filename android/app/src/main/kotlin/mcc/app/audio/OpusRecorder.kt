package mcc.app.audio

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt
import mcc.core.audio.OpusEncoderConfig
import mcc.core.audio.RecordingFormat
import mcc.core.audio.RecordingStorage

data class RecordedAudio(val absolutePath: String, val displayName: String, val durationMs: Long, val rms: Int, val uri: String? = null,
    /** Snapshot the recording mode at start. Default to idea mode for privacy. */
    val mode: mcc.core.mcc.RecordMode = mcc.core.mcc.RecordMode.DEFAULT,
    /** Read idea audio from a private temporary file without copying to shared storage. */
    val ideaOpus: ByteArray? = null,
    /** Capture start time in Unix milliseconds, UTC. */
    val startedAtMs: Long? = null)

/** Record 16 kHz microphone audio in Ogg Opus using the configured encoder settings. */
class OpusRecorder(private val ctx: Context, private val cfg: OpusEncoderConfig = OpusEncoderConfig.fromPaths()) {
    @Volatile private var running = false
    @Volatile private var mode: mcc.core.mcc.RecordMode = mcc.core.mcc.RecordMode.DEFAULT
    private var thread: Thread? = null
    private var tmp: File? = null
    private var startedAt = 0L
    @Volatile private var sumSq = 0.0
    @Volatile private var samples = 0L

    val isRunning get() = running

    @SuppressLint("MissingPermission")   // RECORD_AUDIO is checked by the caller before the service starts
    fun start(mode: mcc.core.mcc.RecordMode, onLevel: (Float) -> Unit) {
        this.mode = mode   // Later setting changes do not affect this recording.
        check(!running)
        runCatching { mcc.core.audio.RecKeep.purge(File(ctx.filesDir, mcc.core.audio.RecKeep.DIR)) }   // Retain copies for one day.
        val rate = cfg.sampleRate
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, rate / 5 * 2))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException("microphone unavailable") }
        val fmt = encoderFormat(cfg)
        val codec = MediaCodec.createEncoderByType(cfg.mime)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val f = File.createTempFile(TEMP_PREFIX, "." + RecordingFormat.EXT, ctx.cacheDir)
        val mux = MediaMuxer(f.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        tmp = f; sumSq = 0.0; samples = 0
        running = true
        codec.start(); rec.startRecording()
        startedAt = System.currentTimeMillis()
        thread = Thread({
            val buf = ShortArray(512)          // 32 ms at 16 kHz
            val info = MediaCodec.BufferInfo()
            var track = -1; var pcmFrames = 0L; var eos = false
            /** Collect available Opus packets. Wait for stream completion on the final pass. */
            fun drain(final: Boolean) {
                while (true) {
                    val o = codec.dequeueOutputBuffer(info, if (final) 10_000 else 0)
                    when {
                        o == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!final) return
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = mux.addTrack(codec.outputFormat); mux.start() }
                        o >= 0 -> {
                            val ob = codec.getOutputBuffer(o)!!
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) mux.writeSampleData(track, ob, info)
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                        }
                    }
                }
            }
            try {
                while (!eos) {
                    val n = if (running) rec.read(buf, 0, buf.size) else 0
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val ib = codec.getInputBuffer(i)!!; ib.clear()
                        var s = 0.0
                        for (k in 0 until maxOf(n, 0)) { val v = buf[k].toInt(); s += v * v.toDouble(); ib.putShort(v.toShort()) }
                        if (n > 0) { sumSq += s; samples += n; onLevel(mcc.core.ui.Levels.fromPcm(buf, n)) }
                        val pts = pcmFrames * 1_000_000L / rate; pcmFrames += maxOf(n, 0)
                        eos = !running
                        codec.queueInputBuffer(i, 0, maxOf(n, 0) * 2, pts, if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                    drain(false)
                }
                drain(true)
            } finally {
                try { rec.stop() } catch (_: IllegalStateException) {}
                rec.release()
                try { codec.stop() } catch (_: Exception) {}
                codec.release()
                try { mux.stop() } catch (_: Exception) {}
                mux.release()
            }
        }, "mcc-opus").apply { start() }
    }

    /** Stops and saves. Returns null when cancelled or nothing was recorded. */
    fun stop(save: Boolean): RecordedAudio? {
        if (!running) return null
        running = false
        thread?.join(5000); thread = null
        val f = tmp ?: return null
        tmp = null
        val wanted = save && samples >= cfg.sampleRate / 4            // under ~250 ms = nothing to save
        var saved = false
        try {
            if (!wanted) return null
            val dur = samples * 1000 / cfg.sampleRate
            val rms = if (samples > 0) sqrt(sumSq / samples).toInt() else 0
            val name = RecordingFormat.fileName(SimpleDateFormat(RecordingFormat.NAME_TIME_PATTERN, Locale.US).format(Date()))
            if (mode != mcc.core.mcc.RecordMode.EXEC)          // Keep idea audio out of shared downloads.
                return RecordedAudio("", name, dur, rms, null, mcc.core.mcc.RecordMode.IDEA, f.readBytes(), startedAtMs = startedAt)
                    .also { saved = true }
            return writeShared(f, name, dur, rms).copy(mode = mcc.core.mcc.RecordMode.EXEC).also { saved = true }
        } catch (e: Exception) {
            // Retain a private copy if the move fails.
            val keep = File(ctx.filesDir, mcc.core.audio.RecKeep.DIR).apply { mkdirs() }
            runCatching { mcc.core.audio.RecKeep.purge(keep) }
            val kept = runCatching { File(keep, f.name).also { f.copyTo(it, overwrite = true) } }.getOrNull()
            throw IllegalStateException((e.message ?: "error") + (if (kept != null) ". A copy of the recording remains in the app" else ""), e)
        } finally {
            if (mcc.core.audio.StopResult.deleteTemp(saved, wanted)) f.delete()   // private temp file, not a user file
        }
    }

    /** The bridge reads execution recordings from Download/MCC. Protect any recording later identified as an idea. */
    private fun writeShared(src: File, name: String, dur: Long, rms: Int): RecordedAudio {
        val cr = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, RecordingFormat.MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, RecordingStorage.REL_DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val coll = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = cr.insert(coll, values) ?: throw IllegalStateException("MediaStore could not create the file")
        try {
            (cr.openOutputStream(uri) ?: throw IllegalStateException("MediaStore could not open the file")).use { out -> src.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { cr.delete(uri, null, null) }                // Clean up empty pending files.
            throw e
        }
        var actual = name
        cr.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) actual = c.getString(0) ?: name
        }
        return RecordedAudio("${RecordingStorage.SHARED_DIR}/$actual", actual, dur, rms, uri.toString())
    }

    fun elapsedMs() = if (running) System.currentTimeMillis() - startedAt else 0

    companion object {
        /** Prefix for temporary Opus recordings in cacheDir. */
        const val TEMP_PREFIX = "rec-"
        private val ORPHAN = Regex("^" + Regex.escape(TEMP_PREFIX) + "[0-9]{1,20}\\." + Regex.escape(RecordingFormat.EXT) + "$")

        /** Read bitrate and encoder settings from OpusEncoderConfig. */
        fun encoderFormat(cfg: OpusEncoderConfig): MediaFormat =
            MediaFormat.createAudioFormat(cfg.mime, cfg.sampleRate, cfg.channels).apply { setInteger(MediaFormat.KEY_BIT_RATE, cfg.bitrateBps) }

        /** Remove orphaned recordings on process startup before the first recording. */
        fun sweepOrphanTemps(cacheDir: File): Int {
            val root = runCatching { cacheDir.canonicalFile }.getOrNull() ?: return 0
            var n = 0
            root.listFiles()?.forEach { f ->
                if (!ORPHAN.matches(f.name)) return@forEach
                val p = f.toPath()
                if (!java.nio.file.Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return@forEach
                if (runCatching { f.canonicalFile.parentFile }.getOrNull() != root) return@forEach
                if (f.delete()) n++
            }
            return n
        }
    }
}
