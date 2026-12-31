package mcc.app.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Base64
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.files.FmEnv
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

private const val PHOTO_LIMIT = 8 * 1024 * 1024

internal fun digitalPlatePhotoMime(bytes: ByteArray): String? {
    if (bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
        bytes[2] == 0xff.toByte()
    ) return "image/jpeg"
    if (bytes.size >= 8 && bytes.copyOf(8).contentEquals(byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10))) {
        return "image/png"
    }
    if (bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
        String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"
    ) return "image/webp"
    return null
}

private fun readPhoto(input: InputStream): JSONObject {
    val buffer = ByteArray(32 * 1024)
    val output = ByteArrayOutputStream()
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        check(output.size() + count <= PHOTO_LIMIT) { "Photo exceeds 8 MiB" }
        output.write(buffer, 0, count)
    }
    val bytes = output.toByteArray()
    val mime = checkNotNull(digitalPlatePhotoMime(bytes)) { "Choose a JPEG, PNG or WebP photo" }
    return JSONObject().put("mimeType", mime).put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
}

private class TakePlatePhoto : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent =
        super.createIntent(context, input).apply {
            clipData = ClipData.newRawUri("Digital Plate photo", input)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
}

private data class PlatePending(val call: DigitalPlateCall, val reply: (Result<Any?>) -> Unit)

@Composable
internal fun DigitalPlateScreen(onBack: () -> Unit) = DigitalPlateScreen(PlateEdition.MOBILE, onBack)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DigitalPlateScreen(initialEdition: PlateEdition, onBack: () -> Unit) {
    var edition by rememberSaveable(initialEdition) { mutableStateOf(initialEdition) }
    var chooseEdition by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val speech = remember(context) { DigitalPlateDictation(context) }
    val vision = remember(context) { DigitalPlateVision(context) }
    var selectedModel by remember { mutableStateOf(vision.storedModel()) }
    var checkedModel by remember { mutableStateOf<String?>(null) }
    var visionSettings by remember { mutableStateOf(false) }
    var modelList by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelProblem by remember { mutableStateOf<String?>(null) }
    var checkingModels by remember { mutableStateOf(false) }
    var describing by remember { mutableStateOf<PlatePending?>(null) }
    var describeJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(selectedModel) {
        checkedModel = null
        val model = selectedModel ?: return@LaunchedEffect
        try {
            if (vision.verify(model)) checkedModel = model
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            checkedModel = null
        }
    }
    val localSpeech = remember(speech) { speech.isAvailable() }
    val packaged = mcc.app.programs.ProgramMenu.installed(edition.programId)
    val cameraAvailable = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var photo by remember { mutableStateOf<PlatePending?>(null) }
    var dictate by remember { mutableStateOf<PlatePending?>(null) }
    var photoInProgress by remember { mutableStateOf(false) }
    var cameraFile by remember { mutableStateOf<File?>(null) }
    var micPermissionInProgress by remember { mutableStateOf(false) }

    var document by remember { mutableStateOf<Pair<String, (Result<Any?>) -> Unit>?>(null) }
    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pending = document
        document = null
        if (pending != null) {
            if (uri == null || uri.scheme != "content" || uri.authority == context.packageName + ".share") {
                pending.second(Result.failure(IllegalStateException("Save canceled")))
            } else scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                            it.write(pending.first.toByteArray(Charsets.UTF_8))
                        }
                        true
                    }
                }
                pending.second(result)
            }
        }
    }

    fun finishPhoto(result: Result<Any?>) {
        val pending = photo
        photo = null
        pending?.reply?.invoke(result)
    }

    fun importPhoto(source: (() -> InputStream?)?, temporary: File? = null) {
        val pending = photo
        if (source == null || pending == null) {
            temporary?.delete()
            photoInProgress = false
            if (pending != null) finishPhoto(Result.success(null))
            return
        }
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    checkNotNull(source()) { "Could not read the selected photo" }.use(::readPhoto)
                }
                if (photo === pending) finishPhoto(Result.success(result))
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                if (photo === pending) {
                    val message = if (exception is IllegalStateException) exception.message else "Could not read the selected photo"
                    finishPhoto(Result.failure(IllegalStateException(message ?: "Photo unavailable")))
                }
            } finally {
                temporary?.delete()
                photoInProgress = false
            }
        }
    }

    fun finishDictation(result: Result<String?>) {
        val pending = dictate
        dictate = null
        pending?.reply?.invoke(result.mapCatching { text ->
            require(text == null || text.length <= 1500) { "Dictation exceeds 1500 characters" }
            text
        })
    }

    fun startDictation() {
        val request = dictate ?: return
        speech.start(checkNotNull(request.call.locale)) { result ->
            if (dictate === request) finishDictation(result)
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val source: (() -> InputStream?)? = uri?.takeIf {
            it.scheme == "content" && it.authority != context.packageName + ".share"
        }?.let {
            { context.contentResolver.openInputStream(it) }
        }
        importPhoto(source)
    }
    val capture = rememberLauncherForActivityResult(TakePlatePhoto()) { saved ->
        val file = cameraFile
        if (file != null) {
            runCatching { context.revokeUriPermission(FmEnv.shareUri(context, file),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        cameraFile = null
        val source: (() -> InputStream?)? = file?.takeIf { saved }?.let { { it.inputStream() } }
        importPhoto(source, file)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micPermissionInProgress = false
        if (granted) startDictation()
        else finishDictation(Result.failure(IllegalStateException("Microphone permission denied")))
    }

    fun launchPhoto(operation: String) {
        photoInProgress = true
        try {
            if (operation == "gallery") {
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } else {
                val cache = File(context.cacheDir, "share")
                check(cache.isDirectory || cache.mkdirs())
                val file = File.createTempFile("digital-plate-", ".jpg", cache)
                cameraFile = file
                capture.launch(FmEnv.shareUri(context, file))
            }
        } catch (_: Exception) {
            cameraFile?.delete()
            cameraFile = null
            photoInProgress = false
            finishPhoto(Result.failure(IllegalStateException(
                if (operation == "gallery") "Photo picker unavailable" else "Camera unavailable"
            )))
        }
    }

    fun cancelDescription(reply: Boolean) {
        val request = describing
        describing = null
        describeJob?.cancel()
        describeJob = null
        if (reply) request?.reply?.invoke(Result.failure(IllegalStateException("Local recognition cancelled")))
    }

    fun startDescription(call: DigitalPlateCall, reply: (Result<Any?>) -> Unit) {
        val model = checkedModel
        if (model == null || model != selectedModel || describing != null) {
            reply(Result.failure(IllegalStateException("Local vision unavailable or busy")))
            return
        }
        val request = PlatePending(call, reply)
        describing = request
        describeJob = scope.launch {
            try {
                val result = vision.describe(model, checkNotNull(call.image), checkNotNull(call.locale))
                if (describing === request) reply(Result.success(result))
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                if (describing === request) reply(Result.failure(IllegalStateException(
                    "Local vision could not analyze this photo", exception
                )))
            } finally {
                if (describing === request) {
                    describing = null
                    describeJob = null
                }
            }
        }
    }

    fun loadModels() {
        visionSettings = true
        checkingModels = true
        modelProblem = null
        modelList = emptyList()
        scope.launch {
            try {
                modelList = vision.listModels()
                if (modelList.isEmpty()) modelProblem = "Local Ollama returned no models."
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                modelProblem = "Local Ollama is unavailable on this device."
            } finally {
                checkingModels = false
            }
        }
    }

    fun chooseModel(model: String) {
        checkingModels = true
        modelProblem = null
        scope.launch {
            try {
                if (vision.verify(model)) {
                    cancelDescription(reply = true)
                    vision.saveModel(model)
                    selectedModel = model
                    checkedModel = model
                    visionSettings = false
                } else modelProblem = "This model does not advertise image support."
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                modelProblem = "Could not verify the local model."
            } finally {
                checkingModels = false
            }
        }
    }

    fun cancelAll() {
        cancelDescription(reply = false)
        photo = null
        dictate = null
        speech.cancel()
    }

    DisposableEffect(lifecycle, speech) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                cancelDescription(reply = true)
                if (dictate != null) {
                    finishDictation(Result.success(null))
                    speech.cancel()
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            cancelAll()
            cameraFile?.delete()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().testTag("digital-plate-screen"),
        topBar = {
            TopAppBar(
                title = {
                    Box {
                        TextButton(onClick = { chooseEdition = true }) { Text(mcc.app.programs.Language.text(edition.title) + " ▾") }
                        DropdownMenu(expanded = chooseEdition, onDismissRequest = { chooseEdition = false }) {
                            PlateEdition.values().filter { mcc.app.programs.ProgramMenu.installed(it.programId) }.forEach { item ->
                                DropdownMenuItem(text = { Text(mcc.app.programs.Language.text(item.title)) }, onClick = {
                                    chooseEdition = false
                                    edition = item
                                })
                            }
                        }
                    }
                },
                actions = {
                    if (packaged && edition == PlateEdition.MOBILE) IconButton(onClick = ::loadModels, enabled = !checkingModels) {
                        Icon(Icons.Filled.Settings, mcc.app.programs.Language.text("Photo recognition"))
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, mcc.app.programs.Language.text("Back")) }
                },
            )
        },
    ) { padding ->
        if (!packaged) {
            Box(Modifier.fillMaxSize().padding(padding).padding(16.dp), contentAlignment = Alignment.Center) {
                androidx.compose.material3.Button(onClick = { mcc.app.programs.ProgramMenu.visible = true }) { Text(mcc.app.programs.Language.text("Choose programs")) }
            }
        } else key(edition) {
            val client = remember(context, cameraAvailable, localSpeech, edition) {
                DigitalPlateWeb(context, cameraAvailable, localSpeech, onCall = { call, reply ->
                    when (call.operation) {
                        "photo", "gallery" -> {
                            if (photo != null || photoInProgress) {
                                reply(Result.failure(IllegalStateException("Photo selection is already open")))
                            } else {
                                photo = PlatePending(call, reply)
                                launchPhoto(call.operation)
                            }
                        }
                        "dictate" -> {
                            if (dictate != null || micPermissionInProgress) {
                                reply(Result.failure(IllegalStateException("Dictation is already running")))
                            } else {
                                dictate = PlatePending(call, reply)
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    startDictation()
                                } else {
                                    micPermissionInProgress = true
                                    try {
                                        permission.launch(Manifest.permission.RECORD_AUDIO)
                                    } catch (_: IllegalStateException) {
                                        micPermissionInProgress = false
                                        finishDictation(Result.failure(IllegalStateException("Microphone unavailable")))
                                    }
                                }
                            }
                        }
                        "describe" -> startDescription(call, reply)
                        "cancel" -> {
                            if (describing?.call?.id == call.id) cancelDescription(reply = false)
                            if (photo?.call?.id == call.id) finishPhoto(Result.success(null))
                            if (dictate?.call?.id == call.id) {
                                finishDictation(Result.success(null))
                                speech.cancel()
                            }
                        }
                    }
                }, cancelAll = ::cancelAll, edition = edition, exportDocument = { name, value, reply ->
                    if (document != null) reply(Result.failure(IllegalStateException("Save dialog already open")))
                    else {
                        document = value to reply
                        try { createDocument.launch(name) } catch (e: Exception) {
                            document = null
                            reply(Result.failure(e))
                        }
                    }
                })
            }
            AndroidView(
                factory = { ctx -> WebView(ctx).also(client::attach) },
                modifier = Modifier.fillMaxSize().padding(padding).testTag("digital-plate-web"),
                update = { client.updateVision(checkedModel != null && checkedModel == selectedModel) },
                onRelease = client::release,
            )
        }
    }
    if (visionSettings) AlertDialog(
        onDismissRequest = { if (!checkingModels) visionSettings = false },
        title = { Text(mcc.app.programs.Language.text("Photo recognition")) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(mcc.app.programs.Language.text("Choose an Ollama model that runs on this phone and accepts images."))
                checkedModel?.let { Text("Connected · $it") }
                if (checkingModels) Text(mcc.app.programs.Language.text("Checking local models…"))
                modelProblem?.let { Text(it) }
                modelList.forEach { model ->
                    TextButton(onClick = { chooseModel(model) }, enabled = !checkingModels,
                        modifier = Modifier.fillMaxWidth()) { Text(model) }
                }
                if (selectedModel != null) TextButton(onClick = {
                    cancelDescription(reply = true)
                    vision.saveModel(null)
                    selectedModel = null
                    checkedModel = null
                    visionSettings = false
                }, enabled = !checkingModels) { Text(mcc.app.programs.Language.text("Turn off recognition")) }
            }
        },
        confirmButton = { TextButton(onClick = { visionSettings = false }, enabled = !checkingModels) { Text(mcc.app.programs.Language.text("Close")) } },
    )
}
