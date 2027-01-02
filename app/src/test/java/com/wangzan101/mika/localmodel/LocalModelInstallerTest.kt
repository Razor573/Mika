package com.wangzan101.mika.localmodel

import com.wangzan101.mika.core.model.local.DeviceSuitability
import com.wangzan101.mika.core.model.local.LocalModelEntry
import com.wangzan101.mika.core.model.local.LocalModelRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LocalModelInstallerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var modelsDir: File
    private lateinit var scope: CoroutineScope
    private lateinit var store: LocalModelStore
    private lateinit var installer: LocalModelInstaller

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        modelsDir = tempFolder.newFolder("models")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        store = LocalModelStore(
            defaultDir = modelsDir,
            freeBytesProvider = { Long.MAX_VALUE / 2 },
        )
        installer = LocalModelInstaller(store = store, scope = scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    @Test
    fun downloadsAndExtractsTarBz2SkippingFp32AndTestWavs() = runBlocking {
        val archiveBytes = buildTarBz2(
            listOf(
                TarItem.Dir("sherpa-onnx-whisper-tiny/"),
                // Place fp32 before int8 to verify filtering is order-independent.
                TarItem.Bytes("sherpa-onnx-whisper-tiny/tiny-encoder.onnx", "fp32-encoder".toByteArray()),
                TarItem.Bytes("sherpa-onnx-whisper-tiny/tiny-encoder.int8.onnx", "int8-encoder".toByteArray()),
                TarItem.Bytes("sherpa-onnx-whisper-tiny/tiny-decoder.int8.onnx", "int8-decoder".toByteArray()),
                TarItem.Bytes("sherpa-onnx-whisper-tiny/tiny-tokens.txt", "a 1\nb 2\n".toByteArray()),
                TarItem.Bytes("sherpa-onnx-whisper-tiny/test_wavs/0.wav", "wav-data".toByteArray()),
                TarItem.Bytes("sherpa-onnx-whisper-tiny/LICENSE", "MIT".toByteArray()),
            ),
        )
        val expectedSha = sha256(archiveBytes)
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(archiveBytes)))

        val entry = sampleEntry(
            id = "whisper-tiny-int8",
            url = server.url("/sherpa-onnx-whisper-tiny.tar.bz2").toString(),
            sha256 = expectedSha,
        )

        installer.download(entry)
        val finalState = awaitTerminalState(entry.id)

        assertEquals("Unexpected error: ${finalState.error}", LocalDownloadState.Status.Completed, finalState.status)
        val modelDir = store.dirFor(entry.id)
        assertNotNull("Expected extracted model dir for ${entry.id}", modelDir)
        modelDir!!

        assertTrue(File(modelDir, "tiny-encoder.int8.onnx").isFile)
        assertTrue(File(modelDir, "tiny-decoder.int8.onnx").isFile)
        assertTrue(File(modelDir, "tiny-tokens.txt").isFile)
        assertTrue(File(modelDir, "LICENSE").isFile)
        assertFalse("fp32 sibling must be skipped", File(modelDir, "tiny-encoder.onnx").exists())
        assertFalse("test_wavs must be skipped", File(modelDir, "test_wavs").exists())
        assertFalse("archive must be deleted after extraction", File(modelsDir, "${entry.id}.tar.bz2").exists())
        assertFalse("extracting temp dir must be removed", File(modelsDir, "${entry.id}.extracting").exists())
        assertTrue(entry.id in store.installedIds())

        assertTrue(store.deleteModel(entry.id))
        assertNull(store.dirFor(entry.id))
        assertFalse(entry.id in store.installedIds())
    }

    @Test
    fun sha256MismatchReportsUpstreamFileChangedAndDeletesPart() = runBlocking {
        val payload = "upstream-changed-bytes".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))

        val entry = sampleEntry(
            id = "whisper-tiny-int8",
            url = server.url("/sherpa-onnx-whisper-tiny.tar.bz2").toString(),
            sha256 = "f".repeat(64),
        )

        installer.download(entry)
        val finalState = awaitTerminalState(entry.id)

        assertEquals(LocalDownloadState.Status.Failed, finalState.status)
        assertTrue(
            "Expected upstream_file_changed error, got: ${finalState.error}",
            finalState.error?.contains("upstream_file_changed") == true,
        )
        assertFalse(File(modelsDir, "${entry.id}.tar.bz2.part").exists())
        assertFalse(File(modelsDir, "${entry.id}.tar.bz2").exists())
        assertNull(store.dirFor(entry.id))
    }

    @Test
    fun pathTraversalEntryInTarBz2IsRejected() = runBlocking {
        val archiveBytes = buildTarBz2(
            listOf(
                TarItem.Bytes("sherpa-onnx-whisper-tiny/tiny-encoder.int8.onnx", "ok".toByteArray()),
                TarItem.Bytes("sherpa-onnx-whisper-tiny/../../evil.onnx", "pwned".toByteArray()),
            ),
        )
        val expectedSha = sha256(archiveBytes)
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(archiveBytes)))

        val entry = sampleEntry(
            id = "whisper-tiny-int8",
            url = server.url("/sherpa-onnx-whisper-tiny.tar.bz2").toString(),
            sha256 = expectedSha,
        )

        installer.download(entry)
        val finalState = awaitTerminalState(entry.id)

        assertEquals(LocalDownloadState.Status.Failed, finalState.status)
        assertTrue(
            "Expected unsafe_archive_path error, got: ${finalState.error}",
            finalState.error?.contains("unsafe_archive_path") == true,
        )
        assertFalse("Traversal file must not be written", File(tempFolder.root, "evil.onnx").exists())
        assertFalse(File(modelsDir, "evil.onnx").exists())
        assertFalse(File(modelsDir, "${entry.id}.extracting").exists())
        assertFalse(File(modelsDir, "${entry.id}.tar.bz2.part").exists())
        assertNull(store.dirFor(entry.id))
    }

    @Test
    fun pausedBlocksDownloadImportDeleteAndClearLeftovers() {
        val paused = AtomicBoolean(true)
        val pausedStore = LocalModelStore(
            defaultDir = modelsDir,
            freeBytesProvider = { Long.MAX_VALUE / 2 },
            isPaused = { paused.get() },
        )
        val pausedInstaller = LocalModelInstaller(
            store = pausedStore,
            scope = scope,
            isPaused = { paused.get() },
        )

        val entry = sampleEntry(
            id = "whisper-tiny-int8",
            url = server.url("/never-fetched.tar.bz2").toString(),
            sha256 = "a".repeat(64),
        )
        pausedInstaller.download(entry)
        val dlState = pausedInstaller.states.value.getValue(entry.id)
        assertEquals(LocalDownloadState.Status.Failed, dlState.status)
        assertTrue(dlState.error?.contains("paused", ignoreCase = true) == true)

        pausedInstaller.resume(entry)
        val resumeState = pausedInstaller.states.value.getValue(entry.id)
        assertEquals(LocalDownloadState.Status.Failed, resumeState.status)
        assertTrue(resumeState.error?.contains("paused", ignoreCase = true) == true)
        assertEquals(0, server.requestCount)

        val srcFile = tempFolder.newFile("custom.litertlm").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val importErr = runCatching { pausedStore.importModel("custom", srcFile) }.exceptionOrNull()
        assertTrue(importErr is IllegalStateException && importErr.message?.contains("paused", ignoreCase = true) == true)

        val deleteErr = runCatching { pausedStore.deleteModel("custom") }.exceptionOrNull()
        assertTrue(deleteErr is IllegalStateException && deleteErr.message?.contains("paused", ignoreCase = true) == true)

        File(modelsDir, "leftover.tar.bz2.part").writeBytes(byteArrayOf(9, 8, 7))
        val clearErr = runCatching { pausedStore.clearIncomplete("leftover") }.exceptionOrNull()
        assertTrue(clearErr is IllegalStateException && clearErr.message?.contains("paused", ignoreCase = true) == true)
        val clearAllErr = runCatching { pausedStore.clearAllIncomplete() }.exceptionOrNull()
        assertTrue(clearAllErr is IllegalStateException && clearAllErr.message?.contains("paused", ignoreCase = true) == true)
        assertTrue(File(modelsDir, "leftover.tar.bz2.part").isFile)
    }

    @Test
    fun pauseAllSuspendsDownloadKeepsPartNoAutoResumeAndManualResumeCompletes() = runBlocking {
        val paused = AtomicBoolean(false)
        val pausedStore = LocalModelStore(
            defaultDir = modelsDir,
            freeBytesProvider = { Long.MAX_VALUE / 2 },
            isPaused = { paused.get() },
        )
        val pausedInstaller = LocalModelInstaller(
            store = pausedStore,
            scope = scope,
            isPaused = { paused.get() },
        )

        val payload = ByteArray(128 * 1024) { (it % 251).toByte() }
        val fullSha = sha256(payload)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload))
                .throttleBody(16 * 1024L, 120L, TimeUnit.MILLISECONDS),
        )

        val entry = sampleEntry(
            id = "qwen3-0.6b-int4",
            url = server.url("/qwen3.litertlm").toString(),
            sha256 = fullSha,
        ).copy(format = ".litertlm", role = LocalModelRole.Llm)

        pausedInstaller.download(entry)
        withTimeout(10_000L) {
            pausedInstaller.states.first { states ->
                val st = states[entry.id]
                st?.status == LocalDownloadState.Status.Downloading && st.bytesDownloaded > 0L
            }
        }

        paused.set(true)
        pausedInstaller.pauseAll()
        val pausedState = withTimeout(5_000L) {
            pausedInstaller.states.first { states ->
                states[entry.id]?.status == LocalDownloadState.Status.Paused
            }.getValue(entry.id)
        }
        assertEquals(LocalDownloadState.Status.Paused, pausedState.status)
        val partFile = File(modelsDir, "${entry.id}.litertlm.part")
        assertTrue("Expected .part file to be preserved", partFile.isFile)
        val partialLen = partFile.length()
        assertTrue("Expected non-empty .part file, got $partialLen", partialLen in 1 until payload.size.toLong())
        val firstReq = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull(firstReq)
        val requestsBeforeUnpause = server.requestCount

        // Unpausing must NOT auto-resume the download.
        paused.set(false)
        delay(250L)
        assertEquals(LocalDownloadState.Status.Paused, pausedInstaller.states.value[entry.id]?.status)
        assertEquals(requestsBeforeUnpause, server.requestCount)
        val resumeOffset = partFile.length()
        assertTrue("Expected non-empty .part file before resume, got $resumeOffset", resumeOffset in 1 until payload.size.toLong())

        // Manual resume sends Range header and finishes cleanly.
        val remaining = payload.copyOfRange(resumeOffset.toInt(), payload.size)
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .addHeader("Content-Range", "bytes $resumeOffset-${payload.size - 1}/${payload.size}")
                .setBody(Buffer().write(remaining)),
        )
        pausedInstaller.resume(entry)
        val finalState = withTimeout(10_000L) {
            pausedInstaller.states.first { states ->
                val st = states[entry.id]?.status
                st == LocalDownloadState.Status.Completed || st == LocalDownloadState.Status.Failed
            }.getValue(entry.id)
        }
        assertEquals("Unexpected error: ${finalState.error}", LocalDownloadState.Status.Completed, finalState.status)
        val resumeReq = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull(resumeReq)
        assertEquals("bytes=$resumeOffset-", resumeReq!!.getHeader("Range"))
        val finalFile = File(modelsDir, "${entry.id}.litertlm")
        assertTrue(finalFile.isFile)
        assertArrayEquals(payload, finalFile.readBytes())
        assertFalse(partFile.exists())
    }

    @Test
    fun incompleteDownloadsLeftoverBytesAndClearIncompleteArePrefixSafe() {
        File(modelsDir, "whisper-tiny.tar.bz2.part").writeBytes(ByteArray(100))
        File(modelsDir, "whisper-tiny-int8.tar.bz2.part").writeBytes(ByteArray(250))
        val extracting = File(modelsDir, "whisper-tiny.extracting").apply { mkdirs() }
        File(extracting, "partial.bin").writeBytes(ByteArray(50))

        val list = store.incompleteDownloads()
        assertEquals(2, list.size)
        assertEquals(400L, store.leftoverBytes())

        val tiny = list.first { it.id == "whisper-tiny" }
        assertEquals(150L, tiny.bytes)
        assertTrue(tiny.hasPartFile)
        assertTrue(tiny.hasExtractingDir)

        val tinyInt8 = list.first { it.id == "whisper-tiny-int8" }
        assertEquals(250L, tinyInt8.bytes)
        assertTrue(tinyInt8.hasPartFile)
        assertFalse(tinyInt8.hasExtractingDir)

        val freed = store.clearIncomplete("whisper-tiny")
        assertEquals(150L, freed)
        assertEquals(250L, store.leftoverBytes())
        assertEquals(listOf("whisper-tiny-int8"), store.incompleteDownloads().map { it.id })

        val freedRest = store.clearAllIncomplete()
        assertEquals(250L, freedRest)
        assertEquals(0L, store.leftoverBytes())
        assertTrue(store.incompleteDownloads().isEmpty())
    }

    @Test
    fun abandonedImportTempFilesAreTrackedAndCleared() {
        val shortTmp = File(modelsDir, "gemma-3n.litertlm.tmp").apply { writeBytes(ByteArray(120)) }
        val longTmp = File(modelsDir, "gemma-3n-e2b-it.litertlm.tmp").apply { writeBytes(ByteArray(340)) }
        val onnxTmp = File(modelsDir, "custom-stt.onnx.tmp").apply { writeBytes(ByteArray(80)) }

        assertTrue(store.installedIds().isEmpty())
        assertNull(store.fileFor("gemma-3n"))
        assertNull(store.fileFor("gemma-3n-e2b-it"))

        val leftovers = store.incompleteDownloads()
        assertEquals(3, leftovers.size)
        assertEquals(540L, store.leftoverBytes())

        val shortItem = leftovers.first { it.id == "gemma-3n" }
        assertEquals(120L, shortItem.bytes)
        assertTrue(shortItem.hasTempFile)
        assertFalse(shortItem.hasPartFile)
        assertFalse(shortItem.hasExtractingDir)

        val freedOne = store.clearIncomplete("gemma-3n")
        assertEquals(120L, freedOne)
        assertFalse(shortTmp.exists())
        assertTrue(longTmp.isFile)
        assertTrue(onnxTmp.isFile)
        assertEquals(420L, store.leftoverBytes())

        val freedAll = store.clearAllIncomplete()
        assertEquals(420L, freedAll)
        assertFalse(longTmp.exists())
        assertFalse(onnxTmp.exists())
        assertEquals(0L, store.leftoverBytes())
        assertTrue(store.incompleteDownloads().isEmpty())
    }

    @Test
    fun cancellingInFlightDownloadThatThrowsIoExceptionLeavesNoFailedState() = runBlocking {
        val requestStarted = CountDownLatch(1)
        val releaseIoError = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor {
                requestStarted.countDown()
                assertTrue("Timed out waiting to release IO error", releaseIoError.await(5, TimeUnit.SECONDS))
                throw IOException("Canceled")
            }
            .build()
        val cancelScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cancelInstaller = LocalModelInstaller(store = store, client = client, scope = cancelScope)
        try {
            val entry = sampleEntry(
                id = "qwen3-0.6b-int4",
                url = server.url("/qwen3.litertlm").toString(),
                sha256 = "a".repeat(64),
            ).copy(format = ".litertlm", role = LocalModelRole.Llm)

            cancelInstaller.download(entry)
            assertTrue("Download request did not start", requestStarted.await(5, TimeUnit.SECONDS))

            cancelInstaller.cancel(entry.id)
            releaseIoError.countDown()
            withTimeout(5_000L) {
                cancelScope.coroutineContext[Job]!!.children.toList().forEach { it.join() }
            }

            assertNull("Cancelled download must not leave a Failed state", cancelInstaller.states.value[entry.id])
            assertFalse(File(modelsDir, "${entry.id}.litertlm.part").exists())
        } finally {
            cancelScope.cancel()
        }
    }

    private suspend fun awaitTerminalState(entryId: String): LocalDownloadState =
        withTimeout(10_000L) {
            installer.states.first { states ->
                val status = states[entryId]?.status
                status == LocalDownloadState.Status.Completed || status == LocalDownloadState.Status.Failed
            }.getValue(entryId)
        }

    private fun sampleEntry(id: String, url: String, sha256: String): LocalModelEntry =
        LocalModelEntry(
            id = id,
            name = "Whisper Tiny (int8)",
            family = "whisper",
            role = LocalModelRole.Stt,
            format = "tar.bz2",
            sizeMb = 1,
            ramGb = 0.5,
            languages = listOf("en", "az"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = url,
            sha256 = sha256,
            license = "MIT",
            summary = "Test entry",
            recommendedForWeakPhones = true,
        )

    private sealed interface TarItem {
        data class Dir(val name: String) : TarItem
        data class Bytes(val name: String, val data: ByteArray) : TarItem
    }

    private fun buildTarBz2(items: List<TarItem>): ByteArray {
        val baos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(baos).use { bz2 ->
            TarArchiveOutputStream(bz2).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                for (item in items) {
                    when (item) {
                        is TarItem.Dir -> {
                            val entry = TarArchiveEntry(item.name)
                            tar.putArchiveEntry(entry)
                            tar.closeArchiveEntry()
                        }
                        is TarItem.Bytes -> {
                            val entry = TarArchiveEntry(item.name)
                            entry.size = item.data.size.toLong()
                            tar.putArchiveEntry(entry)
                            tar.write(item.data)
                            tar.closeArchiveEntry()
                        }
                    }
                }
                tar.finish()
            }
        }
        return baos.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
