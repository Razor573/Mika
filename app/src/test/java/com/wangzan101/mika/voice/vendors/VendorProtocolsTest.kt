package com.wangzan101.mika.voice.vendors

import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.Pcm16
import com.wangzan101.mika.voice.model.VoiceErrorCategory
import com.wangzan101.mika.voice.model.VoiceFailover
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.model.VoiceVendors
import com.wangzan101.mika.voice.vendors.VendorHttp.path
import com.wangzan101.mika.voice.vendors.VendorHttp.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.Base64

class VendorProtocolsTest {
    private fun obj(text: String) = VendorHttp.json.parseToJsonElement(text).jsonObject

    @Test fun `wav round trip keeps samples and rate`() {
        val samples = ShortArray(100) { (it * 300 - 15000).toShort() }
        val decoded = Pcm16.parseWav(Pcm16.wav(Pcm16.toBytes(samples), 24_000))!!
        assertEquals(24_000, decoded.sampleRate)
        assertArrayEquals(samples, decoded.samples)
    }

    @Test fun `resample halves length from 16k to 8k`() {
        assertEquals(800, Pcm16.resample(ShortArray(1600), 16_000, 8_000).size)
    }

    @Test fun `concatenated json objects split even with braces in strings`() {
        val list = VendorHttp.jsonObjects("""{"a":"}{"}
{"b":{"c":1}}{"d":2}""")
        assertEquals(3, list.size)
        assertEquals("}{", list[0].path("a").string())
    }

    @Test fun `volc stream joins audio and stops on an error code`() {
        val a = Base64.getEncoder().encodeToString(byteArrayOf(1, 2))
        val b = Base64.getEncoder().encodeToString(byteArrayOf(3))
        val body = """{"code":0,"data":"$a"}
{"code":0,"data":"$b"}
{"code":20000000,"message":"ok","data":null}"""
        assertArrayEquals(byteArrayOf(1, 2, 3), VendorTts.parseVolc(body))
        assertThrows(ModelError.Server::class.java) { VendorTts.parseVolc("""{"code":40000001,"message":"bad"}""") }
    }

    @Test fun `volc body carries speaker, pcm 24k and speech rate`() {
        val body = obj(VendorTts.volcBody("你好", "zh_female_vv_uranus_bigtts", 1.5f))
        assertEquals("zh_female_vv_uranus_bigtts", body.path("req_params", "speaker").string())
        assertEquals("pcm", body.path("req_params", "audio_params", "format").string())
        assertEquals("50", body.path("req_params", "audio_params", "speech_rate").toString())
    }

    @Test fun `minimax maps status codes and decodes hex pcm`() {
        val ok = VendorTts.parseMiniMax(obj("""{"data":{"audio":"0102"},"extra_info":{"audio_sample_rate":24000},"base_resp":{"status_code":0}}"""))
        assertArrayEquals(byteArrayOf(1, 2), ok.pcm)
        assertThrows(ModelError.Auth::class.java) {
            VendorTts.parseMiniMax(obj("""{"base_resp":{"status_code":1004,"status_msg":"auth"}}"""))
        }
    }

    @Test fun `tencent errors become categorized`() {
        assertThrows(ModelError.Auth::class.java) {
            VendorStt.parseTencent(obj("""{"Response":{"Error":{"Code":"AuthFailure.SignatureFailure","Message":"x"}}}"""))
        }
        assertEquals("hi", VendorStt.parseTencent(obj("""{"Response":{"Result":"hi"}}""")).path("Result").string())
    }

    @Test fun `tencent signing is stable and scoped by date and service`() {
        val a = TencentAuth.headers("asr", "SentenceRecognition", "2019-06-14", "{}", "id", "key", epochSeconds = 1_700_000_000)
        val b = TencentAuth.headers("asr", "SentenceRecognition", "2019-06-14", "{}", "id", "key", epochSeconds = 1_700_000_000)
        assertEquals(a, b)
        assertTrue(a["Authorization"]!!.startsWith("TC3-HMAC-SHA256 Credential=id/2023-11-14/asr/tc3_request"))
        assertEquals("asr.tencentcloudapi.com", a["Host"])
    }

    @Test fun `xfyun url carries signed authorization`() {
        val url = XfyunAuth.url("iat-api.xfyun.cn", "/v2/iat", "k", "s", 0)
        assertTrue(url.startsWith("wss://iat-api.xfyun.cn/v2/iat?authorization="))
        assertTrue(url.contains("date=Thu%2C%2001%20Jan%201970"))
    }

    @Test fun `xfyun words are joined and first frame has business params`() {
        val words = VendorStt.xfyunWords(obj("""{"data":{"result":{"ws":[{"cw":[{"w":"你"}]},{"cw":[{"w":"好"}]}]},"status":2}}"""))
        assertEquals("你好", words)
        val first = obj(VendorStt.xfyunAudioFrame("app", "zh", 0, ByteArray(2)))
        assertEquals("app", first.path("common", "app_id").string())
        val later = obj(VendorStt.xfyunAudioFrame("app", "zh", 1, ByteArray(2)))
        assertEquals(null, later["common"])
    }

    @Test fun `azure and deepgram parsing`() {
        assertEquals("hello", VendorStt.parseAzure(obj("""{"RecognitionStatus":"Success","DisplayText":"hello"}""")))
        assertEquals("", VendorStt.parseAzure(obj("""{"RecognitionStatus":"NoMatch"}""")))
        assertEquals("hi", VendorStt.parseDeepgram(obj("""{"results":{"channels":[{"alternatives":[{"transcript":"hi"}]}]}}""")))
        assertEquals("zh-CN", VendorStt.azureLocale(null))
        assertEquals("en-US", VendorStt.azureLocale("en"))
    }

    @Test fun `azure ssml escapes text and takes locale from voice`() {
        val ssml = VendorTts.azureSsml("a<b", "en-US-JennyNeural", 1f)
        assertTrue(ssml.contains("xml:lang='en-US'"))
        assertTrue(ssml.contains("a&lt;b"))
    }

    @Test fun `long text is cut at sentence marks within the limit`() {
        val text = "第一句话说完了。第二句话也说完了。第三句。"
        val pieces = VendorTts.pieces(text, 10)
        assertTrue(pieces.all { it.length <= 10 })
        assertEquals(text, pieces.joinToString(""))
    }

    @Test fun `vendor model joins pieces into one wav at the first rate`() = runBlocking {
        val calls = mutableListOf<String>()
        val model = VendorTtsModel("m", TtsCapabilities(), "v", 4) { text, voice, _ ->
            calls += "$voice:$text"
            PcmAudio(ByteArray(text.length * 2), 16_000)
        }
        val out = model.synthesize(TtsRequest("ab。cd。"))
        assertEquals(listOf("v:ab。", "v:cd。"), calls)
        val decoded = Pcm16.parseWav(out.bytes)!!
        assertEquals(16_000, decoded.sampleRate)
        assertEquals(6, decoded.samples.size)
    }

    @Test fun `a wait that runs out of time is a timeout error, cancelling the caller stays a cancellation`() = runBlocking {
        val thrown = assertThrows(ModelError.Network::class.java) {
            runBlocking { VendorHttp.within(50, "wait") { delay(60_000); "late" } }
        }
        assertTrue(thrown.cause is SocketTimeoutException)
        assertEquals("ok", VendorHttp.within(60_000, "wait") { "ok" })

        var seen: Throwable? = null
        val started = CompletableDeferred<Unit>()
        val job = launch {
            try {
                VendorHttp.within(60_000, "wait") { started.complete(Unit); delay(60_000); "late" }
            } catch (e: Throwable) {
                seen = e
                throw e
            }
        }
        started.await()
        job.cancelAndJoin()
        assertTrue(seen is CancellationException)
        assertFalse(seen is TimeoutCancellationException)
    }

    /** A local server that accepts the request and never answers, so the handshake can only time out. */
    private fun withSilentServer(block: (url: String) -> Unit) {
        val server = MockWebServer()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.start()
        try {
            block(server.url("/").toString())
        } finally {
            server.shutdown()
        }
    }

    @Test fun `socket open that times out is a timeout error, not a cancellation`() {
        withSilentServer { url ->
            val thrown = assertThrows(ModelError.Network::class.java) {
                runBlocking { VendorHttp.openSocket(url, OkHttpClient(), timeoutMs = 200) }
            }
            assertTrue(thrown.cause is SocketTimeoutException)
            assertEquals(VoiceErrorCategory.TIMEOUT, VoiceModelError.from(thrown).category)
            assertTrue(VoiceFailover.canTryNext(thrown))
        }
    }

    @Test fun `socket open that times out moves the chain to the next model`() {
        withSilentServer { url ->
            val tried = mutableListOf<String>()
            val result = runBlocking {
                VoiceFailover.run(listOf("a", "b"), { it }) { m, _ ->
                    tried += m
                    if (m == "a") VendorHttp.openSocket(url, OkHttpClient(), timeoutMs = 200)
                    "ok:$m"
                }
            }
            assertEquals("ok:b", result)
            assertEquals(listOf("a", "b"), tried)
        }
    }

    /** Speaks two pieces through one ElevenLabs model, with [saved] as the chosen voice, against [voices] as the voice list. */
    private fun speakElevenLabs(
        voices: MockResponse, saved: String? = null, nextPage: MockResponse? = null,
    ): Pair<Result<Unit>, List<String>> {
        val server = MockWebServer()
        val paths = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths += request.path.orEmpty().substringBefore('?')
                if (!request.path.orEmpty().startsWith("/v2/voices")) return MockResponse().setBody("\u0001\u0002")
                return when (request.requestUrl?.queryParameter("next_page_token")) {
                    null -> voices
                    "more+&=" -> nextPage ?: MockResponse().setResponseCode(400)
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val vendor = VoiceVendors.byId("elevenlabs")!!.plan(mapOf(VoiceVendors.F_API_KEY to "k"))
            val binding = vendor.models.firstNotNullOf { it.tts }
            val piece = VendorTts.elevenLabs("m", "k", base = "http://127.0.0.1:${server.port}")
            val model = VendorTtsModel("m", TtsCapabilities(), binding.voice, 5, piece)
            return runCatching { runBlocking { model.synthesize(TtsRequest("One. Two.", voice = saved)) }; Unit } to paths.toList()
        } finally {
            server.shutdown()
        }
    }

    @Test fun `elevenlabs searches later pages before replacing a saved voice`() {
        val old = "EXAVITQu4vr4xnSDxMaL"
        fun first(id: String) = MockResponse().setBody(
            """{"voices":[{"voice_id":"$id"}],"has_more":true,"next_page_token":"more+&="}""")
        fun last(id: String) = MockResponse().setBody("""{"voices":[{"voice_id":"$id"}],"has_more":false}""")
        fun check(saved: String?, firstId: String, next: MockResponse?, expected: String, pages: Int) {
            val (result, paths) = speakElevenLabs(first(firstId), saved, next)
            result.getOrThrow()
            assertEquals(List(pages) { "/v2/voices" } + List(2) { "/v1/text-to-speech/$expected" }, paths)
        }
        check(old, "mine", last(old), old, 2)
        check(old, "mine", last("other"), "mine", 2)
        check(old, "mine", first("other"), old, 2)
        check(old, old, null, old, 1)
        check(null, "mine", null, "mine", 1)
    }

    @Test fun `a fresh elevenlabs service speaks with a voice the account has`() {
        val (result, paths) = speakElevenLabs(MockResponse().setBody("""{"voices":[{"voice_id":"mine","name":"Me"},{"voice_id":"other"}]}"""))
        result.getOrThrow()
        // 音色只查一次,后面几段接着用
        assertEquals(listOf("/v2/voices", "/v1/text-to-speech/mine", "/v1/text-to-speech/mine"), paths)
    }

    @Test fun `without a voice to use elevenlabs asks for a voice id instead of speaking`() {
        for (voices in listOf(MockResponse().setResponseCode(401), MockResponse().setBody("""{"voices":[]}"""))) {
            val (result, paths) = speakElevenLabs(voices)
            val error = VoiceModelError.from(result.exceptionOrNull()!!)
            assertEquals(VoiceErrorCategory.INCOMPLETE_CONFIG, error.category)
            assertTrue("a backup voice takes over", VoiceFailover.canTryNext(error))
            assertTrue(error.detail, "voice ID" in error.detail)
            assertEquals(listOf("/v2/voices"), paths)
        }
    }

    /** 旧版预设写死的音色可能还存在设置里:账号里没有了就换账号的第一个,还有就照用;列不出音色时照旧用它。别的音色不查列表。 */
    @Test fun `a voice saved from the old elevenlabs preset is checked against the account`() {
        val old = "EXAVITQu4vr4xnSDxMaL"
        fun spoken(voices: MockResponse, saved: String): List<String> {
            val (result, paths) = speakElevenLabs(voices, saved)
            result.getOrThrow()
            return paths
        }
        fun speech(voice: String) = List(2) { "/v1/text-to-speech/$voice" }
        val list = listOf("/v2/voices")
        assertEquals(list + speech("mine"), spoken(MockResponse().setBody("""{"voices":[{"voice_id":"mine"}]}"""), old))
        assertEquals(list + speech(old), spoken(MockResponse().setBody("""{"voices":[{"voice_id":"mine"},{"voice_id":"$old"}]}"""), old))
        assertEquals(list + speech(old), spoken(MockResponse().setResponseCode(401), old))
        assertEquals(speech("cloned"), spoken(MockResponse().setBody("""{"voices":[{"voice_id":"mine"}]}"""), "cloned"))
    }
}
