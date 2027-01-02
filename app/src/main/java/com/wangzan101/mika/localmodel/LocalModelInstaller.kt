package com.wangzan101.mika.localmodel

import android.content.Context
import com.wangzan101.mika.core.model.local.LocalModelEntry
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.diag.MikaLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class LocalDownloadState(
    val status: Status = Status.Idle,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val error: String? = null,
) {
    enum class Status {
        Idle,
        Downloading,
        Paused,
        Verifying,
        Completed,
        Failed,
    }

    val progressFraction: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Resumable OkHttp downloader for local models with HTTP Range resume, pause/resume/cancel,
 * storage space pre-check, SHA-256 verification, and atomic rename on completion.
 */
class LocalModelInstaller(
    private val store: LocalModelStore,
    private val client: OkHttpClient = defaultClient(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val isPaused: () -> Boolean = { false },
) {
    private val _states = MutableStateFlow<Map<String, LocalDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, LocalDownloadState>> = _states.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()

    fun download(entry: LocalModelEntry) {
        val target = store.targetFileFor(entry)
        val part = File(target.parentFile, "${target.name}.part")
        if (isPaused()) {
            updateState(
                entry.id,
                LocalDownloadState(
                    status = LocalDownloadState.Status.Failed,
                    bytesDownloaded = if (part.isFile) part.length() else 0L,
                    totalBytes = entry.sizeMb.toLong() * 1024L * 1024L,
                    error = PAUSED_ERROR,
                ),
            )
            return
        }
        if (activeJobs[entry.id]?.isActive == true) return
        val existingPartBytes = if (part.isFile) part.length().coerceAtLeast(0L) else 0L
        if (!store.hasEnoughFreeSpaceFor(entry, existingPartBytes)) {
            updateState(
                entry.id,
                LocalDownloadState(
                    status = LocalDownloadState.Status.Failed,
                    error = "insufficient_storage",
                ),
            )
            return
        }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            runDownload(entry)
        }
        val registered = activeJobs.compute(entry.id) { _, existing ->
            if (existing?.isActive == true) existing else job
        }
        if (registered !== job) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { activeJobs.remove(entry.id, job) }
        job.start()
    }

    fun resume(entry: LocalModelEntry) = download(entry)

    fun pause(entryId: String) {
        val partBytes = store.incompleteDownloads().firstOrNull { it.id == entryId }?.bytes ?: 0L
        _states.update { current ->
            val prev = current[entryId] ?: LocalDownloadState()
            current + (
                entryId to prev.copy(
                    status = LocalDownloadState.Status.Paused,
                    bytesDownloaded = maxOf(prev.bytesDownloaded, partBytes),
                    error = null,
                )
                )
        }
        activeJobs.remove(entryId)?.cancel()
        activeCalls.remove(entryId)?.cancel()
    }

    /** Suspends every active download/extraction, preserving `.part` files for manual resume. */
    fun pauseAll() {
        val activeIds = buildSet {
            addAll(activeJobs.keys)
            addAll(activeCalls.keys)
            _states.value.forEach { (id, state) ->
                if (state.status == LocalDownloadState.Status.Downloading ||
                    state.status == LocalDownloadState.Status.Verifying
                ) {
                    add(id)
                }
            }
        }
        activeIds.forEach(::pause)
    }

    fun cancel(entryId: String) {
        activeJobs.remove(entryId)?.cancel()
        activeCalls.remove(entryId)?.cancel()
        val dir = store.folder()
        dir.listFiles { f -> f.isFile && LocalModelStore.incompleteIdForFile(f.name) == entryId }
            .orEmpty()
            .forEach { it.delete() }
        if (LocalModelStore.isValidEntryId(entryId)) {
            LocalModelStore.deleteTreeNoFollow(File(dir, "$entryId.extracting"))
        }
        _states.update { current -> current - entryId }
    }

    private suspend fun runDownload(entry: LocalModelEntry) {
        val currentJob = coroutineContext[Job]
        val target = store.targetFileFor(entry)
        val part = File(target.parentFile, "${target.name}.part")
        val existingBytes = if (part.isFile) part.length() else 0L
        val expectedTotal = entry.sizeMb.toLong() * 1024L * 1024L

        if (isPaused()) {
            updateState(
                entry.id,
                LocalDownloadState(
                    status = LocalDownloadState.Status.Paused,
                    bytesDownloaded = existingBytes,
                    totalBytes = expectedTotal,
                    error = null,
                ),
            )
            return
        }

        updateActiveState(
            entry.id,
            currentJob,
            LocalDownloadState(
                status = LocalDownloadState.Status.Downloading,
                bytesDownloaded = existingBytes,
                totalBytes = expectedTotal,
            ),
        )

        var activeCall: Call? = null
        try {
            val alreadyVerified = existingBytes > 0L &&
                entry.sha256.isNotBlank() &&
                runCatching { sha256Hex(part).equals(entry.sha256.trim(), ignoreCase = true) }.getOrDefault(false)
            if (!coroutineContext.isActive || activeJobs[entry.id] !== currentJob) {
                throw CancellationException("Download cancelled")
            }
            if (isPaused() || _states.value[entry.id]?.status == LocalDownloadState.Status.Paused) {
                updateState(
                    entry.id,
                    LocalDownloadState(
                        status = LocalDownloadState.Status.Paused,
                        bytesDownloaded = if (part.isFile) part.length() else existingBytes,
                        totalBytes = expectedTotal,
                        error = null,
                    ),
                )
                return
            }
            if (!alreadyVerified) {
                val reqBuilder = Request.Builder().url(entry.downloadUrl)
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                val call = client.newCall(reqBuilder.build())
                activeCall = call
                activeCalls[entry.id] = call
                if (isPaused() || _states.value[entry.id]?.status == LocalDownloadState.Status.Paused) {
                    call.cancel()
                    updateState(
                        entry.id,
                        LocalDownloadState(
                            status = LocalDownloadState.Status.Paused,
                            bytesDownloaded = if (part.isFile) part.length() else existingBytes,
                            totalBytes = expectedTotal,
                            error = null,
                        ),
                    )
                    return
                }
                if (!coroutineContext.isActive || activeJobs[entry.id] !== currentJob) {
                    call.cancel()
                    throw CancellationException("Download cancelled")
                }
                var pausedMidFlight = false
                call.execute().use { response ->
                    val code = response.code
                    if (code !in setOf(200, 206)) {
                        throw IllegalStateException("HTTP $code downloading ${entry.id}")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty response body for ${entry.id}")
                    val append = code == 206 && existingBytes > 0L
                    val startOffset = if (append) existingBytes else 0L
                    val contentLength = body.contentLength()
                    val total = when {
                        contentLength > 0L -> startOffset + contentLength
                        else -> expectedTotal
                    }

                    target.parentFile?.mkdirs()
                    var written = startOffset
                    body.byteStream().use { input ->
                        FileOutputStream(part, append).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                if (isPaused()) {
                                    output.flush()
                                    pausedMidFlight = true
                                    break
                                }
                                if (!coroutineContext.isActive || activeJobs[entry.id] !== currentJob) {
                                    throw CancellationException("Download cancelled")
                                }
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                written += read
                                updateActiveState(
                                    entry.id,
                                    currentJob,
                                    LocalDownloadState(
                                        status = LocalDownloadState.Status.Downloading,
                                        bytesDownloaded = written,
                                        totalBytes = total,
                                    ),
                                )
                            }
                            output.flush()
                        }
                    }
                    if (pausedMidFlight) {
                        updateState(
                            entry.id,
                            LocalDownloadState(
                                status = LocalDownloadState.Status.Paused,
                                bytesDownloaded = written,
                                totalBytes = total,
                                error = null,
                            ),
                        )
                    }
                }
                activeCalls.remove(entry.id, call)
                activeCall = null
                if (pausedMidFlight || isPaused()) {
                    updateState(
                        entry.id,
                        LocalDownloadState(
                            status = LocalDownloadState.Status.Paused,
                            bytesDownloaded = if (part.isFile) part.length() else existingBytes,
                            totalBytes = expectedTotal,
                            error = null,
                        ),
                    )
                    return
                }
            }

            if (entry.sha256.isNotBlank() && !alreadyVerified) {
                updateActiveState(
                    entry.id,
                    currentJob,
                    LocalDownloadState(
                        status = LocalDownloadState.Status.Verifying,
                        bytesDownloaded = part.length(),
                        totalBytes = part.length(),
                    ),
                )
                val actualHash = sha256Hex(part)
                if (isPaused()) {
                    updateState(
                        entry.id,
                        LocalDownloadState(
                            status = LocalDownloadState.Status.Paused,
                            bytesDownloaded = part.length(),
                            totalBytes = part.length(),
                            error = null,
                        ),
                    )
                    return
                }
                if (!actualHash.equals(entry.sha256.trim(), ignoreCase = true)) {
                    part.delete()
                    val expectedPrefix = entry.sha256.trim().takeWhole(12)
                    val actualPrefix = actualHash.takeWhole(12)
                    throw IllegalStateException(
                        "upstream_file_changed: expected $expectedPrefix, got $actualPrefix " +
                            "(upstream release asset may have been replaced; update catalog or re-download)",
                    )
                }
            }

            if (isPaused()) {
                updateState(
                    entry.id,
                    LocalDownloadState(
                        status = LocalDownloadState.Status.Paused,
                        bytesDownloaded = if (part.isFile) part.length() else 0L,
                        totalBytes = expectedTotal,
                        error = null,
                    ),
                )
                return
            }

            val isTarBz2 = entry.downloadUrl.lowercase(Locale.ROOT).endsWith(".tar.bz2") ||
                entry.format.equals("tar.bz2", ignoreCase = true)
            val completedBytes = if (isTarBz2) {
                if (!LocalModelStore.isValidEntryId(entry.id)) {
                    part.delete()
                    throw IllegalStateException("Invalid model entry id: ${entry.id}")
                }
                val modelsDir = target.parentFile ?: store.folder()
                val extractingDir = File(modelsDir, "${entry.id}.extracting")
                val finalDir = File(modelsDir, entry.id)
                updateActiveState(
                    entry.id,
                    currentJob,
                    LocalDownloadState(
                        status = LocalDownloadState.Status.Verifying,
                        bytesDownloaded = part.length(),
                        totalBytes = part.length(),
                    ),
                )
                try {
                    val ctx = coroutineContext
                    val checkAbort: () -> Unit = {
                        if (!ctx.isActive || activeJobs[entry.id] !== currentJob) {
                            throw CancellationException("Extraction cancelled")
                        }
                        if (isPaused()) throw IllegalStateException(PAUSED_ERROR)
                    }
                    extractTarBz2(part, extractingDir, checkAbort)
                    checkAbort()
                    if (finalDir.exists()) {
                        LocalModelStore.deleteTreeNoFollow(finalDir)
                    }
                    if (!extractingDir.renameTo(finalDir)) {
                        extractingDir.copyRecursively(finalDir, overwrite = true)
                        LocalModelStore.deleteTreeNoFollow(extractingDir)
                    }
                    if (target.exists()) target.delete()
                    part.delete()
                } catch (e: CancellationException) {
                    LocalModelStore.deleteTreeNoFollow(extractingDir)
                    throw e
                } catch (e: Throwable) {
                    LocalModelStore.deleteTreeNoFollow(extractingDir)
                    if (isPaused() || _states.value[entry.id]?.status == LocalDownloadState.Status.Paused) {
                        updateState(
                            entry.id,
                            LocalDownloadState(
                                status = LocalDownloadState.Status.Paused,
                                bytesDownloaded = if (part.isFile) part.length() else 0L,
                                totalBytes = expectedTotal,
                                error = null,
                            ),
                        )
                        return
                    }
                    part.delete()
                    throw e
                }
                totalRegularFileBytes(finalDir)
            } else {
                if (!coroutineContext.isActive || activeJobs[entry.id] !== currentJob) {
                    throw CancellationException("Download cancelled")
                }
                if (isPaused() || _states.value[entry.id]?.status == LocalDownloadState.Status.Paused) {
                    updateState(
                        entry.id,
                        LocalDownloadState(
                            status = LocalDownloadState.Status.Paused,
                            bytesDownloaded = if (part.isFile) part.length() else 0L,
                            totalBytes = expectedTotal,
                            error = null,
                        ),
                    )
                    return
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                target.length()
            }
            store.refresh()
            updateActiveState(
                entry.id,
                currentJob,
                LocalDownloadState(
                    status = LocalDownloadState.Status.Completed,
                    bytesDownloaded = completedBytes,
                    totalBytes = completedBytes,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (isPaused() || _states.value[entry.id]?.status == LocalDownloadState.Status.Paused) {
                updateState(
                    entry.id,
                    LocalDownloadState(
                        status = LocalDownloadState.Status.Paused,
                        bytesDownloaded = if (part.isFile) part.length() else 0L,
                        totalBytes = expectedTotal,
                        error = null,
                    ),
                )
                return
            }
            if (!coroutineContext.isActive || activeJobs[entry.id] !== currentJob) {
                return
            }
            MikaLog.w(TAG, "Local model download failed (${entry.id}): ${e.message}")
            updateActiveState(
                entry.id,
                currentJob,
                LocalDownloadState(
                    status = LocalDownloadState.Status.Failed,
                    bytesDownloaded = if (part.isFile) part.length() else 0L,
                    totalBytes = expectedTotal,
                    error = e.message ?: e::class.simpleName ?: "download_failed",
                ),
            )
        } finally {
            if (activeCall != null) {
                activeCalls.remove(entry.id, activeCall)
            }
        }
    }

    private fun updateState(entryId: String, state: LocalDownloadState) {
        _states.update { it + (entryId to state) }
    }

    private fun updateActiveState(entryId: String, currentJob: Job?, state: LocalDownloadState) {
        if (currentJob != null && activeJobs[entryId] !== currentJob) return
        _states.update { current ->
            if (currentJob != null && activeJobs[entryId] !== currentJob) current
            else current + (entryId to state)
        }
    }

    companion object {
        private const val TAG = "LocalModelInstaller"
        private const val INT8_ONNX_SUFFIX = ".int8.onnx"
        private const val ONNX_SUFFIX = ".onnx"
        const val PAUSED_ERROR = "Mika is paused. Resume Mika before downloading local models."

        @Volatile private var sharedInstance: LocalModelInstaller? = null

        fun shared(context: Context): LocalModelInstaller = sharedInstance ?: synchronized(this) {
            val app = context.applicationContext
            sharedInstance ?: LocalModelInstaller(
                store = LocalModelStore.get(app),
            ).also { sharedInstance = it }
        }

        internal fun extractTarBz2(
            archive: File,
            extractingDir: File,
            checkAbort: () -> Unit = {},
        ): Int {
            LocalModelStore.deleteTreeNoFollow(extractingDir)
            if (!extractingDir.mkdirs() && !extractingDir.isDirectory) {
                throw IllegalStateException("Could not create extraction directory: ${extractingDir.absolutePath}")
            }

            // Pass 1: validate every path (zip-slip guard), detect single top-level wrapper dir,
            // and collect .int8.onnx siblings so fp32 .onnx counterparts are never written to disk.
            val fileSegmentsList = mutableListOf<List<String>>()
            openTarBz2(archive).use { tar ->
                while (true) {
                    val tarEntry = tar.nextEntry ?: break
                    val segments = validateAndSplitTarPath(tarEntry.name) ?: continue
                    if (isRegularTarFile(tarEntry)) {
                        fileSegmentsList += segments
                    }
                }
            }

            val stripLeadingDir = fileSegmentsList.isNotEmpty() &&
                fileSegmentsList.all { it.size >= 2 } &&
                fileSegmentsList.map { it.first() }.toSet().size == 1

            val int8SiblingsLower = fileSegmentsList
                .map { segments -> if (stripLeadingDir) segments.drop(1) else segments }
                .filter { it.isNotEmpty() && !it.first().equals("test_wavs", ignoreCase = true) }
                .map { it.joinToString("/") }
                .filter { it.lowercase(Locale.ROOT).endsWith(INT8_ONNX_SUFFIX) }
                .map { relPath ->
                    val lower = relPath.lowercase(Locale.ROOT)
                    lower.removeSuffix(INT8_ONNX_SUFFIX) + ONNX_SUFFIX
                }
                .toSet()

            val destRoot = extractingDir.toPath().toAbsolutePath().normalize()
            var extractedFiles = 0

            // Pass 2: stream-extract allowed files into extractingDir.
            openTarBz2(archive).use { tar ->
                val copyBuf = ByteArray(64 * 1024)
                while (true) {
                    checkAbort()
                    val tarEntry = tar.nextEntry ?: break
                    val rawSegments = validateAndSplitTarPath(tarEntry.name) ?: continue
                    if (!isRegularTarFile(tarEntry)) continue
                    val relSegments = if (stripLeadingDir && rawSegments.size >= 2) {
                        rawSegments.drop(1)
                    } else {
                        rawSegments
                    }
                    if (relSegments.isEmpty()) continue
                    if (relSegments.first().equals("test_wavs", ignoreCase = true)) continue

                    val relPath = relSegments.joinToString("/")
                    val relLower = relPath.lowercase(Locale.ROOT)
                    if (relLower.endsWith(ONNX_SUFFIX) &&
                        !relLower.endsWith(INT8_ONNX_SUFFIX) &&
                        relLower in int8SiblingsLower
                    ) {
                        continue
                    }

                    val destPath = destRoot.resolve(relPath).normalize()
                    if (!destPath.startsWith(destRoot) || destPath == destRoot) {
                        throw IllegalStateException("unsafe_archive_path: ${tarEntry.name}")
                    }
                    destPath.parent?.let { Files.createDirectories(it) }
                    Files.newOutputStream(
                        destPath,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE,
                    ).use { output ->
                        while (true) {
                            checkAbort()
                            val n = tar.read(copyBuf)
                            if (n < 0) break
                            output.write(copyBuf, 0, n)
                        }
                    }
                    extractedFiles++
                }
            }

            if (extractedFiles == 0) {
                throw IllegalStateException("empty_archive: no extractable files in ${archive.name}")
            }
            return extractedFiles
        }

        private fun openTarBz2(archive: File): TarArchiveInputStream =
            TarArchiveInputStream(
                BZip2CompressorInputStream(
                    BufferedInputStream(archive.inputStream()),
                    true,
                ),
            )

        private fun isRegularTarFile(entry: TarArchiveEntry): Boolean =
            !entry.isDirectory &&
                !entry.isSymbolicLink &&
                !entry.isLink &&
                !entry.isCharacterDevice &&
                !entry.isBlockDevice &&
                !entry.isFIFO &&
                entry.isFile

        private fun validateAndSplitTarPath(rawName: String): List<String>? {
            val normalized = rawName.replace('\\', '/')
            if (normalized.startsWith("/") ||
                (normalized.length >= 2 && normalized[0].isLetter() && normalized[1] == ':')
            ) {
                throw IllegalStateException("unsafe_archive_path: $rawName")
            }
            val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
            if (segments.any { it == ".." }) {
                throw IllegalStateException("unsafe_archive_path: $rawName")
            }
            return segments.ifEmpty { null }
        }

        private fun totalRegularFileBytes(dir: File): Long =
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

        internal fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    digest.update(buf, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
