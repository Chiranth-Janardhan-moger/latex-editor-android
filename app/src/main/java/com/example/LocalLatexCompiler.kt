package com.example

import android.content.Context
import android.system.Os
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

internal data class BundleIndexEntry(
    val fileName: String,
    val offset: Long,
    val size: Long
)

object LocalLatexCompiler {

    private const val SENTINEL_PREFIX = ".extracted_v2_"
    private const val STREAM_BUFFER_SIZE = 32 * 1024
    private const val LOG_THROTTLE_MS = 100L
    private const val PREFERRED_PROXY_PORT = 47831
    private const val MAX_INCREMENTAL_FETCH_ROUNDS = 15
    private const val DEFAULT_REMOTE_TAR_URL = "https://data1.fullyjustified.net/tlextras-2022.0r0.tar"
    private const val CANONICAL_URL_FILE = "https,58,,47,,47,relay.fullyjustified.net,47,default_bundle_v33.tar"
    private const val DEFAULT_BUNDLE_DIGEST = "6ffe055852f8faf66c0acbe1a7fb27f87b869a90bad1204f3bf4d9683f597c7c"

    private val cacheLock = Any()
    private val indexCacheLock = Any()
    private var proxyServerSocket: ServerSocket? = null
    private var proxyPort: Int = -1

    @Volatile
    private var proxyCacheDir: File? = null

    private val rangeHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val missingFilePatterns = listOf(
        Regex("""File [`']([^`'\s]+)['`]\s+not found""", RegexOption.IGNORE_CASE),
        Regex("""can't find file [`']([^`'\s]+)['`]""", RegexOption.IGNORE_CASE),
        Regex("""cannot find file [`']([^`'\s]+)['`]""", RegexOption.IGNORE_CASE),
        Regex("""! I can't find file [`']([^`'\s]+)['`]""", RegexOption.IGNORE_CASE),
        Regex("""cannot open (?:file )?[`']?([^`'\s"]+)""", RegexOption.IGNORE_CASE)
    )

    @Synchronized
    private fun getProxyPort(): Int {
        if (proxyServerSocket != null && !proxyServerSocket!!.isClosed) {
            return proxyPort
        }
        val serverSocket = try {
            ServerSocket(PREFERRED_PROXY_PORT)
        } catch (_: Exception) {
            ServerSocket(0)
        }
        proxyServerSocket = serverSocket
        proxyPort = serverSocket.localPort

        thread(isDaemon = true, name = "TectonicProxyAccept") {
            while (!serverSocket.isClosed) {
                try {
                    val client = serverSocket.accept()
                    thread(isDaemon = true, name = "TectonicProxyClient") {
                        handleProxyClient(client)
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
        return proxyPort
    }

    private fun handleProxyClient(client: Socket) {
        try {
            client.soTimeout = 15000
            val input = BufferedReader(InputStreamReader(client.getInputStream()))
            val firstLine = input.readLine() ?: return
            val parts = firstLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = input.readLine()
                if (line.isNullOrEmpty()) break
                val split = line.indexOf(":")
                if (split > 0) {
                    headers[line.substring(0, split).trim()] = line.substring(split + 1).trim()
                }
            }

            val isIndexCheck = !headers.containsKey("Range") && path.endsWith(".index.gz")
            val isShaCheck = path.endsWith("sha256sum", ignoreCase = true) || path.endsWith("SHA256SUM")

            if (isShaCheck) {
                val out = client.getOutputStream()
                out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }

            val cacheDirSnapshot = proxyCacheDir
            val cachedIndexFile = if (cacheDirSnapshot != null) {
                File(cacheDirSnapshot, "cached_index_${path.hashCode()}.bin")
            } else {
                null
            }

            if (isIndexCheck && cachedIndexFile != null) {
                val bytes = synchronized(indexCacheLock) {
                    if (cachedIndexFile.exists() && cachedIndexFile.length() > 0L) {
                        cachedIndexFile.readBytes()
                    } else {
                        null
                    }
                }
                if (bytes != null) {
                    val out = client.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\n".toByteArray())
                    out.write("Content-Length: ${bytes.size}\r\n".toByteArray())
                    out.write("Connection: close\r\n\r\n".toByteArray())
                    if (method != "HEAD") {
                        out.write(bytes)
                    }
                    out.flush()
                    return
                }
            }

            val targetUrl = URL("https://relay.fullyjustified.net$path")
            val connection = targetUrl.openConnection() as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 10000
            connection.requestMethod = method
            connection.instanceFollowRedirects = true

            var hasUserAgent = false
            for ((k, v) in headers) {
                if (k.equals("User-Agent", ignoreCase = true)) {
                    hasUserAgent = true
                }
                if (!k.equals("Host", ignoreCase = true) && !k.equals("Connection", ignoreCase = true)) {
                    connection.setRequestProperty(k, v)
                }
            }
            if (!hasUserAgent) {
                connection.setRequestProperty("User-Agent", "tectonic/0.16.9")
            }
            connection.setRequestProperty("Connection", "close")

            val responseCode = connection.responseCode
            val responseMessage = connection.responseMessage ?: "OK"
            val out = client.getOutputStream()
            out.write("HTTP/1.1 $responseCode $responseMessage\r\n".toByteArray())

            for ((k, vList) in connection.headerFields) {
                if (k != null && !k.equals("Transfer-Encoding", ignoreCase = true) && !k.equals("Connection", ignoreCase = true)) {
                    for (v in vList) {
                        out.write("$k: $v\r\n".toByteArray())
                    }
                }
            }
            out.write("Connection: close\r\n\r\n".toByteArray())

            if (method != "HEAD") {
                val inputStream = if (responseCode >= 400) connection.errorStream else connection.inputStream
                if (inputStream != null) {
                    if (isIndexCheck && responseCode == 200 && cachedIndexFile != null && cacheDirSnapshot != null) {
                        val bytes = inputStream.readBytes()
                        synchronized(indexCacheLock) {
                            val tmp = File(cacheDirSnapshot, "${cachedIndexFile.name}.tmp")
                            tmp.writeBytes(bytes)
                            tmp.renameTo(cachedIndexFile)
                        }
                        out.write(bytes)
                    } else {
                        inputStream.copyTo(out)
                    }
                }
            }
            out.flush()
        } catch (_: Exception) {
            try {
                client.getOutputStream().write(
                    "HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray()
                )
            } catch (_: Exception) {
            }
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun getCacheParentDir(context: Context): File {
        return context.noBackupFilesDir ?: context.filesDir
    }

    private fun getSentinelName(): String = "$SENTINEL_PREFIX${BuildConfig.VERSION_CODE}"

    fun isCacheReady(context: Context): Boolean {
        val cacheDir = File(getCacheParentDir(context), "Tectonic")
        return File(cacheDir, getSentinelName()).exists()
    }

    /**
     * Streams tectonic_cache.zip directly into persistent no-backup storage without
     * copying an intermediate zip file to disk, guarded by a versioned sentinel file.
     * Preserves any packages downloaded dynamically in prior sessions if upgrading in-place.
     */
    fun ensureCacheExtracted(
        context: Context,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
        onStatus: ((String) -> Unit)? = null
    ): File {
        val cacheParent = getCacheParentDir(context)
        val cacheDir = File(cacheParent, "Tectonic")
        val sentinelName = getSentinelName()
        val sentinel = File(cacheDir, sentinelName)
        if (sentinel.exists() && cacheDir.isDirectory) {
            return cacheDir
        }

        synchronized(cacheLock) {
            if (sentinel.exists() && cacheDir.isDirectory) {
                return cacheDir
            }

            onStatus?.invoke("Extracting offline LaTeX engine cache (first run only)...")

            val tempDir = File(cacheParent, "Tectonic.tmp")
            if (tempDir.exists()) {
                tempDir.deleteRecursively()
            }
            tempDir.mkdirs()

            try {
                val canonicalRoot = tempDir.canonicalPath + File.separator
                val buffer = ByteArray(STREAM_BUFFER_SIZE)

                context.assets.open("tectonic_cache.zip").use { rawAsset ->
                    ZipInputStream(BufferedInputStream(rawAsset, STREAM_BUFFER_SIZE)).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (isCancelled()) {
                                throw CancellationException("Cache extraction cancelled")
                            }
                            val target = File(tempDir, entry.name)
                            if (!target.canonicalPath.startsWith(canonicalRoot)) {
                                throw SecurityException("Blocked unsafe zip entry: ${entry.name}")
                            }
                            if (entry.isDirectory) {
                                target.mkdirs()
                            } else {
                                target.parentFile?.mkdirs()
                                BufferedOutputStream(FileOutputStream(target), STREAM_BUFFER_SIZE).use { bos ->
                                    var count: Int
                                    while (zis.read(buffer).also { count = it } != -1) {
                                        bos.write(buffer, 0, count)
                                    }
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                }

                // Preserve any previously downloaded files/manifest entries when upgrading sentinel version
                val existingFiles = File(cacheDir, "files")
                if (existingFiles.exists()) {
                    existingFiles.copyRecursively(File(tempDir, "files"), overwrite = false)
                }

                if (cacheDir.exists()) {
                    cacheDir.deleteRecursively()
                }
                if (!tempDir.renameTo(cacheDir)) {
                    tempDir.copyRecursively(cacheDir, overwrite = true)
                    tempDir.deleteRecursively()
                }
                // Invalidate flat bundle so symlinks are cleanly rebuilt against the extracted tree
                File(cacheParent, "TectonicFlatBundle").deleteRecursively()
                File(cacheDir, sentinelName).writeText("ok\n")
                android.util.Log.i("LatexTiming", "Cache extracted to ${cacheDir.absolutePath}")
                return cacheDir
            } catch (e: CancellationException) {
                tempDir.deleteRecursively()
                throw e
            } catch (e: Exception) {
                tempDir.deleteRecursively()
                throw Exception("Failed to extract LaTeX cache: ${e.localizedMessage}", e)
            }
        }
    }

    internal fun extractMissingFileCandidates(runOutput: String): List<String> {
        val candidates = LinkedHashSet<String>()
        for (pattern in missingFilePatterns) {
            for (match in pattern.findAll(runOutput)) {
                val raw = match.groupValues.getOrNull(1)?.trim()?.trimEnd('.') ?: continue
                if (raw.isNotEmpty() && !raw.startsWith("document.")) {
                    candidates.add(raw)
                    if (!raw.contains('.')) {
                        candidates.add("$raw.tex")
                        candidates.add("$raw.sty")
                    }
                }
            }
        }
        return candidates.toList()
    }

    internal fun lookupInIndex(indexFile: File, targetNames: List<String>): BundleIndexEntry? {
        if (!indexFile.exists() || targetNames.isEmpty()) return null
        val targetSet = targetNames.toSet()
        indexFile.bufferedReader().useLines { lines ->
            for (line in lines) {
                val space1 = line.indexOf(' ')
                if (space1 <= 0) continue
                val name = line.substring(0, space1)
                if (name in targetSet) {
                    val parts = line.trim().split(Regex("\\s+"))
                    if (parts.size >= 3) {
                        val offset = parts[1].toLongOrNull() ?: continue
                        val size = parts[2].toLongOrNull() ?: continue
                        return BundleIndexEntry(name, offset, size)
                    }
                }
            }
        }
        return null
    }

    internal fun isStrictCacheMissFailure(runOutput: String): Boolean {
        val lower = runOutput.lowercase()
        return lower.contains("not in cache") ||
            lower.contains("only cached") ||
            lower.contains("trying to download") ||
            extractMissingFileCandidates(runOutput).isNotEmpty()
    }

    private fun linkOrCopy(src: File, dest: File) {
        dest.parentFile?.mkdirs()
        try {
            Files.deleteIfExists(dest.toPath())
        } catch (_: Exception) {
            if (dest.exists()) dest.delete()
        }
        try {
            Os.symlink(src.absolutePath, dest.absolutePath)
        } catch (_: Exception) {
            src.copyTo(dest, overwrite = true)
        }
    }

    /**
     * Builds a clean local DirBundle directory of symlinks into Tectonic/files + SHA256SUM + latex.fmt.
     * Running Tectonic against a local DirBundle completely bypasses reqwest/HTTP initialization
     * and guarantees zero re-downloads of cached files like size11.clo.
     */
    internal fun ensureFlatBundle(cacheParent: File, cacheDir: File, digest: String): File {
        val flatDir = File(cacheParent, "TectonicFlatBundle")
        val sentinel = File(flatDir, ".bundle_ready_$digest")
        if (sentinel.exists() && File(flatDir, "SHA256SUM").exists()) {
            return flatDir
        }

        synchronized(cacheLock) {
            if (sentinel.exists() && File(flatDir, "SHA256SUM").exists()) {
                return flatDir
            }

            val stagingDir = File(cacheParent, "TectonicFlatBundle.tmp")
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
            stagingDir.mkdirs()

            val manifestFile = File(cacheDir, "manifests/$digest.txt")
            val filesDir = File(cacheDir, "files")
            val dataBundleDir = File(cacheDir, "data/$digest").apply { mkdirs() }

            if (manifestFile.exists()) {
                manifestFile.forEachLine { line ->
                    val parts = line.trim().split(Regex("\\s+"))
                    if (parts.size >= 3) {
                        val fileName = parts[0]
                        val sha256 = parts[2]
                        if (sha256.length >= 3) {
                            val src = File(filesDir, "${sha256.substring(0, 2)}/${sha256.substring(2)}")
                            if (src.exists()) {
                                linkOrCopy(src, File(stagingDir, fileName))
                                linkOrCopy(src, File(dataBundleDir, fileName))
                            }
                        }
                    }
                }
            }

            // Tectonic 0.16.9 DirBundle::get_digest reads only the first 64 hex bytes of SHA256SUM.
            File(stagingDir, "SHA256SUM").writeText("$digest\n")
            File(stagingDir, ".bundle_ready_$digest").writeText("ok\n")

            if (flatDir.exists()) {
                flatDir.deleteRecursively()
            }
            if (!stagingDir.renameTo(flatDir)) {
                stagingDir.copyRecursively(flatDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
            return flatDir
        }
    }

    /**
     * Persists a newly fetched file into Tectonic's content-addressed store (`files/`),
     * appends it to `manifests/<digest>.txt`, and links it into `TectonicFlatBundle` so
     * future compiles reuse it offline without re-downloading.
     */
    internal fun installFetchedBytesIntoCache(
        cacheDir: File,
        flatDir: File,
        digest: String,
        fileName: String,
        bytes: ByteArray
    ) {
        synchronized(cacheLock) {
            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }

            val targetFile = File(cacheDir, "files/${sha256.substring(0, 2)}/${sha256.substring(2)}")
            targetFile.parentFile?.mkdirs()
            if (!targetFile.exists()) {
                targetFile.writeBytes(bytes)
            }

            val manifestFile = File(cacheDir, "manifests/$digest.txt")
            manifestFile.parentFile?.mkdirs()
            val manifestLine = "$fileName ${bytes.size} $sha256"
            val alreadyInManifest = manifestFile.exists() &&
                manifestFile.useLines { lines -> lines.any { it.startsWith("$fileName ") } }
            if (!alreadyInManifest) {
                manifestFile.appendText("$manifestLine\n")
            }

            linkOrCopy(targetFile, File(flatDir, fileName))
            linkOrCopy(targetFile, File(cacheDir, "data/$digest/$fileName"))
        }
    }

    private fun fetchEntryFromRemoteTar(tarUrl: String, entry: BundleIndexEntry): ByteArray? {
        val rangeEnd = entry.offset + entry.size - 1
        if (entry.size <= 0L || rangeEnd < entry.offset) return null

        val request = Request.Builder()
            .url(tarUrl)
            .header("Range", "bytes=${entry.offset}-$rangeEnd")
            .header("User-Agent", "tectonic/0.16.9")
            .get()
            .build()

        rangeHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) return null
            val bodyBytes = response.body?.bytes() ?: return null
            return if (bodyBytes.size.toLong() == entry.size) bodyBytes else null
        }
    }

    private fun runTectonicProcess(
        tectonicBinary: File,
        workDir: File,
        cacheParent: File,
        args: List<String>,
        logBuilder: StringBuilder,
        activeProcessRef: AtomicReference<Process?>?,
        isCancelled: () -> Boolean,
        emitLog: (Boolean) -> Unit
    ): Pair<Int, String> {
        val processBuilder = ProcessBuilder(listOf(tectonicBinary.absolutePath) + args)
        processBuilder.directory(workDir)
        processBuilder.redirectErrorStream(true)

        val env = processBuilder.environment()
        env["HOME"] = workDir.absolutePath
        env["XDG_CACHE_HOME"] = cacheParent.absolutePath
        env["TMPDIR"] = workDir.absolutePath

        val runOutput = StringBuilder()
        var process: Process? = null
        try {
            process = processBuilder.start()
            activeProcessRef?.set(process)

            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    if (isCancelled()) {
                        process.destroyForcibly()
                        throw CancellationException("Compilation cancelled")
                    }
                    runOutput.append(line).append('\n')
                    logBuilder.append(line).append('\n')
                    emitLog(false)
                }
            }

            if (isCancelled()) {
                process.destroyForcibly()
                throw CancellationException("Compilation cancelled")
            }

            val exitCode = process.waitFor()
            return exitCode to runOutput.toString()
        } finally {
            activeProcessRef?.compareAndSet(process, null)
            process?.destroy()
        }
    }

    fun compile(
        context: Context,
        source: String,
        logBuilder: StringBuilder,
        activeProcessRef: AtomicReference<Process?>? = null,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
        onStageChange: ((String) -> Unit)? = null,
        onLogUpdate: ((String) -> Unit)? = null
    ): File {
        val lastEmitMs = longArrayOf(0L)
        fun emitLog(force: Boolean = false) {
            if (onLogUpdate == null) return
            val now = System.currentTimeMillis()
            if (force || now - lastEmitMs[0] >= LOG_THROTTLE_MS) {
                lastEmitMs[0] = now
                onLogUpdate(logBuilder.toString())
            }
        }

        val compileStartMs = System.currentTimeMillis()
        logBuilder.append("[INFO] Starting offline-first compilation using native Tectonic engine...\n")
        emitLog(true)

        val workDir = context.cacheDir
        val sourceFile = File(workDir, "document.tex")
        val pdfFile = File(workDir, "document.pdf")

        if (pdfFile.exists()) {
            pdfFile.delete()
        }

        val processedSource = source
            .replace("\\pdfgentounicode=1", "% pdfgentounicode removed (XeTeX handles Unicode natively)")
            .replace("\\input{glyphtounicode}", "% glyphtounicode removed (XeTeX handles Unicode natively)")

        sourceFile.writeText(processedSource, Charsets.UTF_8)
        logBuilder.append("[INFO] Wrote document.tex to local workspace.\n")
        emitLog(false)

        val extractStartMs = System.currentTimeMillis()
        val cacheParent = getCacheParentDir(context)
        val cacheDir = ensureCacheExtracted(context, isCancelled = isCancelled) { stage ->
            onStageChange?.invoke(stage)
            logBuilder.append("[INFO] $stage\n")
            emitLog(true)
        }
        val extractMs = System.currentTimeMillis() - extractStartMs

        val nativeLibraryDir = context.applicationInfo.nativeLibraryDir
        val tectonicBinary = File(nativeLibraryDir, "libtectonic.so")
        if (!tectonicBinary.exists()) {
            throw Exception("Tectonic binary not found at ${tectonicBinary.absolutePath}")
        }

        val urlsDir = File(cacheDir, "urls").apply { mkdirs() }
        val canonicalMappingFile = File(urlsDir, CANONICAL_URL_FILE)
        if (!canonicalMappingFile.exists()) {
            canonicalMappingFile.writeText("$DEFAULT_BUNDLE_DIGEST\n")
        }
        val activeDigest = canonicalMappingFile.readText().trim().ifEmpty { DEFAULT_BUNDLE_DIGEST }
        var flatBundleDir = ensureFlatBundle(cacheParent, cacheDir, activeDigest)
        val indexFile = File(cacheDir, "indexes/$activeDigest.txt")
        val redirectFile = File(cacheDir, "redirects/$activeDigest.txt")
        val remoteTarUrl = if (redirectFile.exists()) {
            redirectFile.readText().trim().ifEmpty { DEFAULT_REMOTE_TAR_URL }
        } else {
            DEFAULT_REMOTE_TAR_URL
        }

        try {
            // Pass 1: Local DirBundle -> zero HTTP/reqwest overhead, reuses 100% of cached packages.
            onStageChange?.invoke("Compiling from local cache...")
            logBuilder.append("[INFO] Running Tectonic against local DirBundle...\n")
            emitLog(true)

            val pass1StartMs = System.currentTimeMillis()
            var (exitCode, runOutput) = runTectonicProcess(
                tectonicBinary = tectonicBinary,
                workDir = workDir,
                cacheParent = cacheParent,
                args = listOf("-b", flatBundleDir.absolutePath, "document.tex"),
                logBuilder = logBuilder,
                activeProcessRef = activeProcessRef,
                isCancelled = isCancelled,
                emitLog = ::emitLog
            )
            val pass1Ms = System.currentTimeMillis() - pass1StartMs

            // Incremental Range Fetch: download ONLY the missing packages (never re-downloading cached ones).
            var fetchedCount = 0
            val triedMissing = HashSet<String>()
            var round = 0
            while ((exitCode != 0 || !pdfFile.exists()) && round < MAX_INCREMENTAL_FETCH_ROUNDS) {
                if (isCancelled()) throw CancellationException("Compilation cancelled")
                val candidates = extractMissingFileCandidates(runOutput)
                val entry = lookupInIndex(indexFile, candidates) ?: break
                if (!triedMissing.add(entry.fileName)) break

                round++
                onStageChange?.invoke("Downloading ${entry.fileName} (${round})...")
                logBuilder.append("[INFO] Fetching uncached package ${entry.fileName} (${entry.size} bytes) into persistent cache...\n")
                emitLog(true)

                val fetchedBytes = fetchEntryFromRemoteTar(remoteTarUrl, entry) ?: break
                installFetchedBytesIntoCache(cacheDir, flatBundleDir, activeDigest, entry.fileName, fetchedBytes)
                fetchedCount++

                if (pdfFile.exists()) pdfFile.delete()
                val retry = runTectonicProcess(
                    tectonicBinary = tectonicBinary,
                    workDir = workDir,
                    cacheParent = cacheParent,
                    args = listOf("-b", flatBundleDir.absolutePath, "document.tex"),
                    logBuilder = logBuilder,
                    activeProcessRef = activeProcessRef,
                    isCancelled = isCancelled,
                    emitLog = ::emitLog
                )
                exitCode = retry.first
                runOutput = retry.second
            }

            var pass2Ms = 0L
            // Safety fallback proxy only if a cache-miss occurred that wasn't resolved via index lookup
            if ((exitCode != 0 || !pdfFile.exists()) && isStrictCacheMissFailure(runOutput) && fetchedCount == 0) {
                if (isCancelled()) throw CancellationException("Compilation cancelled")
                if (pdfFile.exists()) pdfFile.delete()

                onStageChange?.invoke("Fetching missing package via local proxy...")
                logBuilder.append("[INFO] Uncached package detected; syncing via local proxy...\n")
                emitLog(true)

                proxyCacheDir = cacheDir
                val currentProxyPort = getProxyPort()
                val bundleUrl = "http://127.0.0.1:$currentProxyPort/default_bundle_v33.tar"
                val encodedProxyUrl = "http,58,,47,,47,127.0.0.1,58,$currentProxyPort,47,default_bundle_v33.tar"
                val proxyMappingFile = File(urlsDir, encodedProxyUrl)
                proxyMappingFile.writeText("$activeDigest\n")

                val pass2StartMs = System.currentTimeMillis()
                val retryResult = runTectonicProcess(
                    tectonicBinary = tectonicBinary,
                    workDir = workDir,
                    cacheParent = cacheParent,
                    args = listOf("-b", bundleUrl, "document.tex"),
                    logBuilder = logBuilder,
                    activeProcessRef = activeProcessRef,
                    isCancelled = isCancelled,
                    emitLog = ::emitLog
                )
                pass2Ms = System.currentTimeMillis() - pass2StartMs
                exitCode = retryResult.first

                val latestDigest = proxyMappingFile.readText().trim().ifEmpty { activeDigest }
                if (latestDigest != activeDigest) {
                    canonicalMappingFile.writeText("$latestDigest\n")
                }
                File(flatBundleDir, ".bundle_ready_$latestDigest").delete()
                flatBundleDir = ensureFlatBundle(cacheParent, cacheDir, latestDigest)
            }

            val totalMs = System.currentTimeMillis() - compileStartMs
            android.util.Log.i(
                "LatexTiming",
                "compile exit=$exitCode totalMs=$totalMs extractMs=$extractMs pass1CachedMs=$pass1Ms fetched=$fetchedCount pass2ProxyMs=$pass2Ms"
            )
            logBuilder.append("[INFO] Tectonic finished with exit code $exitCode in ${totalMs}ms (cachedPass=${pass1Ms}ms, fetched=$fetchedCount)\n")
            emitLog(true)

            if (exitCode != 0) {
                throw Exception("Tectonic compilation failed with exit code $exitCode.\n\n--- TECTONIC LOG ---\n$logBuilder")
            }

            if (!pdfFile.exists()) {
                throw Exception("PDF file was not generated by Tectonic.")
            }

            // Copy to a unique output file so PdfDocumentSession never races on in-place document.pdf overwrites
            workDir.listFiles { f -> f.name.startsWith("compiled_local_") && f.name.endsWith(".pdf") }
                ?.forEach { it.delete() }
            val stablePdfFile = File(workDir, "compiled_local_${System.currentTimeMillis()}.pdf")
            pdfFile.copyTo(stablePdfFile, overwrite = true)
            return stablePdfFile
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isCancelled()) throw CancellationException("Compilation cancelled", e)
            logBuilder.append("[ERROR] Execution failed: ${e.message}\n")
            emitLog(true)
            throw e
        }
    }
}
