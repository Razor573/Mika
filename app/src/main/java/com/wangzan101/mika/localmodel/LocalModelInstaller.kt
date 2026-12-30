package com.wangzan101.mika.localmodel

import com.wangzan101.mika.core.model.local.LocalModelEntry
import com.wangzan101.mika.diag.MikaLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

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
) {
    private val _states = MutableStateFlow<Map<String, LocalDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, LocalDownloadState>> = _states.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()

    fun download(entry: LocalModelEntry) {
        if (activeJobs[entry.id]?.isActive == true) return
        if (!store.hasEnoughFreeSpace(entry.sizeMb)) {
            updateState(
                entry.id,
                LocalDownloadState(
                    status = LocalDownloadState.Status.Failed,
                    error = "insufficient_storage",
                ),
            )
            return
        }

        val job = scope.launch {
            runDownload(entry)
        }
        activeJobs[entry.id] = job
        job.invokeOnCompletion { activeJobs.remove(entry.id, job) }
    }

    fun resume(entry: LocalModelEntry) = download(entry)

    fun pause(entryId: String) {
        activeJobs.remove(entryId)?.cancel()
        _states.update { current ->
            val prev = current[entryId] ?: LocalDownloadState()
            current + (entryId to prev.copy(status = LocalDownloadState.Status.Paused, error = null))
        }
    }

    fun cancel(entryId: String) {
        activeJobs.remove(entryId)?.cancel()
        val dir = store.folder()
        dir.listFiles { f -> f.isFile && f.name.startsWith("$entryId.") && f.name.endsWith(".part") }
            .orEmpty()
            .forEach { it.delete() }
        _states.update { current -> current - entryId }
    }

    private suspend fun runDownload(entry: LocalModelEntry) {
        val target = store.targetFileFor(entry)
        val part = File(target.parentFile, "${target.name}.part")
        val existingBytes = if (part.isFile) part.length() else 0L

        updateState(
            entry.id,
            LocalDownloadState(
                status = LocalDownloadState.Status.Downloading,
                bytesDownloaded = existingBytes,
                totalBytes = entry.sizeMb.toLong() * 1024L * 1024L,
            ),
        )

        try {
            val reqBuilder = Request.Builder().url(entry.downloadUrl)
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            val call = client.newCall(reqBuilder.build())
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
                    else -> entry.sizeMb.toLong() * 1024L * 1024L
                }

                target.parentFile?.mkdirs()
                var written = startOffset
                body.byteStream().use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            if (!scope.isActive) throw CancellationException("Download cancelled")
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            updateState(
                                entry.id,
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
            }

            if (entry.sha256.isNotBlank()) {
                updateState(
                    entry.id,
                    LocalDownloadState(
                        status = LocalDownloadState.Status.Verifying,
                        bytesDownloaded = part.length(),
                        totalBytes = part.length(),
                    ),
                )
                val actualHash = sha256Hex(part)
                if (!actualHash.equals(entry.sha256.trim(), ignoreCase = true)) {
                    part.delete()
                    throw IllegalStateException("sha256_mismatch")
                }
            }

            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            store.refresh()
            updateState(
                entry.id,
                LocalDownloadState(
                    status = LocalDownloadState.Status.Completed,
                    bytesDownloaded = target.length(),
                    totalBytes = target.length(),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            MikaLog.w(TAG, "Local model download failed (${entry.id}): ${e.message}")
            updateState(
                entry.id,
                LocalDownloadState(
                    status = LocalDownloadState.Status.Failed,
                    bytesDownloaded = if (part.isFile) part.length() else 0L,
                    totalBytes = entry.sizeMb.toLong() * 1024L * 1024L,
                    error = e.message ?: e::class.simpleName ?: "download_failed",
                ),
            )
        }
    }

    private fun updateState(entryId: String, state: LocalDownloadState) {
        _states.update { it + (entryId to state) }
    }

    companion object {
        private const val TAG = "LocalModelInstaller"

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
