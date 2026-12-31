package mcc.app.ui.screens

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object TypingAssets {
    const val origin = "https://typing.mcc.invalid"
    const val page = "$origin/index.html"
    private val asset = Regex("/assets/[A-Za-z0-9_-]+\\.(js|css|woff2?)")
    private const val policy = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
        "font-src 'self'; img-src 'self' data:; connect-src 'none'; frame-src 'none'; " +
        "form-action 'none'; base-uri 'none'; object-src 'none'"

    fun path(uri: Uri): String? {
        if (uri.scheme != "https" || uri.encodedAuthority != "typing.mcc.invalid" || uri.encodedQuery != null) return null
        val path = uri.encodedPath ?: return null
        if (path == "/index.html" || path == "/mobile.css" || path == "/mobile.js" || asset.matches(path)) {
            return "typing$path"
        }
        return null
    }

    fun open(view: WebView, uri: Uri, method: String): WebResourceResponse {
        val path = path(uri)
        if (method == "GET" && path != null) {
            val stream = try {
                mcc.app.programs.ProgramStore.open(view.context, "klavish", path)
            } catch (_: IOException) {
                null
            }
            if (stream != null) {
                val extension = path.substringAfterLast('.')
                val mime = when (extension) {
                    "js" -> "application/javascript"
                    "css" -> "text/css"
                    "html" -> "text/html"
                    else -> "font/$extension"
                }
                val charset = if (extension.startsWith("woff")) null else "UTF-8"
                return WebResourceResponse(mime, charset, 200, "OK",
                    mapOf("Content-Security-Policy" to policy, "X-Content-Type-Options" to "nosniff"), stream)
            }
        }
        return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
            emptyMap(), ByteArrayInputStream(byteArrayOf()))
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TypingProjectScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<WebView?>(null) }
    var port by remember { mutableStateOf<WebMessagePort?>(null) }
    var innerBack by remember { mutableStateOf(false) }
    // A SAF picker can recreate the Activity. Staged data and its leaf name survive that round trip.
    var draftName by rememberSaveable { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }

    fun reply(name: String? = null, error: String? = null) {
        val message = JSONObject().put("name", name).put("error", error).toString()
        port?.postMessage(WebMessage(message))
        if (error != null && port == null) Toast.makeText(context, error, Toast.LENGTH_LONG).show()
    }

    val save: (Uri?) -> Unit = { uri ->
        val staged = draftName?.let { File(context.cacheDir, it) }
        scope.launch {
            try {
                if (uri == null) {
                    reply()
                } else {
                    val draft = staged ?: throw IOException("Export file unavailable")
                    withContext(Dispatchers.IO) {
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: throw IOException("Could not open selected document")
                        output.use { dest -> draft.inputStream().use { src -> src.copyTo(dest) } }
                    }
                    reply(uri.lastPathSegment?.substringAfterLast('/') ?: "Document saved")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                reply(error = failure.localizedMessage ?: "Could not write document")
            } finally {
                staged?.delete()
                draftName = null
                selecting = false
            }
        }
    }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), save)
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv"), save)

    fun export(request: JSONObject) {
        val format = request.optString("format")
        val content = request.opt("content") as? String
        if (selecting || draftName != null || format !in setOf("json", "csv") || content == null) {
            reply(error = "Invalid export request")
            return
        }
        selecting = true
        scope.launch {
            var staged: File? = null
            try {
                withContext(Dispatchers.IO) {
                    val f = File.createTempFile("keys-export-", ".$format", context.cacheDir)
                    staged = f
                    f.writeText(content, Charsets.UTF_8)
                }
                draftName = staged!!.name
                val suggested = "keys-export-" + LocalDate.now() + "." + format
                if (format == "json") json.launch(suggested) else csv.launch(suggested)
            } catch (failure: Exception) {
                staged?.delete()
                draftName = null
                selecting = false
                if (failure is CancellationException) throw failure
                reply(error = failure.localizedMessage ?: "Could not prepare export")
            }
        }
    }

    BackHandler(enabled = innerBack) { view?.evaluateJavascript("window.mccTypingBack()", null) }

    AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
        WebView(ctx).apply {
            view = this
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.setGeolocationEnabled(false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean =
                    !r.isForMainFrame || r.method != "GET" || TypingAssets.path(r.url) != "typing/index.html"

                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse =
                    TypingAssets.open(v, r.url, r.method)

                override fun onPageStarted(v: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    port?.close()
                    port = null
                    innerBack = false
                }

                override fun onPageFinished(v: WebView, url: String) {
                    if (port != null || TypingAssets.path(Uri.parse(url)) != "typing/index.html") return
                    val channel = v.createWebMessageChannel()
                    port = channel[0]
                    channel[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                        override fun onMessage(sender: WebMessagePort, message: WebMessage) {
                            if (channel[0] !== port) return
                            val request = runCatching { JSONObject(message.data ?: "") }.getOrNull() ?: return
                            when (request.optString("kind")) {
                                "back" -> innerBack = request.optBoolean("enabled")
                                "export" -> export(request)
                            }
                        }
                    })
                    v.postWebMessage(WebMessage("mcc-typing-port", arrayOf(channel[1])), Uri.parse(TypingAssets.origin))
                }
            }
            loadUrl(TypingAssets.page)
        }
    })
    DisposableEffect(Unit) {
        onDispose {
            port?.close()
            view?.stopLoading()
            view?.destroy()
        }
    }
}
