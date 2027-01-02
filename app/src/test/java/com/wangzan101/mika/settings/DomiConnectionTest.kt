package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.domi.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class DomiConnectionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun store() = ProviderStore(tmp.root, AesGcmKeyCipher { aes })
    private val local = "http://127.0.0.1:3425/v1"
    private val token = "private-test-token"
    private val models = listOf(ListedModel("workbuddy/fast-model"), ListedModel("qoder/fast-model"))

    @Test fun onlyLocalResultFromPinnedPackage() {
        val pin = "a".repeat(64)
        assertTrue(trustedSigner(DOMI, pin, pin))
        assertFalse(trustedSigner(DOMI, pin, ""))
        assertFalse(trustedSigner(DOMI, "b".repeat(64), pin))
        assertFalse(trustedSigner("$DOMI.other", pin, pin))
        assertTrue(validLocalLink(local, token))
        for (u in listOf("http://localhost:123/v1", "http://127.0.0.1:0/v1", "http://127.0.0.1:65536/v1",
            "$local#bad", "$local?key=1", "http://127.0.0.1:1@evil.test/v1", "$local/../")) assertFalse(validLocalLink(u, token))
        for (k in listOf("", "x", "key1,key2", "key\nheader", "token ")) assertFalse(validLocalLink(local, k))
    }

    @Test fun officialReleaseOrNoDownload() {
        val base = "$REPO/releases/download/v1"
        val arm64 = listOf("arm64-v8a", "armeabi-v7a")
        assertNull(chooseApk(listOf("$base/debug.apk", "$base/unsigned.apk", "$base/x86.apk",
            "https://example.com/domI.apk", "$REPO-other/releases/download/v1/test.apk"), arm64))
        assertEquals("$base/Domi-arm64.apk", chooseApk(listOf("$base/Domi.apk", "$base/Domi-arm64.apk"), arm64))
        assertEquals("$base/Domi.apk", chooseApk(listOf("$base/Domi.apk"), arm64))
    }

    @Test fun preservesMainOnReconnectAndEncryptsKey() {
        val s = store()
        val manual = s.connect("Local", ProviderConfig.Kind.OpenAiCompat, local, token, models)
        assertTrue(s.use(ModelRole.Main, manual.id, models[0].id, Capabilities(true, false, 8192, false)))
        val linked = s.connectDomi(local, token, models)
        assertEquals(manual.id, linked.id)
        val moved = local.replace("3425", "4100")
        val rotated = s.connectDomi(moved, token + "2", models.reversed())
        assertEquals(linked.id, rotated.id)
        val saved = store()
        val p = saved.providers.value.single()
        assertTrue(p.isDomi)
        assertEquals(moved, p.baseUrl)
        assertEquals(models.reversed().map { it.id }, p.models?.map { it.id })
        assertEquals(moved, saved.list().single().baseUrl)
        assertTrue(saved.isMainModel(p.id, models.first().id))
        assertEquals(listOf(token + "2"), saved.providerKeys(p.id))
        tmp.root.walk().filter { it.isFile }.forEach { assertFalse(it.readText().contains(token)) }
        saved.removeProvider(p.id)
        assertTrue(store().providers.value.isEmpty())
        assertTrue(store().providerKeys(p.id).isEmpty())
    }

    @Test fun neverOverwritesAnUnrelatedManualProvider() {
        val s = store()
        val manual = s.connect("Domi", ProviderConfig.Kind.OpenAiCompat, local, "other-key", models)
        val p = s.connectDomi(local, token, models)
        assertNotEquals(manual.id, p.id)
        assertEquals(listOf("other-key"), s.providerKeys(manual.id))
        assertEquals(2, store().providers.value.size)
    }
}
