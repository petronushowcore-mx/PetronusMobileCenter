package mcc.app.ui.screens

import android.net.Uri
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import org.json.JSONObject

@Composable
fun CoreProjectScreen(projectId: String) {
    val context = LocalContext.current
    val host = projectId.replace('_', '-') + ".projects.mcc.invalid"
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<WebView?>(null) }
    var choose by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var pending by rememberSaveable(projectId) { mutableStateOf<String?>(null) }
    fun status(text: String) {
        view?.evaluateJavascript("window.exportStatus(" + JSONObject.quote(text) + ")", null)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        choose?.onReceiveValue(uri?.let { arrayOf(it) })
        choose = null
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = pending?.let { File(context.cacheDir, it) }
        pending = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    if (uri == null) "Save canceled"
                    else {
                        requireNotNull(file)
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { out ->
                            file.inputStream().use { it.copyTo(out) }
                        }
                        "File saved"
                    }
                } catch (_: Exception) { "Could not write file" }
                finally { file?.delete() }
            }
            status(result)
        }
    }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = {
        WebView(it).apply {
            view = this
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportMultipleWindows(false)
            settings.blockNetworkLoads = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = true
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse {
                    val uri = r.url
                    val path = uri.path.orEmpty().removePrefix("/")
                    val components = path.split('/')
                    if (uri.scheme != "https" || uri.authority != host || r.method != "GET" ||
                        components.any { !it.matches(Regex("[a-zA-Z0-9._-]+")) || it == "." || it == ".." } ||
                        (components.first() == "code" && components.getOrNull(1) != projectId)) {
                        return missingResource()
                    }
                    val mime = when (path.substringAfterLast('.')) {
                        "html" -> "text/html"
                        "js" -> "application/javascript"
                        "css" -> "text/css"
                        "json" -> "application/json"
                        "wasm" -> "application/wasm"
                        "py", "txt" -> "text/plain"
                        else -> "application/octet-stream"
                    }
                    return try {
                        WebResourceResponse(mime, if (mime.startsWith("text/")) "UTF-8" else null,
                            mcc.app.programs.ProgramStore.open(context, projectId, "projects/" + path))
                    } catch (_: java.io.IOException) { missingResource() }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(v: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                    choose?.onReceiveValue(null)
                    choose = callback
                    pick.launch(arrayOf("*/*"))
                    return true
                }
            }
            addJavascriptInterface(object {
                @JavascriptInterface
                fun saveFile(name: String, data: String) {
                    if (!name.matches(Regex("[A-Za-z0-9._-]{1,120}")) || data.length > 32 * 1024 * 1024) return
                    scope.launch {
                        if (pending != null) return@launch
                        val file = withContext(Dispatchers.IO) {
                            runCatching {
                                val bytes = Base64.decode(data, Base64.NO_WRAP)
                                File.createTempFile("project-export-", ".bin", context.cacheDir).apply { writeBytes(bytes) }
                            }.getOrNull()
                        }
                        if (file == null) status("Could not prepare file")
                        else {
                            pending = file.name
                            save.launch(name)
                        }
                    }
                }
            }, "ProjectFiles")
            loadUrl("https://" + host + "/index.html?project=" + projectId)
        }
    })
    DisposableEffect(Unit) {
        onDispose {
            choose?.onReceiveValue(null)
            view?.apply { stopLoading(); removeJavascriptInterface("ProjectFiles"); destroy() }
            view = null
        }
    }
}

private fun missingResource() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
    emptyMap(), ByteArrayInputStream(ByteArray(0)))
