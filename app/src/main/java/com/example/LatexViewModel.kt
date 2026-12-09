package com.example

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

sealed class CompileState {
    object Idle : CompileState()
    object Compiling : CompileState()
    object Success : CompileState()
    data class Error(val log: String) : CompileState()
}

enum class CompileMode {
    AUTO, ONLINE, OFFLINE
}

data class LatexTemplate(
    val id: String,
    val title: String,
    val subtitle: String,
    val fileName: String,
    val content: String
)

class LatexViewModel : ViewModel() {

    private val _compileMode = MutableStateFlow(CompileMode.AUTO)
    val compileMode: StateFlow<CompileMode> = _compileMode.asStateFlow()

    private val _compileLog = MutableStateFlow("note: Ready to invoke Tectonic LaTeX compiler engine.\nnote: Waiting for user action...")
    val compileLog: StateFlow<String> = _compileLog.asStateFlow()

    private val _compileStage = MutableStateFlow("Ready")
    val compileStage: StateFlow<String> = _compileStage.asStateFlow()

    private val _currentUri = MutableStateFlow<Uri?>(null)
    val currentUri: StateFlow<Uri?> = _currentUri.asStateFlow()

    private val _fileName = MutableStateFlow("untitled.tex")
    val fileName: StateFlow<String> = _fileName.asStateFlow()

    private val _latexContent = MutableStateFlow(DEFAULT_LATEX_TEMPLATE)
    val latexContent: StateFlow<String> = _latexContent.asStateFlow()

    private val _documentVersion = MutableStateFlow(0)
    val documentVersion: StateFlow<Int> = _documentVersion.asStateFlow()

    private val _isDirty = MutableStateFlow(false)
    val isDirty: StateFlow<Boolean> = _isDirty.asStateFlow()

    private val _isEditing = MutableStateFlow(false)
    val isEditing: StateFlow<Boolean> = _isEditing.asStateFlow()

    private val _compileState = MutableStateFlow<CompileState>(CompileState.Idle)
    val compileState: StateFlow<CompileState> = _compileState.asStateFlow()

    private val _pdfFile = MutableStateFlow<File?>(null)
    val pdfFile: StateFlow<File?> = _pdfFile.asStateFlow()

    // Hoisted editor state so switching between Editor and Preview preserves cursor & undo/redo history
    private val _editorTextFieldValue = MutableStateFlow(
        TextFieldValue(
            text = DEFAULT_LATEX_TEMPLATE,
            selection = TextRange(DEFAULT_LATEX_TEMPLATE.length)
        )
    )
    val editorTextFieldValue: StateFlow<TextFieldValue> = _editorTextFieldValue.asStateFlow()

    private val undoStack = ArrayList<TextFieldValue>()
    private val redoStack = ArrayList<TextFieldValue>()

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()

    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private var savedBaselineContent: String = DEFAULT_LATEX_TEMPLATE
    private var lastCompiledContent: String? = null
    private var lastCompiledMode: CompileMode? = null
    private var hasInitialized = false

    private val compileMutex = Mutex()
    private var compileJob: Job? = null
    private var loadJob: Job? = null
    private var prewarmJob: Job? = null
    private val activeProcessRef = AtomicReference<Process?>(null)
    private val activeHttpCalls = Collections.synchronizedSet(HashSet<Call>())

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    fun setCompileMode(mode: CompileMode) {
        _compileMode.value = mode
    }

    fun setEditing(editing: Boolean) {
        _isEditing.value = editing
    }

    fun initializeOnce(context: Context, intentUri: Uri?) {
        prewarmEngine(context)
        if (hasInitialized && intentUri == null) return
        hasInitialized = true
        if (intentUri != null) {
            loadFromUri(context, intentUri)
        } else {
            compileLatex(context)
        }
    }

    fun updateContent(newContent: String) {
        if (_latexContent.value != newContent) {
            _latexContent.value = newContent
            _isDirty.value = newContent != savedBaselineContent
        }
    }

    fun onEditorValueChange(newValue: TextFieldValue, recordHistory: Boolean = true) {
        val prev = _editorTextFieldValue.value
        val textChanged = newValue.text != prev.text
        if (recordHistory && textChanged) {
            // Strip IME composition spans when storing snapshots so undo/redo never restores stale composition ranges
            undoStack.add(prev.copy(composition = null))
            if (undoStack.size > 60) {
                undoStack.removeAt(0)
            }
            redoStack.clear()
            syncHistoryFlags()
        }
        _editorTextFieldValue.value = newValue
        if (textChanged) {
            updateContent(newValue.text)
        }
    }

    fun performUndo() {
        if (undoStack.isNotEmpty()) {
            val previous = undoStack.removeAt(undoStack.lastIndex)
            redoStack.add(_editorTextFieldValue.value.copy(composition = null))
            _editorTextFieldValue.value = previous
            updateContent(previous.text)
            syncHistoryFlags()
        }
    }

    fun performRedo() {
        if (redoStack.isNotEmpty()) {
            val next = redoStack.removeAt(redoStack.lastIndex)
            undoStack.add(_editorTextFieldValue.value.copy(composition = null))
            _editorTextFieldValue.value = next
            updateContent(next.text)
            syncHistoryFlags()
        }
    }

    private fun resetEditorDocument(newText: String) {
        undoStack.clear()
        redoStack.clear()
        syncHistoryFlags()
        _editorTextFieldValue.value = TextFieldValue(
            text = newText,
            selection = TextRange(newText.length)
        )
        _latexContent.value = newText
        _documentVersion.value++
    }

    private fun syncHistoryFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    fun prewarmEngine(context: Context) {
        if (prewarmJob != null || LocalLatexCompiler.isCacheReady(context)) return
        val appContext = context.applicationContext
        prewarmJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                LocalLatexCompiler.ensureCacheExtracted(appContext)
            } catch (e: Exception) {
                Log.w("LatexViewModel", "Background prewarm skipped: ${e.message}")
            }
        }
    }

    fun loadFromUri(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        loadJob?.cancel()
        cancelActiveCompilationAsync()

        loadJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val content = readTextFromUri(appContext, uri)
                val name = if (content != null) getFileNameFromUri(appContext, uri) else null
                content to name
            }
            currentCoroutineContext().ensureActive()
            val (content, resolvedName) = loaded
            if (content != null && resolvedName != null) {
                _currentUri.value = uri
                _fileName.value = resolvedName
                savedBaselineContent = content
                resetEditorDocument(content)
                _isDirty.value = false
                compileLatex(appContext, content, force = true)
            } else {
                _compileState.value = CompileState.Error("Failed to read LaTeX file from path.")
            }
        }
    }

    fun createNewDocument() {
        loadJob?.cancel()
        cancelActiveCompilationAsync()
        _currentUri.value = null
        _fileName.value = "untitled.tex"
        savedBaselineContent = DEFAULT_LATEX_TEMPLATE
        resetEditorDocument(DEFAULT_LATEX_TEMPLATE)
        lastCompiledContent = null
        lastCompiledMode = null
        _isDirty.value = false
        _pdfFile.value = null
        _compileState.value = CompileState.Idle
        _compileStage.value = "Ready"
        _isEditing.value = true
    }

    fun applyTemplate(context: Context, template: LatexTemplate, autoCompile: Boolean = true) {
        loadJob?.cancel()
        cancelActiveCompilationAsync()
        _currentUri.value = null
        _fileName.value = template.fileName
        savedBaselineContent = template.content
        resetEditorDocument(template.content)
        lastCompiledContent = null
        lastCompiledMode = null
        _isDirty.value = false
        if (autoCompile) {
            _isEditing.value = false
            compileLatex(context, template.content, force = true)
        } else {
            _pdfFile.value = null
            _compileState.value = CompileState.Idle
            _compileStage.value = "Ready"
            _isEditing.value = true
        }
    }

    private fun cancelActiveCompilationAsync() {
        compileJob?.cancel()
        activeProcessRef.getAndSet(null)?.destroyForcibly()
        synchronized(activeHttpCalls) {
            activeHttpCalls.toList().forEach { it.cancel() }
            activeHttpCalls.clear()
        }
    }

    fun compileLatex(context: Context, sourceOverride: String? = null, force: Boolean = false) {
        val appContext = context.applicationContext
        if (sourceOverride != null) {
            updateContent(sourceOverride)
        }
        val currentContent = _latexContent.value
        val mode = _compileMode.value

        if (!force &&
            _compileState.value is CompileState.Success &&
            _pdfFile.value?.exists() == true &&
            currentContent == lastCompiledContent &&
            mode == lastCompiledMode
        ) {
            return
        }

        val previousJob = compileJob
        previousJob?.cancel()
        activeProcessRef.getAndSet(null)?.destroyForcibly()
        synchronized(activeHttpCalls) {
            activeHttpCalls.toList().forEach { it.cancel() }
            activeHttpCalls.clear()
        }

        compileJob = viewModelScope.launch {
            previousJob?.cancelAndJoin()
            compileMutex.withLock {
                currentCoroutineContext().ensureActive()

                // Persistent content-hash PDF cache hit -> < 5 ms across app launches, templates, and undo
                if (!force) {
                    val cachedPdf = withContext(Dispatchers.IO) {
                        lookupPersistentPdfCache(appContext, currentContent, mode)
                    }
                    if (cachedPdf != null) {
                        currentCoroutineContext().ensureActive()
                        _pdfFile.value = cachedPdf
                        lastCompiledContent = currentContent
                        lastCompiledMode = mode
                        _compileLog.value = "[CACHE HIT] Loaded compiled PDF from persistent cache (${cachedPdf.length()} bytes)."
                        _compileStage.value = "Done"
                        _compileState.value = CompileState.Success
                        return@withLock
                    }
                }

                _compileState.value = CompileState.Compiling
                _compileStage.value = when (mode) {
                    CompileMode.OFFLINE -> "Preparing offline Tectonic engine..."
                    CompileMode.ONLINE, CompileMode.AUTO -> "Connecting to remote compiler..."
                }
                _compileLog.value = "note: Starting compilation in ${mode.name} mode..."

                if (mode == CompileMode.OFFLINE) {
                    executeLocalCompile(appContext, currentContent, mode)
                    return@withLock
                }

                withContext(Dispatchers.IO) {
                    val errorSummary = StringBuilder()

                    val ytotechSpec = "latex.ytotech.com" to buildYtotechRequest(currentContent)
                    val texliveSpec = "texlive.net" to buildTexliveNetRequest(currentContent)
                    val latexOnlineReq = buildLatexOnlineRequest(currentContent)
                    val latexOnlineSpec = latexOnlineReq?.let { "latexonline.cc" to it }

                    val hasHeavyPackages = currentContent.contains("\\begin{tikzpicture}") ||
                        currentContent.contains("\\usepackage{tikz}") ||
                        currentContent.contains("\\includegraphics") ||
                        currentContent.contains("\\begin{tabular") ||
                        currentContent.contains("\\begin{frame}") ||
                        currentContent.contains("\\definecolor")

                    val isCompactSimple = !hasHeavyPackages &&
                        currentContent.length <= 2500 &&
                        latexOnlineSpec != null

                    val primaryRace = if (isCompactSimple) {
                        listOf(latexOnlineSpec!!, ytotechSpec)
                    } else {
                        listOf(ytotechSpec, texliveSpec)
                    }

                    val backupProvider = if (isCompactSimple) texliveSpec else latexOnlineSpec

                    if (raceRemoteProviders(
                            appContext = appContext,
                            providers = primaryRace,
                            compiledSource = currentContent,
                            compiledMode = mode,
                            errorSummary = errorSummary
                        )
                    ) {
                        return@withContext
                    }

                    if (backupProvider != null &&
                        raceRemoteProviders(
                            appContext = appContext,
                            providers = listOf(backupProvider),
                            compiledSource = currentContent,
                            compiledMode = mode,
                            errorSummary = errorSummary
                        )
                    ) {
                        return@withContext
                    }

                    currentCoroutineContext().ensureActive()
                    val combinedError = errorSummary.toString()
                    if (mode == CompileMode.AUTO) {
                        _compileStage.value = "Falling back to offline Tectonic..."
                        _compileLog.value = "warning: Remote compilation failed:\n$combinedError\nnote: Falling back to local Tectonic offline engine..."
                        executeLocalCompile(appContext, currentContent, mode)
                    } else {
                        _compileStage.value = "Failed"
                        _compileLog.value = "error: Remote compilation failed:\n$combinedError"
                        _compileState.value = CompileState.Error(combinedError)
                    }
                }
            }
        }
    }

    private fun buildYtotechRequest(source: String): Request {
        val payload = JSONObject()
            .put("compiler", "pdflatex")
            .put(
                "resources",
                JSONArray().put(
                    JSONObject()
                        .put("main", true)
                        .put("content", source)
                )
            )
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        return Request.Builder()
            .url("https://latex.ytotech.com/builds/sync")
            .post(payload)
            .build()
    }

    private fun buildLatexOnlineRequest(source: String): Request? {
        val encoded = URLEncoder.encode(source, "UTF-8")
        if (encoded.length > 8192) return null
        return Request.Builder()
            .url("https://latexonline.cc/compile?text=$encoded")
            .get()
            .build()
    }

    private fun buildTexliveNetRequest(source: String): Request {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("filecontents[]", source)
            .addFormDataPart("filename[]", "document.tex")
            .addFormDataPart("engine", "pdflatex")
            .addFormDataPart("return", "pdf")
            .build()

        return Request.Builder()
            .url("https://texlive.net/cgi-bin/latexcgi")
            .header("User-Agent", "Mozilla/5.0")
            .post(body)
            .build()
    }

    private suspend fun raceRemoteProviders(
        appContext: Context,
        providers: List<Pair<String, Request>>,
        compiledSource: String,
        compiledMode: CompileMode,
        errorSummary: StringBuilder
    ): Boolean = coroutineScope {
        if (providers.isEmpty()) return@coroutineScope false
        val startMs = System.currentTimeMillis()
        val names = providers.joinToString(" + ") { it.first }
        _compileStage.value = if (providers.size > 1) {
            "Compiling remotely ($names)..."
        } else {
            "Compiling via ${providers.first().first}..."
        }
        _compileLog.value = "[INFO] Racing remote compiler(s): $names..."

        val results = Channel<Pair<String, ByteArray?>>(providers.size)
        val errors = Collections.synchronizedList(ArrayList<String>())

        val jobs = providers.map { (providerName, request) ->
            launch(Dispatchers.IO) {
                var activeCall: Call? = null
                try {
                    currentCoroutineContext().ensureActive()
                    val call = okHttpClient.newCall(request)
                    activeCall = call
                    activeHttpCalls.add(call)
                    call.execute().use { response ->
                        currentCoroutineContext().ensureActive()
                        if (response.isSuccessful) {
                            val bytes = response.body?.bytes()
                            val isPdf = bytes != null && bytes.size >= 4 &&
                                bytes[0] == '%'.code.toByte() &&
                                bytes[1] == 'P'.code.toByte() &&
                                bytes[2] == 'D'.code.toByte() &&
                                bytes[3] == 'F'.code.toByte()
                            if (isPdf) {
                                results.send(providerName to bytes)
                                return@launch
                            } else {
                                val err = bytes?.decodeToString()?.take(600) ?: "Non-PDF response"
                                errors.add("[$providerName error]: $err")
                            }
                        } else {
                            val err = response.body?.string()?.take(600) ?: "Status ${response.code}"
                            errors.add("[$providerName HTTP ${response.code}]: $err")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors.add("[$providerName error]: ${e.localizedMessage}")
                } finally {
                    if (activeCall != null) {
                        activeHttpCalls.remove(activeCall)
                    }
                }
                results.send(providerName to null)
            }
        }

        var winner: Pair<String, ByteArray>? = null
        repeat(providers.size) {
            val (name, bytes) = results.receive()
            if (bytes != null && winner == null) {
                winner = name to bytes
                // Cancel slower sibling HTTP calls immediately
                jobs.forEach { it.cancel() }
                synchronized(activeHttpCalls) {
                    activeHttpCalls.toList().forEach { it.cancel() }
                }
                return@repeat
            }
        }

        if (winner != null) {
            val (winnerName, pdfBytes) = winner!!
            currentCoroutineContext().ensureActive()
            val tempPdfFile = File(appContext.cacheDir, "compiled_${System.currentTimeMillis()}.pdf")
            appContext.cacheDir.listFiles { file ->
                file.name.startsWith("compiled_") && file.name.endsWith(".pdf")
            }?.forEach { it.delete() }
            tempPdfFile.writeBytes(pdfBytes)

            val elapsedMs = System.currentTimeMillis() - startMs
            Log.i(
                "LatexTiming",
                "remoteCompile provider=$winnerName raced=${providers.size} totalMs=$elapsedMs sizeBytes=${tempPdfFile.length()}"
            )
            storePersistentPdfCache(appContext, compiledSource, compiledMode, tempPdfFile)
            _pdfFile.value = tempPdfFile
            lastCompiledContent = compiledSource
            lastCompiledMode = compiledMode
            _compileLog.value = "[INFO] Compiled via $winnerName in ${elapsedMs}ms.\n[SUCCESS] PDF ready (${tempPdfFile.length()} bytes)."
            _compileStage.value = "Done"
            _compileState.value = CompileState.Success
            true
        } else {
            errors.forEach { errorSummary.append(it).append('\n') }
            false
        }
    }

    private suspend fun executeLocalCompile(context: Context, content: String, mode: CompileMode) {
        withContext(Dispatchers.IO) {
            val jobContext = currentCoroutineContext()
            try {
                jobContext.ensureActive()
                val logBuilder = StringBuilder()
                val pdfFile = LocalLatexCompiler.compile(
                    context = context,
                    source = content,
                    logBuilder = logBuilder,
                    activeProcessRef = activeProcessRef,
                    isCancelled = {
                        val active = try {
                            jobContext.ensureActive()
                            true
                        } catch (_: CancellationException) {
                            false
                        }
                        !active || Thread.currentThread().isInterrupted
                    },
                    onStageChange = { stage -> _compileStage.value = stage },
                    onLogUpdate = { snapshot -> _compileLog.value = snapshot }
                )
                jobContext.ensureActive()
                storePersistentPdfCache(context, content, mode, pdfFile)
                _pdfFile.value = pdfFile
                lastCompiledContent = content
                lastCompiledMode = mode
                _compileLog.value = logBuilder.toString()
                _compileStage.value = "Done"
                _compileState.value = CompileState.Success
            } catch (e: CancellationException) {
                activeProcessRef.getAndSet(null)?.destroyForcibly()
                throw e
            } catch (e: java.util.concurrent.CancellationException) {
                activeProcessRef.getAndSet(null)?.destroyForcibly()
                throw CancellationException(e.message)
            } catch (e: InterruptedException) {
                activeProcessRef.getAndSet(null)?.destroyForcibly()
                throw CancellationException("Compilation interrupted")
            } catch (e: Exception) {
                jobContext.ensureActive()
                val errorMsg = "error: Tectonic offline compilation failed: ${e.localizedMessage}"
                _compileLog.value = errorMsg
                _compileStage.value = "Failed"
                _compileState.value = CompileState.Error(errorMsg)
            }
        }
    }

    private fun getPersistentPdfCacheDir(context: Context): File {
        val root = context.noBackupFilesDir ?: context.filesDir
        return File(root, "pdf_cache").apply { mkdirs() }
    }

    private fun cacheKeyHash(source: String, mode: CompileMode): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${mode.name}:$source".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun lookupPersistentPdfCache(context: Context, source: String, mode: CompileMode): File? {
        val cacheFile = File(getPersistentPdfCacheDir(context), "${cacheKeyHash(source, mode)}.pdf")
        if (cacheFile.exists() && cacheFile.length() > 0L) {
            cacheFile.setLastModified(System.currentTimeMillis())
            Log.i("LatexTiming", "persistentCacheHit mode=${mode.name} sizeBytes=${cacheFile.length()}")
            return cacheFile
        }
        return null
    }

    private fun storePersistentPdfCache(context: Context, source: String, mode: CompileMode, pdfFile: File) {
        try {
            val cacheDir = getPersistentPdfCacheDir(context)
            val target = File(cacheDir, "${cacheKeyHash(source, mode)}.pdf")
            val tmp = File(cacheDir, "${target.name}.tmp")
            pdfFile.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".pdf") } ?: return
            if (files.size > 20) {
                files.sortedBy { it.lastModified() }
                    .take(files.size - 20)
                    .forEach { it.delete() }
            }
        } catch (e: Exception) {
            Log.w("LatexViewModel", "Failed to store persistent PDF cache: ${e.message}")
        }
    }

    fun saveEdits(
        context: Context,
        contentOverride: String? = null,
        onSuccess: () -> Unit = {},
        onFailure: (String) -> Unit = {}
    ) {
        if (contentOverride != null) {
            updateContent(contentOverride)
        }
        val uri = _currentUri.value
        val content = _latexContent.value
        if (uri == null) {
            onFailure("No original file associated. Use 'Save As' to export your changes.")
            return
        }

        val appContext = context.applicationContext
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                writeTextToUri(appContext, uri, content)
            }
            if (success) {
                savedBaselineContent = content
                _isDirty.value = false
                onSuccess()
            } else {
                onFailure("Unable to save changes to origin URI. Make sure you have grant permissions.")
            }
        }
    }

    fun saveAsUri(
        context: Context,
        destinationUri: Uri,
        contentOverride: String? = null,
        onSuccess: () -> Unit = {},
        onFailure: (String) -> Unit = {}
    ) {
        if (contentOverride != null) {
            updateContent(contentOverride)
        }
        val appContext = context.applicationContext
        val content = _latexContent.value

        viewModelScope.launch {
            val (success, resolvedName) = withContext(Dispatchers.IO) {
                val ok = writeTextToUri(appContext, destinationUri, content)
                val name = if (ok) getFileNameFromUri(appContext, destinationUri) else null
                ok to name
            }
            if (success && resolvedName != null) {
                _currentUri.value = destinationUri
                _fileName.value = resolvedName
                savedBaselineContent = content
                _isDirty.value = false
                onSuccess()
            } else {
                onFailure("Failed to write to destination.")
            }
        }
    }

    fun exportPdfToUri(context: Context, destinationUri: Uri, onSuccess: () -> Unit = {}, onFailure: (String) -> Unit = {}) {
        val pdfFileVal = _pdfFile.value
        if (pdfFileVal == null || !pdfFileVal.exists()) {
            onFailure("No compiled PDF available to export. Please compile the document first.")
            return
        }

        val appContext = context.applicationContext
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                try {
                    appContext.contentResolver.openOutputStream(destinationUri)?.use { outputStream ->
                        pdfFileVal.inputStream().use { inputStream ->
                            inputStream.copyTo(outputStream)
                        }
                        true
                    } ?: false
                } catch (e: Exception) {
                    Log.e("LatexViewModel", "Error exporting PDF to URI: $destinationUri", e)
                    false
                }
            }
            if (success) {
                onSuccess()
            } else {
                onFailure("Failed to write PDF to destination.")
            }
        }
    }

    private fun readTextFromUri(context: Context, uri: Uri): String? {
        return try {
            try {
                val takeFlags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, takeFlags)
            } catch (e: Exception) {
                Log.d("LatexViewModel", "Could not take persistable URI permission: ${e.message}")
            }

            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                    reader.readText()
                }
            }
        } catch (e: Exception) {
            Log.e("LatexViewModel", "Error reading URI: $uri", e)
            null
        }
    }

    private fun writeTextToUri(context: Context, uri: Uri, content: String): Boolean {
        val bytes = content.toByteArray(Charsets.UTF_8)
        for (mode in arrayOf("rwt", "wt", "w")) {
            try {
                val written = context.contentResolver.openOutputStream(uri, mode)?.use { outputStream ->
                    outputStream.write(bytes)
                    true
                }
                if (written == true) return true
            } catch (_: Exception) {
                // Try next mode supported by the SAF provider
            }
        }
        Log.e("LatexViewModel", "Error writing URI with all modes: $uri")
        return false
    }

    private fun getFileNameFromUri(context: Context, uri: Uri): String {
        var name = "document.tex"
        if (uri.scheme == "content") {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        name = it.getString(nameIndex) ?: name
                    }
                }
            }
        } else {
            val path = uri.path
            if (path != null) {
                val cut = path.lastIndexOf('/')
                if (cut != -1) {
                    name = path.substring(cut + 1)
                }
            }
        }
        return name
    }

    override fun onCleared() {
        super.onCleared()
        loadJob?.cancel()
        cancelActiveCompilationAsync()
    }

    companion object {
        val DEFAULT_LATEX_TEMPLATE = """
\documentclass{article}
\begin{document}
Hello World!
\end{document}
""".trimIndent()

        val BUILT_IN_TEMPLATES = listOf(
            LatexTemplate(
                id = "article",
                title = "Academic Article",
                subtitle = "Clean article with sections, math & abstract",
                fileName = "article.tex",
                content = """
\documentclass[11pt]{article}
\usepackage{amsmath, amssymb}
\usepackage[margin=1in]{geometry}

\title{An Elegant \LaTeX{} Document}
\author{Author Name}
\date{\today}

\begin{document}
\maketitle

\begin{abstract}
A concise summary of the paper's key motivation and findings.
\end{abstract}

\section{Introduction}
Write your introduction here. Inline math like ${'$'}E = mc^2${'$'} renders cleanly alongside displayed equations:
\begin{equation}
\int_{-\infty}^{\infty} e^{-x^2}\,dx = \sqrt{\pi}
\end{equation}

\section{Results}
\begin{itemize}
    \item Fast offline compilation with Tectonic.
    \item Crisp vector-rendered PDF preview.
\end{itemize}

\end{document}
                """.trimIndent()
            ),
            LatexTemplate(
                id = "math",
                title = "Math & Equations Sheet",
                subtitle = "Align environments, matrices, theorems & proofs",
                fileName = "math_notes.tex",
                content = """
\documentclass[11pt]{article}
\usepackage{amsmath, amssymb, amsthm}
\usepackage[margin=0.9in]{geometry}

\newtheorem{theorem}{Theorem}

\begin{document}
\section*{Linear Algebra \& Calculus Notes}

\begin{theorem}[Euler's Identity]
For any real number ${'$'}\theta${'$'}, ${'$'}e^{i\theta} = \cos\theta + i\sin\theta${'$'}. Setting ${'$'}\theta = \pi${'$'} yields:
\[
e^{i\pi} + 1 = 0
\]
\end{theorem}

\subsection*{Aligned System}
\begin{align}
\nabla \cdot \mathbf{E} &= \frac{\rho}{\varepsilon_0} \\
\nabla \times \mathbf{B} &= \mu_0\mathbf{J} + \mu_0\varepsilon_0\frac{\partial \mathbf{E}}{\partial t}
\end{align}

\subsection*{Matrix Example}
\[
A = \begin{pmatrix}
\cos\theta & -\sin\theta \\
\sin\theta & \cos\theta
\end{pmatrix}
\]

\end{document}
                """.trimIndent()
            ),
            LatexTemplate(
                id = "beamer",
                title = "Beamer Presentation",
                subtitle = "16:9 slide deck with frames and bullet blocks",
                fileName = "slides.tex",
                content = """
\documentclass[aspectratio=169]{beamer}
\usetheme{Madrid}

\title{Mobile \LaTeX{} Presentation}
\author{Presenter Name}
\date{\today}

\begin{document}

\begin{frame}
\titlepage
\end{frame}

\begin{frame}{Key Highlights}
\begin{itemize}
    \item Compiled natively on Android
    \item Full support for mathematical typesetting: ${'$'}\sum_{n=1}^{\infty} \frac{1}{n^2} = \frac{\pi^2}{6}${'$'}
    \item Instant pinch-to-zoom slide inspection
\end{itemize}
\end{frame}

\end{document}
                """.trimIndent()
            ),
            LatexTemplate(
                id = "benchmark100",
                title = "100-Page Benchmark",
                subtitle = "Compare online vs offline speed on 100 rendered pages",
                fileName = "benchmark_100_pages.tex",
                content = """
\documentclass[11pt]{article}
\usepackage[margin=1in]{geometry}
\usepackage{amsmath}

\title{100-Page Performance Benchmark}
\author{LaTeX Editor Android}
\date{\today}

\begin{document}
\maketitle
\tableofcontents
\newpage

\newcount\pageidx
\pageidx=1
\loop
\section*{Benchmark Page \the\pageidx}
\addcontentsline{toc}{section}{Benchmark Page \the\pageidx}
This is page \the\pageidx{} of 100 generated to benchmark online vs.\ offline compilation speed, PDF page caching, and smooth multi-page scrolling.

\begin{equation}
E_{\the\pageidx} = \sum_{k=1}^{\the\pageidx} \frac{1}{k^2} + \int_{0}^{1} x^{\the\pageidx}\,dx
\end{equation}

Consistent multi-page typesetting check across 100 consecutive pages.
\newpage
\advance\pageidx by 1
\ifnum\pageidx<101\repeat

\end{document}
                """.trimIndent()
            ),
            LatexTemplate(
                id = "blank",
                title = "Minimal Hello World",
                subtitle = "Barebones starter document",
                fileName = "untitled.tex",
                content = DEFAULT_LATEX_TEMPLATE
            )
        )
    }
}
