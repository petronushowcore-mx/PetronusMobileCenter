package mcc.app.programs

import android.content.Context
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import mcc.app.BuildConfig

/** A single selection. Only exact filenames from the bundled catalog may be fetched. */
internal class ProgramDownload(
    private val baseUrl: String = BuildConfig.PMC_PROGRAMS_URL,
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) {
    class NotConfigured : IOException()
    class NotPublished : IOException()
    class WrongFile : IOException()
    class NoSpace : IOException()

    private val phase = AtomicInteger(ACTIVE)
    private val active = AtomicReference<HttpURLConnection?>()
    val cancelled get() = phase.get() == CANCELLED

    // The caller marks cancellation on the UI thread, then closes the socket on IO.
    fun cancel(): Boolean = phase.compareAndSet(ACTIVE, CANCELLED)
    fun closeCancelled() {
        if (cancelled) active.getAndSet(null)?.disconnect()
    }

    fun checkActive() {
        if (cancelled) throw CancellationException("Program download cancelled")
    }

    fun beginCommit() {
        if (!phase.compareAndSet(ACTIVE, COMMITTING)) throw CancellationException("Selection cancelled")
    }

    private fun release(connection: HttpURLConnection) {
        if (active.compareAndSet(connection, null)) connection.disconnect()
    }

    private fun url(name: String): URL {
        if (baseUrl.isBlank()) throw NotConfigured()
        val base = URI(baseUrl)
        require(base.scheme == "https" && !base.host.isNullOrEmpty() &&
            base.rawUserInfo == null && base.rawQuery == null && base.rawFragment == null &&
            base.rawPath.matches(Regex("/([a-zA-Z0-9_-]+/)*")) && base.normalize() == base)
        require(name.matches(Regex("[a-z0-9_-]+-[0-9a-f]{16}[.]zip")))
        return base.resolve(name).toURL()
    }

    internal fun open(piece: Piece): InputStream {
        checkActive()
        val connection = connect(url(piece.file))
        check(active.compareAndSet(null, connection))
        try {
            checkActive()
            connection.apply {
                connectTimeout = 12_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("Accept", "application/zip, application/octet-stream")
            }
            when (val status = connection.responseCode) {
                HttpURLConnection.HTTP_OK -> Unit
                HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_GONE -> throw NotPublished()
                else -> throw IOException("Package response $status")
            }
            val length = connection.contentLengthLong
            if (length != -1L && length != piece.size) throw WrongFile()
            checkActive()
            return object : FilterInputStream(connection.inputStream) {
                override fun close() {
                    try { super.close() } finally { release(connection) }
                }
            }
        } catch (e: Throwable) {
            release(connection)
            throw e
        }
    }

    fun install(context: Context, id: String, progress: (Long, Long) -> Unit = { _, _ -> }): Inventory =
        ProgramStore.download(context, id, this, ::open, progress)

    private companion object {
        const val ACTIVE = 0
        const val CANCELLED = 1
        const val COMMITTING = 2
    }
}
