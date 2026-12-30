package com.wangzan101.mika.localmodel

import com.wangzan101.mika.core.model.local.DeviceSuitability
import com.wangzan101.mika.core.model.local.LocalModelEntry
import com.wangzan101.mika.core.model.local.LocalModelRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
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
import java.security.MessageDigest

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
