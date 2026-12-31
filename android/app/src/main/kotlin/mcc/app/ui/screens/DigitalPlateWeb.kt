package mcc.app.ui.screens

import android.content.Context
import android.net.Uri
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.ByteArrayInputStream

internal const val DIGITAL_PLATE_ORIGIN = "https://appassets.androidplatform.net"
internal const val DIGITAL_PLATE_PREFIX = "/digital-plate/"
internal const val DIGITAL_PLATE_ENTRY = DIGITAL_PLATE_ORIGIN + DIGITAL_PLATE_PREFIX + "index.html"

internal enum class PlateEdition(val title: String, val authority: String, val index: String) {
    MOBILE("Digital Plate", "appassets.androidplatform.net", "digital-plate/index.html"),
    PLATE("Plate", "plate.mcc.invalid", "plate-projects/plate.html"),
    CORE("Plate Core", "plate-core.mcc.invalid", "plate-projects/core.html");

    val programId get() = when (this) {
        MOBILE -> "digital_plate"
        PLATE -> "tarelka"
        CORE -> "tarelka_core"
    }
    val origin get() = "https://" + authority
    val entry get() = origin + DIGITAL_PLATE_PREFIX + "index.html"
}

private const val PROJECT_SCRIPT = "mcc-project.js"
private const val HOST_SCRIPT = "mcc-host.js"
private const val LOCAL_BRIDGE = "mcc/digital-plate-host.js"
private const val CHANNEL_HELLO = "mcc-digital-plate-v1"
private val assetSegment = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")
private val indexHead = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
private const val JOURNAL_PAYLOAD_MAX = 4096
private val requestId = Regex("[1-9][0-9]{0,8}")
private val mimeTypes = mapOf(
    "html" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript",
    "css" to "text/css", "json" to "application/json", "svg" to "image/svg+xml",
    "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg",
    "webp" to "image/webp", "ico" to "image/x-icon",
    "woff" to "font/woff", "woff2" to "font/woff2",
)

internal fun digitalPlateAssetPath(uri: Uri, edition: PlateEdition = PlateEdition.MOBILE): String? {
    val path = uri.encodedPath ?: return null
    if (uri.scheme != "https" || uri.encodedAuthority != edition.authority ||
        !path.startsWith(DIGITAL_PLATE_PREFIX) || uri.encodedQuery != null
    ) return null
    val relative = path.removePrefix(DIGITAL_PLATE_PREFIX)
    if (relative.split('/').any { !assetSegment.matches(it) }) return null
    val extension = relative.substringAfterLast('.', "")
    return relative.takeIf { extension in mimeTypes || (edition != PlateEdition.MOBILE && extension in setOf("wasm", "gz")) }
}

internal data class DigitalPlateCall(
    val id: String, val operation: String, val locale: String?, val image: String? = null,
    val observation: JSONObject? = null,
) {
    companion object {
        fun parse(raw: String): DigitalPlateCall? {
            if (raw.length > 2_800_000) return null
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val id = json.opt("id") as? String ?: return null
            val op = json.opt("op") as? String ?: return null
            val locale = json.opt("locale") as? String
            val maxLength = when (op) {
                "describe" -> 2_800_000
                "journal" -> JOURNAL_PAYLOAD_MAX + 96
                else -> 128
            }
            if (raw.length > maxLength) return null
            val expected = when (op) {
                "dictate" -> setOf("id", "op", "locale")
                "describe" -> setOf("id", "op", "locale", "image")
                "journal" -> setOf("id", "op", "observation")
                else -> setOf("id", "op")
            }
            if (!requestId.matches(id) || json.keys().asSequence().toSet() != expected) return null
            return when (op) {
                "photo", "gallery", "cancel" -> DigitalPlateCall(id, op, null)
                "journal" -> json.optJSONObject("observation")?.takeIf {
                    it.toString().toByteArray(Charsets.UTF_8).size <= JOURNAL_PAYLOAD_MAX
                }?.let { DigitalPlateCall(id, op, null, observation = it) }
                "dictate" -> if (locale == "en") DigitalPlateCall(id, op, locale) else null
                "describe" -> if (locale == "en") {
                    (json.opt("image") as? String)?.let { DigitalPlateCall(id, op, locale, it) }
                } else null
                else -> null
            }
        }
    }
}

internal class DigitalPlateWeb(
    private val context: Context,
    private val cameraAvailable: Boolean,
    private val dictationAvailable: Boolean,
    private val onCall: (DigitalPlateCall, (Result<Any?>) -> Unit) -> Unit,
    private val cancelAll: () -> Unit,
    private val journalOnly: Boolean = false,
    private val edition: PlateEdition = PlateEdition.MOBILE,
    private val exportDocument: ((String, String, (Result<Any?>) -> Unit) -> Unit)? = null,
) : WebViewClient() {
    private var port: WebMessagePort? = null
    private var visionAvailable = false

    fun updateVision(available: Boolean) {
        if (visionAvailable != available) {
            visionAvailable = available
            announceVision()
        }
    }

    private fun announceVision() {
        val payload = JSONObject().put("type", "capabilities")
            .put("vision", visionAvailable).put("journal", journalOnly)
        runCatching { port?.postMessage(WebMessage(payload.toString())) }
    }

    fun attach(web: WebView) {
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
        }
        web.webViewClient = this
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        web.loadUrl(edition.entry)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        !request.isForMainFrame || digitalPlateAssetPath(request.url, edition) != "index.html"

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
        if (request.method == "GET") asset(request.url) else blocked()

    private fun asset(uri: Uri): WebResourceResponse {
        val path = digitalPlateAssetPath(uri, edition) ?: return blocked()
        val mime = when (val extension = path.substringAfterLast('.')) {
            "wasm" -> "application/wasm"
            "gz" -> "application/gzip"
            else -> mimeTypes.getValue(extension)
        }
        val body = try {
            when (path) {
                PROJECT_SCRIPT -> {
                    if (edition == PlateEdition.MOBILE || journalOnly) return blocked()
                    context.assets.open("mcc/plate-project.js")
                }
                HOST_SCRIPT -> {
                    val script = context.assets.open(LOCAL_BRIDGE).bufferedReader().use { it.readText() }
                    val prelude = "const mccPlateCamera = $cameraAvailable, mccPlateDictation = $dictationAvailable, mccPlateProjects = ${edition != PlateEdition.MOBILE && !journalOnly};\n"
                    ByteArrayInputStream((prelude + script).toByteArray(Charsets.UTF_8))
                }
                "index.html" -> {
                    val html = mcc.app.programs.ProgramStore.open(context, edition.programId, edition.index).bufferedReader().use { it.readText() }
                    val head = indexHead.find(html) ?: return blocked()
                    val prefix = "<script src=\"./$HOST_SCRIPT\"></script>" +
                        if (edition == PlateEdition.MOBILE) "" else "<script src=\"./$PROJECT_SCRIPT\"></script>"
                    ByteArrayInputStream((html.substring(0, head.range.last + 1) +
                        prefix + html.substring(head.range.last + 1)).toByteArray(Charsets.UTF_8))
                }
                else -> when {
                    edition == PlateEdition.MOBILE -> mcc.app.programs.ProgramStore.open(context, edition.programId, "digital-plate/$path")
                    path.startsWith("assets/") || (edition == PlateEdition.CORE && path.startsWith("ocr/")) -> {
                        // Keep the dictionary filename used by the package catalog.
                        val builtPath = if (path.endsWith(".gz")) "$path.bin" else path
                        mcc.app.programs.ProgramStore.open(context, edition.programId, "plate-projects/$builtPath")
                    }
                    else -> return blocked()
                }
            }
        } catch (_: java.io.IOException) {
            return blocked()
        }
        val execution = if (edition == PlateEdition.MOBILE) {
            "script-src 'self'; worker-src 'none'; connect-src $DIGITAL_PLATE_ORIGIN$DIGITAL_PLATE_PREFIX; "
        } else {
            "script-src 'self' 'wasm-unsafe-eval'; worker-src 'self' blob:; connect-src ${edition.origin}$DIGITAL_PLATE_PREFIX blob:; "
        }
        return WebResourceResponse(mime, if (mime.startsWith("text/") || mime == "application/json") "UTF-8" else null,
            200, "OK", mapOf(
                "X-Content-Type-Options" to "nosniff",
                "Content-Security-Policy" to "default-src 'none'; ${execution}style-src 'self' 'unsafe-inline'; " +
                    "img-src 'self' data: blob:; media-src 'self' blob:; font-src 'self' data:; " +
                    "frame-src 'none'; object-src 'none'; " +
                    "base-uri 'none'; form-action 'none'",
            ), body)
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (url != edition.entry || port != null) return
        val ports = view.createWebMessageChannel()
        val receiving = ports[0]
        port = receiving
        receiving.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(sender: WebMessagePort, message: WebMessage) {
                if (port !== sender || digitalPlateAssetPath(Uri.parse(view.url.orEmpty()), edition) != "index.html") return
                val data = message.data ?: return
                if (data.startsWith("export\n") && edition != PlateEdition.MOBILE && !journalOnly) {
                    if (data.length > 8 * 1024 * 1024) return
                    val fields = data.split('\n', limit = 4)
                    if (fields.size != 4 || !requestId.matches(fields[1])) return
                    // Accept older WebView requests and suggest the current name in the save dialog.
                    val name = when (fields[2]) {
                        "plate-core.jsonl", "tarelka-core.jsonl" -> "plate-core.jsonl"
                        "plate-storage-backup.json", "tarelka-storage-backup.json" -> "plate-storage-backup.json"
                        else -> return
                    }
                    exportDocument?.invoke(name, fields[3]) { result ->
                        if (port === sender) {
                            val response = JSONObject().put("exportId", fields[1]).put("ok", result.isSuccess)
                            runCatching { sender.postMessage(WebMessage(response.toString())) }
                        }
                    }
                    return
                }
                val call = DigitalPlateCall.parse(data) ?: return
                if (call.operation == "dictate" && !dictationAvailable) return
                if (call.operation == "photo" && !cameraAvailable) return
                if ((call.operation == "journal") != journalOnly) return
                onCall(call) { result ->
                    if (port === sender) {
                        val payload = JSONObject().put("id", call.id).put("ok", result.isSuccess)
                        if (result.isSuccess) payload.put("value", result.getOrNull() ?: JSONObject.NULL)
                        else payload.put("error", result.exceptionOrNull()?.message ?: "Unavailable")
                        runCatching { sender.postMessage(WebMessage(payload.toString())) }
                    }
                }
            }
        })
        try {
            view.postWebMessage(WebMessage(CHANNEL_HELLO, arrayOf(ports[1])), Uri.parse(edition.origin))
            announceVision()
        } catch (_: IllegalStateException) {
            receiving.close()
            ports[1].close()
            port = null
        }
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
        if (port != null) {
            port?.close()
            port = null
            cancelAll()
        }
    }

    fun release(web: WebView) {
        port?.close()
        port = null
        cancelAll()
        web.stopLoading()
        web.destroy()
    }

    private fun blocked() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
        mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))
}
