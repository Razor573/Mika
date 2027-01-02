package com.wangzan101.mika.settings

import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelCatalog
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.OpenAiCompatModel
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.Proxy

/** Run explicitly on an isolated device with a single local llama-server model, using -e testLlamaCpp true. */
class LocalGgufDeviceTest {
    @Test fun listsAndRunsModelOnDevice() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testLlamaCpp") == "true")
        val local = ProviderPresets.all.single { it.label == "llama.cpp" }
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).build()
        val list = ModelCatalog(http).openAiCompat(local.baseUrl, null) as ModelListResult.Ok
        val model = OpenAiCompatModel(local.baseUrl, null, list.models.single().id, local.capabilities, http)
        val user = Message(Role.User, listOf(Part.Text("Say hello in English.")), Author.Mika)
        val reply = model.complete("Reply in one short sentence.", listOf(user), emptyList())
        assertTrue(reply.parts.filterIsInstance<Part.Text>().any { it.text.isNotBlank() })
    }
}
