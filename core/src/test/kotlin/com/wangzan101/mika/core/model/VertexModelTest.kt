package com.wangzan101.mika.core.model

import com.wangzan101.mika.core.model.oauth.VertexEndpoints
import com.wangzan101.mika.core.model.usage.ModelHttpAttempts
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class VertexModelTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().also { it.start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun model(
        projectId: String = "proj-1",
        location: String = "global",
        modelId: String = "gemini-4-argon",
        token: BearerToken = BearerToken.fixed("vt-1"),
        vision: Boolean = false,
        reasoningEffort: String? = null,
        headers: Map<String, String> = mapOf("User-Agent" to "MikaTest/1.0"),
        baseUrl: String? = server.url("/").toString().trimEnd('/'),
    ) = VertexModel(
        projectId = projectId,
        location = location,
        token = token,
        model = modelId,
        capabilities = Capabilities(toolCalls = true, vision = vision, contextTokens = 1_000_000, reasoning = true),
        http = OkHttpClient(),
        headers = headers,
        reasoningEffort = reasoningEffort,
        baseUrl = baseUrl,
    )

    private val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.Mika))
    private fun ok(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun sse(vararg chunks: String) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(chunks.joinToString("") { "data: $it\n\n" })

    private fun cand(parts: String, finish: String = "STOP") =
        """{"candidates":[{"content":{"role":"model","parts":$parts},"finishReason":"$finish"}]}"""

    private fun JsonObject.arr(k: String) = this[k]!!.jsonArray
    private fun JsonObject.obj(k: String) = this[k]!!.jsonObject
    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content

    @Test
    fun parsesFunctionCallsAndUsesBearerWithoutApiKeyHeader() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"},{"functionCall":{"name":"phone_tap","args":{"ref":"a1"}}},{"functionCall":{"name":"phone_back","args":{}}}]""")))
        val r = model(headers = mapOf("User-Agent" to "MikaTest/1.0", "x-goog-api-key" to "should-be-stripped")).complete("s", user, emptyList())
        assertEquals(
            listOf(
                Part.Text("ok"),
                Part.ToolCall("gemini-0-phone_tap", "phone_tap", """{"ref":"a1"}"""),
                Part.ToolCall("gemini-1-phone_back", "phone_back", "{}"),
            ),
            r.parts,
        )
        assertEquals(StopReason.ToolUse, r.stopReason)

        val req = server.takeRequest()
        assertEquals("/v1/projects/proj-1/locations/global/publishers/google/models/gemini-4-argon:generateContent", req.path)
        assertEquals("Bearer vt-1", req.getHeader("Authorization"))
        assertEquals("proj-1", req.getHeader("x-goog-user-project"))
        assertEquals("MikaTest/1.0", req.getHeader("User-Agent"))
        assertNull(req.getHeader("x-goog-api-key"))
    }

    @Test
    fun streamingEmitsCumulativeDeltasAndHandlesTrailingUsageChunk() = runTest {
        server.enqueue(
            sse(
                """{"candidates":[{"content":{"parts":[{"text":"think","thought":true}]}}]}""",
                """{"candidates":[{"content":{"parts":[{"text":"Hel"}]}}]}""",
                """{"candidates":[{"content":{"parts":[{"text":"lo"},{"functionCall":{"name":"phone_tap","args":{"ref":"b2"}},"thoughtSignature":"SIG1"}]}}]}""",
                """{"candidates":[{"finishReason":"STOP"}]}""",
                """{"usageMetadata":{"promptTokenCount":50,"candidatesTokenCount":10,"thoughtsTokenCount":4,"cachedContentTokenCount":12}}""",
            ),
        )
        val emitted = mutableListOf<String>()
        val reply = model(location = "us-central1", modelId = "gemini-4-hydrogen").completeStreaming("s", user, emptyList()) {
            emitted += it
        }
        assertEquals(listOf("Hel", "Hello"), emitted)
        assertEquals(
            listOf(
                Part.Thinking("think"),
                Part.Text("Hello"),
                Part.ToolCall("gemini-0-phone_tap", "phone_tap", """{"ref":"b2"}""", "SIG1"),
            ),
            reply.parts,
        )
        assertEquals(StopReason.ToolUse, reply.stopReason)
        assertEquals(Usage(50, 14, 12, reasoningTokens = 4), reply.usage)

        val req = server.takeRequest()
        assertEquals(
            "/v1/projects/proj-1/locations/us-central1/publishers/google/models/gemini-4-hydrogen:streamGenerateContent?alt=sse",
            req.path,
        )
        assertEquals("text/event-stream", req.getHeader("Accept"))
        assertEquals("Bearer vt-1", req.getHeader("Authorization"))
        assertEquals("proj-1", req.getHeader("x-goog-user-project"))
        assertNull(req.getHeader("x-goog-api-key"))
    }

    @Test
    fun completeStreamingSupportsBufferedJsonFallback() = runTest {
        server.enqueue(ok("""{"candidates":[{"content":{"parts":[{"text":"buffered"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":3}}"""))
        val emitted = mutableListOf<String>()
        val reply = model().completeStreaming("s", user, emptyList()) { emitted += it }
        assertEquals(listOf("buffered"), emitted)
        assertEquals(listOf(Part.Text("buffered")), reply.parts)
        assertEquals(StopReason.EndTurn, reply.stopReason)
        assertEquals(Usage(10, 3, 0), reply.usage)
    }

    @Test
    fun retriesOnceOn401InBothCompleteAndCompleteStreaming() = runTest {
        val freshFlags = mutableListOf<Boolean>()
        val refreshableToken = object : BearerToken {
            override val refreshable: Boolean get() = true
            override suspend fun get(fresh: Boolean): String {
                freshFlags += fresh
                return if (fresh) "fresh-tok" else "stale-tok"
            }
        }

        // complete() 401 -> refresh -> 200
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"status":"UNAUTHENTICATED","message":"expired"}}"""))
        server.enqueue(ok(cand("""[{"text":"recovered"}]""")))
        val completeReply = model(token = refreshableToken).complete("s", user, emptyList())
        assertEquals(listOf(Part.Text("recovered")), completeReply.parts)
        assertEquals(listOf(false, true), freshFlags)
        assertEquals("Bearer stale-tok", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer fresh-tok", server.takeRequest().getHeader("Authorization"))

        freshFlags.clear()

        // completeStreaming() 401 -> refresh -> 200 SSE
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"status":"UNAUTHENTICATED","message":"expired"}}"""))
        server.enqueue(sse("""{"candidates":[{"content":{"parts":[{"text":"stream-ok"}]},"finishReason":"STOP"}]}"""))
        val emitted = mutableListOf<String>()
        val streamReply = model(token = refreshableToken).completeStreaming("s", user, emptyList()) { emitted += it }
        assertEquals(listOf("stream-ok"), emitted)
        assertEquals(listOf(Part.Text("stream-ok")), streamReply.parts)
        assertEquals(listOf(false, true), freshFlags)
        assertEquals("Bearer stale-tok", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer fresh-tok", server.takeRequest().getHeader("Authorization"))

        // Non-refreshable fixed token does not retry on 401
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"status":"UNAUTHENTICATED","message":"bad"}}"""))
        try {
            model(token = BearerToken.fixed("bad-fixed")).complete("s", user, emptyList())
            fail("Expected ModelError.Auth")
        } catch (_: ModelError.Auth) {
        }
        assertEquals("Bearer bad-fixed", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun thinkingToolsSanitizationVisionAndThoughtSignaturesMatchGeminiCodec() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        val schema = """{"${'$'}schema":"x","type":"object","additionalProperties":false,"properties":{"additionalProperties":{"type":"string","additionalProperties":false}}}"""
        val foreignHistory = listOf(
            Message(Role.User, listOf(Part.Text("go"), Part.Image("IMG")), Author.Mika),
            Message(Role.Assistant, listOf(Part.ToolCall("c1", "phone_tap", """{"ref":"r1"}"""), Part.ToolCall("c2", "phone_back", "{}")), Author.Mika),
            Message(Role.Tool, listOf(Part.ToolResult("c1", "done", isError = true)), Author.Mika),
        )
        model(vision = true, reasoningEffort = "high").complete("SYS", foreignHistory, listOf(ToolSpec("t", "desc", schema)))
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject

        assertEquals("SYS", body.obj("systemInstruction").arr("parts")[0].jsonObject.str("text"))
        val cfg = body.obj("generationConfig").obj("thinkingConfig")
        assertEquals("HIGH", cfg.str("thinkingLevel"))
        assertEquals("true", cfg["includeThoughts"]!!.jsonPrimitive.content)

        val params = body.arr("tools")[0].jsonObject.arr("functionDeclarations")[0].jsonObject.obj("parameters")
        assertFalse(params.containsKey("\$schema"))
        assertFalse(params.containsKey("additionalProperties"))
        assertTrue(params.obj("properties").containsKey("additionalProperties"))
        assertFalse(params.obj("properties").obj("additionalProperties").containsKey("additionalProperties"))

        val contents = body.arr("contents")
        assertEquals(listOf("user", "model", "user"), contents.map { it.jsonObject.str("role") })
        val userInline = contents[0].jsonObject.arr("parts")[1].jsonObject.obj("inlineData")
        assertEquals("image/png", userInline.str("mimeType"))
        val modelParts = contents[1].jsonObject.arr("parts")
        assertEquals(SKIP_SIGNATURE, modelParts[0].jsonObject.str("thoughtSignature"))
        assertFalse(modelParts[1].jsonObject.containsKey("thoughtSignature"))
        val fr = contents[2].jsonObject.arr("parts")[0].jsonObject.obj("functionResponse")
        assertEquals("phone_tap", fr.str("name"))
        assertEquals("true", fr.obj("response").str("is_error"))
    }

    @Test
    fun sanitizesUnsupportedVertexSchemaKeywordsAndJsonSchemaEdgeCases() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        val schema = """
            {
              "type": "object",
              "${'$'}schema": "https://json-schema.org/draft/2020-12/schema",
              "additionalProperties": false,
              "properties": {
                "score": {
                  "type": "number",
                  "exclusiveMinimum": 0,
                  "exclusiveMaximum": 100,
                  "multipleOf": 0.5
                },
                "nested": {
                  "type": "object",
                  "additionalProperties": false,
                  "properties": {
                    "count": {
                      "type": "integer",
                      "exclusiveMinimum": 1,
                      "exclusiveMaximum": 10,
                      "multipleOf": 2
                    }
                  },
                  "required": ["count", "missing"]
                },
                "nullableText": {"type": ["string", "null"], "minLength": 1},
                "choice": {"oneOf": [{"type": "string"}, {"type": "integer"}]},
                "nullableOneOf": {"oneOf": [{"type": "number", "exclusiveMinimum": 0}, {"type": "null"}]},
                "tuple": {"type": "array", "items": [{"type": "integer", "multipleOf": 2}, {"type": "string"}]},
                "mixedEnum": {"type": "string", "enum": [1, "ok", true]},
                "intEnum": {"type": "integer", "enum": [1, 2, 3]},
                "kind": {"const": "page"},
                "refOnly": {"${'$'}ref": "#/${'$'}defs/Target"},
                "freeForm": {"type": "object", "description": "arbitrary map"}
              },
              "required": ["score", "nested"]
            }
        """.trimIndent()

        model().complete("SYS", user, listOf(ToolSpec("strict_tool", "desc", schema)))
        val rawBody = server.takeRequest().body.readUtf8()
        val body = Json.parseToJsonElement(rawBody).jsonObject

        for (forbidden in listOf("exclusiveMinimum", "exclusiveMaximum", "multipleOf", "additionalProperties", "oneOf", "\$schema", "\$ref")) {
            assertFalse("Payload must not contain '$forbidden': $rawBody", rawBody.contains("\"$forbidden\""))
        }

        val params = body.arr("tools")[0].jsonObject.arr("functionDeclarations")[0].jsonObject.obj("parameters")
        val props = params.obj("properties")

        assertEquals("number", props.obj("score").str("type"))
        val nested = props.obj("nested")
        assertEquals("integer", nested.obj("properties").obj("count").str("type"))
        assertEquals(listOf("count"), nested.arr("required").map { it.jsonPrimitive.content })

        val nullableText = props.obj("nullableText")
        assertEquals("string", nullableText.str("type"))
        assertEquals("true", nullableText["nullable"]!!.jsonPrimitive.content)
        assertEquals("1", nullableText["minLength"]!!.jsonPrimitive.content)

        val choice = props.obj("choice")
        assertEquals(listOf("string", "integer"), choice.arr("anyOf").map { it.jsonObject.str("type") })

        val nullableOneOf = props.obj("nullableOneOf")
        assertEquals("number", nullableOneOf.str("type"))
        assertEquals("true", nullableOneOf["nullable"]!!.jsonPrimitive.content)
        assertFalse(nullableOneOf.containsKey("anyOf"))

        val tuple = props.obj("tuple")
        assertEquals("array", tuple.str("type"))
        assertEquals("integer", tuple.obj("items").str("type"))

        assertEquals(listOf("ok"), props.obj("mixedEnum").arr("enum").map { it.jsonPrimitive.content })
        assertFalse(props.obj("intEnum").containsKey("enum"))

        val kind = props.obj("kind")
        assertEquals("string", kind.str("type"))
        assertEquals(listOf("page"), kind.arr("enum").map { it.jsonPrimitive.content })

        assertEquals("string", props.obj("refOnly").str("type"))
        assertEquals("object", props.obj("freeForm").str("type"))
    }

    @Test
    fun verifiesHttpsUrlsAndRejectsNonLoopbackHttp() {
        assertEquals(
            "https://aiplatform.googleapis.com/v1/projects/p1/locations/global/publishers/google/models/gemini-4-argon:generateContent",
            VertexEndpoints.generateContentUrl("p1", "", "gemini-4-argon", stream = false),
        )
        assertEquals(
            "https://europe-west1-aiplatform.googleapis.com/v1/projects/p1/locations/europe-west1/publishers/google/models/gemini-4-carbon:streamGenerateContent?alt=sse",
            VertexEndpoints.streamGenerateContentUrl("p1", "europe-west1", "gemini-4-carbon"),
        )
        try {
            model(baseUrl = "http://insecure.example.com")
            fail("Expected non-loopback http:// baseUrl to be rejected")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun vertexCatalogFetchesLiveModelsPagesAndFailsWithoutHardcodedFallback() = runTest {
        val catalog = ModelCatalog(OkHttpClient())
        val base = server.url("/").toString().trimEnd('/')

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"message":"expired"}}"""))
        server.enqueue(
            ok(
                """{
                    "publisherModels": [
                        {"name": "publishers/google/models/gemini-2.5-pro", "displayName": "Gemini 2.5 Pro", "inputTokenLimit": 2000000, "thinking": true},
                        {"name": "publishers/google/models/imagen-3.0-generate-001"},
                        {"name": "publishers/google/models/gemini-embedding-001"}
                    ],
                    "nextPageToken": "page-2"
                }""",
            ),
        )
        server.enqueue(
            ok(
                """{
                    "publisherModels": [
                        {"name": "projects/proj-1/locations/us-central1/publishers/google/models/gemini-9-quantum@001", "displayName": "Gemini 9 Quantum", "inputTokenLimit": 1000000, "thinking": true},
                        {"name": "publishers/google/models/gemini-2.5-pro", "displayName": "Gemini 2.5 Pro Updated"}
                    ],
                    "nextPageToken": "page-2"
                }""",
            ),
        )

        val freshCalls = mutableListOf<Boolean>()
        val token = object : BearerToken {
            override val refreshable: Boolean get() = true
            override suspend fun get(fresh: Boolean): String {
                freshCalls += fresh
                return if (fresh) "tok-fresh" else "tok-stale"
            }
        }
        val okRes = catalog.vertex(token = token, location = "us-central1", projectId = "proj-1", baseUrl = base)
        val listed = (okRes as ModelListResult.Ok).models
        assertEquals(listOf("gemini-2.5-pro", "gemini-9-quantum"), listed.map { it.id })
        assertEquals("Gemini 2.5 Pro Updated", listed.first { it.id == "gemini-2.5-pro" }.displayName)
        assertEquals(2_000_000, listed.first { it.id == "gemini-2.5-pro" }.contextTokens)
        assertEquals(true, listed.first { it.id == "gemini-2.5-pro" }.reasoning)
        assertEquals("Gemini 9 Quantum", listed.first { it.id == "gemini-9-quantum" }.displayName)
        assertEquals(listOf(false, true), freshCalls)

        val req1 = server.takeRequest()
        assertEquals("/v1beta1/publishers/google/models?pageSize=100", req1.path)
        assertEquals("Bearer tok-stale", req1.getHeader("Authorization"))
        assertEquals("proj-1", req1.getHeader("x-goog-user-project"))
        assertNull(req1.getHeader("x-goog-api-key"))
        val req2 = server.takeRequest()
        assertEquals("/v1beta1/publishers/google/models?pageSize=100", req2.path)
        assertEquals("Bearer tok-fresh", req2.getHeader("Authorization"))
        val req3 = server.takeRequest()
        assertEquals("/v1beta1/publishers/google/models?pageSize=100&pageToken=page-2", req3.path)
        assertEquals(3, server.requestCount)

        server.enqueue(ok("""{"publisherModels":[]}"""))
        val emptyOk = catalog.vertex(token = BearerToken.fixed("vt"), baseUrl = base) as ModelListResult.Ok
        assertEquals(emptyList<ListedModel>(), emptyOk.models)
        server.takeRequest()

        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":404,"message":"not supported"}}"""))
        val notSupported = catalog.vertex(token = BearerToken.fixed("vt"), baseUrl = base) as ModelListResult.Failed
        assertEquals(ListFailure.NotSupported, notSupported.reason)
        server.takeRequest()

        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"message":"forbidden"}}"""))
        val authFail = catalog.vertex(token = BearerToken.fixed("vt"), baseUrl = base) as ModelListResult.Failed
        assertEquals(ListFailure.Auth, authFail.reason)
        server.takeRequest()
    }

    @Test
    fun vertexCatalogKeepsNovelGeminiModelsFiltersNonChatAndHandlesNetworkError() = runTest {
        val catalog = ModelCatalog(OkHttpClient())
        val base = server.url("/").toString().trimEnd('/')

        server.enqueue(
            ok(
                """{
                    "publisherModels": [
                        {"name": "publishers/google/models/gemini-4-neon", "displayName": "Gemini 4 Neon"},
                        {"name": "publishers/google/models/gemini-2.5-flash", "displayName": "Gemini 2.5 Flash"},
                        {"name": "publishers/google/models/gemini-3-pro-preview", "displayName": "Gemini 3 Pro Preview"},
                        {"name": "publishers/google/models/gemini-novel-alpha-99", "displayName": "Gemini Novel Alpha 99"},
                        {"name": "publishers/google/models/gemini-2.5-flash-preview-tts", "displayName": "Gemini 2.5 Flash Preview TTS"},
                        {"name": "publishers/google/models/gemini-2.5-flash-image", "displayName": "Gemini 2.5 Flash Image"},
                        {"name": "publishers/google/models/gemini-2.5-flash-native-audio-preview", "displayName": "Gemini Native Audio"},
                        {"name": "publishers/google/models/gemini-music-generation-001", "displayName": "Gemini Music Generation"},
                        {"name": "publishers/google/models/lyria-realtime-exp", "displayName": "Gemini Lyria"},
                        {"name": "publishers/google/models/gemini-robotics-er-1.5-preview"},
                        {"name": "publishers/google/models/gemini-deep-research-pro-preview"},
                        {"name": "publishers/google/models/veo-2.0-generate-001", "displayName": "Gemini Veo"},
                        {"name": "publishers/google/models/gemini-embedding-001"},
                        {"name": "publishers/google/models/gemini-live-2.5-flash-preview"},
                        {"name": "publishers/google/models/gemini-2.5-audio-preview"},
                        {"name": "publishers/google/models/gemma-3-27b-it", "displayName": "Gemma 3 27B"},
                        {"name": "publishers/google/models/gemini-bad-method", "supportedGenerationMethods": ["embedContent"]}
                    ]
                }""",
            ),
        )

        val okRes = catalog.vertex(token = BearerToken.fixed("vt"), baseUrl = base) as ModelListResult.Ok
        assertEquals(
            listOf("gemini-4-neon", "gemini-2.5-flash", "gemini-3-pro-preview", "gemini-novel-alpha-99"),
            okRes.models.map { it.id },
        )
        server.takeRequest()

        val noRetryCatalog = ModelCatalog(OkHttpClient.Builder().retryOnConnectionFailure(false).build())
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val networkFail = noRetryCatalog.vertex(token = BearerToken.fixed("vt"), baseUrl = base) as ModelListResult.Failed
        assertEquals(ListFailure.Network, networkFail.reason)
    }

    @Test
    fun vertexCatalogGlobalLocationFallsBackToUsCentral1On404() = runTest {
        val seenUrls = mutableListOf<String>()
        val jsonMedia = "application/json".toMediaType()
        val interceptorClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                seenUrls += url
                val (code, body) = if (req.url.host == "aiplatform.googleapis.com") {
                    404 to """{"error":{"code":404,"message":"not found on global"}}"""
                } else {
                    200 to """{"publisherModels":[{"name":"publishers/google/models/gemini-2.5-pro","displayName":"Gemini 2.5 Pro"}]}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody(jsonMedia))
                    .build()
            }
            .build()

        val res = ModelCatalog(interceptorClient).vertex(
            token = BearerToken.fixed("vt"),
            location = "global",
            projectId = "proj-1",
        ) as ModelListResult.Ok
        assertEquals(listOf("gemini-2.5-pro"), res.models.map { it.id })
        assertEquals(
            listOf(
                "https://aiplatform.googleapis.com/v1beta1/publishers/google/models?pageSize=100",
                "https://us-central1-aiplatform.googleapis.com/v1beta1/publishers/google/models?pageSize=100",
            ),
            seenUrls,
        )

        val both404Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("""{"error":{"code":404}}""".toResponseBody(jsonMedia))
                    .build()
            }
            .build()
        val failRes = ModelCatalog(both404Client).vertex(
            token = BearerToken.fixed("vt"),
            location = "global",
        ) as ModelListResult.Failed
        assertEquals(ListFailure.NotSupported, failRes.reason)
    }

    @Test
    fun inferenceProtocolGeminiReadsUsageMetadata() {
        val direct = Json.parseToJsonElement(
            """{"usageMetadata":{"promptTokenCount":120,"candidatesTokenCount":30,"thoughtsTokenCount":10,"cachedContentTokenCount":40}}""",
        ).jsonObject
        assertEquals(ReportedTokens(120, 40, 40), InferenceProtocol.Gemini.usageIn(direct))
    }

    @Test
    fun mapsErrorsAndFinishReasons() = runTest {
        suspend fun errorOf(status: Int, body: String, vararg headers: Pair<String, String>): ModelError {
            val r = MockResponse().setResponseCode(status).setBody(body)
            headers.forEach { r.setHeader(it.first, it.second) }
            server.enqueue(r)
            try {
                model().complete("s", user, emptyList())
            } catch (e: ModelError) {
                server.takeRequest()
                return e
            }
            fail("expected ModelError")
            throw IllegalStateException()
        }

        fun err(code: Int, status: String, msg: String) =
            """{"error":{"code":$code,"status":"$status","message":"$msg"}}"""

        assertTrue(errorOf(400, err(400, "INVALID_ARGUMENT", "The input token count (2000000) exceeds the maximum number of tokens allowed (1048576).")) is ModelError.ContextTooLong)
        assertTrue(errorOf(403, err(403, "PERMISSION_DENIED", "no")) is ModelError.Auth)
        val rl = errorOf(429, err(429, "RESOURCE_EXHAUSTED", "slow down"), "Retry-After" to "3")
        assertEquals(3000L, (rl as ModelError.RateLimited).retryAfterMs)
        assertTrue(errorOf(404, err(404, "NOT_FOUND", "models/x not found")) is ModelError.ModelNotFound)
        assertEquals(503, (errorOf(503, err(503, "UNAVAILABLE", "busy")) as ModelError.Server).status)

        server.enqueue(ok(cand("""[{"text":"x"}]""", "MAX_TOKENS")))
        assertEquals(StopReason.MaxTokens, model().complete("s", user, emptyList()).stopReason)
        server.takeRequest()

        server.enqueue(ok("""{"promptFeedback":{"blockReason":"SAFETY"}}"""))
        try {
            model().complete("s", user, emptyList())
            fail("expected ContentRefused")
        } catch (_: ModelError.ContentRefused) {
        }
        server.takeRequest()

        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"Invalid value at 'generation_config.thinking_config.thinking_level'"}}"""),
        )
        try {
            model(modelId = "gemini-3.8-flash").complete("s", user, listOf(ToolSpec("phone_tap", "Tap", """{"type":"object","properties":{"x":{"type":"integer"}}}""")))
            fail("expected ModelError")
        } catch (e: ModelError.Server) {
            assertEquals(400, e.status)
            assertTrue(e.message.orEmpty().contains("thinking_level"))
            server.takeRequest()
        }
    }

    @Test
    fun postInferenceTagsPayloadAndPostsJson() = runTest {
        val logical = buildJsonObject { put("model", "gemini-4-argon") }
        val built = withContext(ModelHttpAttempts()) {
            Request.Builder()
                .url(server.url("/v1/test"))
                .postInference(InferenceProtocol.Gemini, logical)
                .build()
        }
        val tag = built.tag(InferenceRequest::class.java)!!
        assertEquals(InferenceProtocol.Gemini, tag.protocol)
        assertEquals(logical, tag.payload)
        val sink = okio.Buffer()
        built.body!!.writeTo(sink)
        assertEquals(logical.toString(), sink.readUtf8())
    }

    @Test
    fun appliesCustomProviderRequestHeadersWhileEnforcingBearerAndStrippingApiKeyHeader() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        val base = server.url("/").toString().trimEnd('/')
        val custom = ProviderRequestHeaders(
            baseUrl = base,
            defaults = mapOf("User-Agent" to "MikaTest/1.0"),
            templates = mapOf("X-Custom-Gateway" to "tenant-42", "x-goog-api-key" to "leak-attempt"),
        )
        val reply = model(headers = custom, baseUrl = base).complete("s", user, emptyList())
        assertEquals(listOf(Part.Text("ok")), reply.parts)
        val req = server.takeRequest()
        assertEquals("tenant-42", req.getHeader("X-Custom-Gateway"))
        assertEquals("Bearer vt-1", req.getHeader("Authorization"))
        assertEquals("proj-1", req.getHeader("x-goog-user-project"))
        assertNull(req.getHeader("x-goog-api-key"))
    }

    @Test
    fun stripsUnsupportedExtensionKeysAndFormatsWithStrictAllowlist() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        val schema = """
            {
              "type": "object",
              "title": "StrictCheck",
              "description": "Root desc",
              "additionalProperties": false,
              "x-root-custom": true,
              "definitions": {
                "HeaderMap": {
                  "type": "object",
                  "x-mcp-header": "X-From-Def",
                  "additionalProperties": false,
                  "properties": {
                    "target": {"type": "string", "format": "uri", "x-mcp-header": "X-Target"}
                  }
                }
              },
              "properties": {
                "x-mcp-header": {
                  "type": "string",
                  "description": "Parameter literally named x-mcp-header must survive",
                  "x-mcp-header": "must-strip-keyword-value"
                },
                "uriField": {"type": "string", "format": "uri", "description": "URL"},
                "emailField": {"type": "string", "format": "email"},
                "dateTimeField": {"type": "string", "format": "date-time", "description": "ISO timestamp"},
                "enumField": {"type": "string", "format": "enum", "enum": ["open", "closed"]},
                "nullableUri": {"type": ["string", "null"], "format": "uri"},
                "nullableDate": {"type": ["string", "null"], "format": "date-time"},
                "int32Field": {"type": "integer", "format": "int32", "minimum": 0, "maximum": 100},
                "int64Field": {"type": "integer", "format": "int64"},
                "badIntFormat": {"type": "integer", "format": "uint64"},
                "floatField": {"type": "number", "format": "float"},
                "doubleField": {"type": "number", "format": "double"},
                "badNumFormat": {"type": "number", "format": "decimal"},
                "wrongTypeFormat": {"type": "string", "format": "int64"},
                "boolBadFormat": {"type": "boolean", "format": "uri"},
                "deep": {
                  "type": "object",
                  "x-custom": "drop-me",
                  "additionalProperties": false,
                  "properties": {
                    "itemsList": {
                      "type": "array",
                      "uniqueItems": true,
                      "items": {
                        "type": "object",
                        "additionalProperties": false,
                        "x-mcp-header": "X-Deep",
                        "properties": {
                          "link": {"type": "string", "format": "uri", "x-vendor": 123},
                          "updatedAt": {"type": "string", "format": "date-time"}
                        },
                        "required": ["link"]
                      }
                    }
                  },
                  "required": ["itemsList"]
                },
                "combined": {
                  "allOf": [
                    {"type": "object", "x-meta": 1, "properties": {"a": {"type": "string", "format": "uri"}}},
                    {"type": "object", "properties": {"b": {"type": "integer", "format": "int32"}}, "required": ["b"]}
                  ]
                },
                "unionBranch": {
                  "anyOf": [
                    {"type": "string", "format": "uri", "x-mcp-header": "X-A"},
                    {"type": "string", "format": "date-time", "x-custom": "drop"}
                  ]
                },
                "refDef": {"${'$'}ref": "#/definitions/HeaderMap"}
              },
              "required": ["uriField", "dateTimeField"]
            }
        """.trimIndent()

        model().complete("SYS", user, listOf(ToolSpec("strict_allowlist", "desc", schema)))
        val rawBody = server.takeRequest().body.readUtf8()
        val body = Json.parseToJsonElement(rawBody).jsonObject
        val params = body.arr("tools")[0].jsonObject.arr("functionDeclarations")[0].jsonObject.obj("parameters")
        val props = params.obj("properties")

        assertFalse(params.containsKey("additionalProperties"))
        assertFalse(params.containsKey("x-root-custom"))
        assertFalse(params.containsKey("definitions"))
        assertEquals("StrictCheck", params.str("title"))
        assertEquals("Root desc", params.str("description"))
        assertEquals(listOf("uriField", "dateTimeField"), params.arr("required").map { it.jsonPrimitive.content })

        // Property literally named "x-mcp-header" survives, but its own x-mcp-header keyword is stripped
        assertTrue(props.containsKey("x-mcp-header"))
        assertFalse(props.obj("x-mcp-header").containsKey("x-mcp-header"))
        assertEquals("Parameter literally named x-mcp-header must survive", props.obj("x-mcp-header").str("description"))

        // String format filtering: only enum and date-time survive
        assertFalse(props.obj("uriField").containsKey("format"))
        assertEquals("URL", props.obj("uriField").str("description"))
        assertFalse(props.obj("emailField").containsKey("format"))
        assertEquals("date-time", props.obj("dateTimeField").str("format"))
        assertEquals("enum", props.obj("enumField").str("format"))
        assertEquals(listOf("open", "closed"), props.obj("enumField").arr("enum").map { it.jsonPrimitive.content })
        assertFalse(props.obj("nullableUri").containsKey("format"))
        assertEquals("true", props.obj("nullableUri")["nullable"]!!.jsonPrimitive.content)
        assertEquals("date-time", props.obj("nullableDate").str("format"))

        // Integer & number format filtering
        assertEquals("int32", props.obj("int32Field").str("format"))
        assertEquals("0", props.obj("int32Field")["minimum"]!!.jsonPrimitive.content)
        assertEquals("100", props.obj("int32Field")["maximum"]!!.jsonPrimitive.content)
        assertEquals("int64", props.obj("int64Field").str("format"))
        assertFalse(props.obj("badIntFormat").containsKey("format"))
        assertEquals("float", props.obj("floatField").str("format"))
        assertEquals("double", props.obj("doubleField").str("format"))
        assertFalse(props.obj("badNumFormat").containsKey("format"))
        assertFalse(props.obj("wrongTypeFormat").containsKey("format"))
        assertFalse(props.obj("boolBadFormat").containsKey("format"))

        // Deeply nested object -> array -> items -> properties
        val deep = props.obj("deep")
        assertFalse(deep.containsKey("x-custom"))
        assertFalse(deep.containsKey("additionalProperties"))
        val itemsList = deep.obj("properties").obj("itemsList")
        assertFalse(itemsList.containsKey("uniqueItems"))
        val itemObj = itemsList.obj("items")
        assertFalse(itemObj.containsKey("additionalProperties"))
        assertFalse(itemObj.containsKey("x-mcp-header"))
        assertFalse(itemObj.obj("properties").obj("link").containsKey("format"))
        assertFalse(itemObj.obj("properties").obj("link").containsKey("x-vendor"))
        assertEquals("date-time", itemObj.obj("properties").obj("updatedAt").str("format"))
        assertEquals(listOf("link"), itemObj.arr("required").map { it.jsonPrimitive.content })

        // allOf flattened & sanitized
        val combined = props.obj("combined")
        assertFalse(combined.containsKey("allOf"))
        assertFalse(combined.containsKey("x-meta"))
        assertEquals("object", combined.str("type"))
        assertFalse(combined.obj("properties").obj("a").containsKey("format"))
        assertEquals("int32", combined.obj("properties").obj("b").str("format"))
        assertEquals(listOf("b"), combined.arr("required").map { it.jsonPrimitive.content })

        // anyOf branches recursively sanitized
        val unionBranches = props.obj("unionBranch").arr("anyOf").map { it.jsonObject }
        assertFalse(unionBranches[0].containsKey("format"))
        assertFalse(unionBranches[0].containsKey("x-mcp-header"))
        assertEquals("date-time", unionBranches[1].str("format"))
        assertFalse(unionBranches[1].containsKey("x-custom"))

        // $ref into definitions resolved and sanitized
        val refDef = props.obj("refDef")
        assertFalse(refDef.containsKey("x-mcp-header"))
        assertFalse(refDef.containsKey("additionalProperties"))
        assertEquals("object", refDef.str("type"))
        val target = refDef.obj("properties").obj("target")
        assertEquals("string", target.str("type"))
        assertFalse(target.containsKey("format"))
        assertFalse(target.containsKey("x-mcp-header"))
    }

    @Test
    fun sanitizesRealisticEverythingFetchAndGitHubMcpSchemas() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        val everythingGetHeaders = """
            {
              "type": "object",
              "additionalProperties": false,
              "properties": {
                "headerName": {
                  "type": "string",
                  "description": "Header name to inspect",
                  "x-mcp-header": "X-Custom-Header"
                }
              }
            }
        """.trimIndent()
        val fetchSchema = """
            {
              "type": "object",
              "title": "Fetch",
              "properties": {
                "url": {
                  "type": "string",
                  "format": "uri",
                  "minLength": 1,
                  "description": "URL to fetch"
                },
                "max_length": {
                  "type": "integer",
                  "default": 5000,
                  "exclusiveMinimum": 0,
                  "exclusiveMaximum": 1000000
                }
              },
              "required": ["url"]
            }
        """.trimIndent()
        val githubCreateOrUpdateFile = """
            {
              "type": "object",
              "additionalProperties": false,
              "properties": {
                "owner": {
                  "type": "string",
                  "description": "Repository owner",
                  "x-mcp-header": "X-MCP-Owner"
                },
                "repo": {
                  "type": "string",
                  "description": "Repository name",
                  "x-mcp-header": "X-MCP-Repo"
                },
                "path": {"type": "string", "description": "File path in repo"},
                "content": {"type": "string", "description": "File content"},
                "message": {"type": "string", "description": "Commit message"},
                "branch": {"type": "string", "description": "Branch name"}
              },
              "required": ["owner", "repo", "path", "content", "message", "branch"]
            }
        """.trimIndent()

        val tools = listOf(
            ToolSpec("mcp_everything__get_header_params", "Inspect headers", everythingGetHeaders),
            ToolSpec("mcp_fetch__fetch", "Fetch a URL", fetchSchema),
            ToolSpec("mcp_github__create_or_update_file", "Create or update file", githubCreateOrUpdateFile),
        )

        model().complete("SYS", user, tools)
        val rawBody = server.takeRequest().body.readUtf8()
        assertFalse("Payload must not contain x-mcp-header: $rawBody", rawBody.contains("x-mcp-header"))
        assertFalse("Payload must not contain additionalProperties: $rawBody", rawBody.contains("additionalProperties"))
        assertFalse("Payload must not contain format uri: $rawBody", rawBody.contains("\"uri\""))
        assertFalse("Payload must not contain exclusiveMinimum: $rawBody", rawBody.contains("exclusiveMinimum"))
        assertFalse("Payload must not contain exclusiveMaximum: $rawBody", rawBody.contains("exclusiveMaximum"))

        val decls = Json.parseToJsonElement(rawBody).jsonObject.arr("tools")[0].jsonObject.arr("functionDeclarations")
        assertEquals(3, decls.size)

        val headersProps = decls[0].jsonObject.obj("parameters").obj("properties")
        assertEquals("string", headersProps.obj("headerName").str("type"))
        assertEquals("Header name to inspect", headersProps.obj("headerName").str("description"))

        val fetchParams = decls[1].jsonObject.obj("parameters")
        assertEquals("string", fetchParams.obj("properties").obj("url").str("type"))
        assertEquals("1", fetchParams.obj("properties").obj("url")["minLength"]!!.jsonPrimitive.content)
        assertEquals("5000", fetchParams.obj("properties").obj("max_length")["default"]!!.jsonPrimitive.content)
        assertEquals(listOf("url"), fetchParams.arr("required").map { it.jsonPrimitive.content })

        val ghParams = decls[2].jsonObject.obj("parameters")
        val ghProps = ghParams.obj("properties")
        assertEquals("string", ghProps.obj("owner").str("type"))
        assertEquals("Repository owner", ghProps.obj("owner").str("description"))
        assertEquals("string", ghProps.obj("repo").str("type"))
        assertEquals("Repository name", ghProps.obj("repo").str("description"))
        assertEquals(
            listOf("owner", "repo", "path", "content", "message", "branch"),
            ghParams.arr("required").map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun dropsMalformedPrimitiveValuesOnStructuralSchemaKeys() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        val malformed = """
            {
              "type": "object",
              "properties": {
                "arr": {
                  "type": "array",
                  "items": false,
                  "description": "Array with malformed boolean items"
                },
                "obj": {
                  "type": "object",
                  "properties": true,
                  "required": "not_an_array",
                  "anyOf": false,
                  "enum": 42,
                  "propertyOrdering": "bad",
                  "description": "Object with malformed structural primitives"
                }
              }
            }
        """.trimIndent()

        model().complete("SYS", user, listOf(ToolSpec("mcp_bad__malformed", "Malformed", malformed)))
        val params = Json.parseToJsonElement(server.takeRequest().body.readUtf8())
            .jsonObject.arr("tools")[0].jsonObject.arr("functionDeclarations")[0].jsonObject.obj("parameters")
        val props = params.obj("properties")

        val arr = props.obj("arr")
        assertEquals("array", arr.str("type"))
        assertEquals("string", arr.obj("items").str("type"))
        assertEquals("Array with malformed boolean items", arr.str("description"))

        val obj = props.obj("obj")
        assertEquals("object", obj.str("type"))
        assertFalse(obj.containsKey("properties"))
        assertFalse(obj.containsKey("required"))
        assertFalse(obj.containsKey("anyOf"))
        assertFalse(obj.containsKey("enum"))
        assertFalse(obj.containsKey("propertyOrdering"))
        assertEquals("Object with malformed structural primitives", obj.str("description"))
    }
}
