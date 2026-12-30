package com.wangzan101.mika.core.model

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GeminiModelTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private fun model(vision: Boolean = false, reasoningEffort: String? = null) = GeminiModel(
        server.url("/").toString().trimEnd('/'), "gk", "gemini-x",
        Capabilities(true, vision, 1000000, false), OkHttpClient(), reasoningEffort = reasoningEffort,
    )
    private val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.Mika))
    private fun ok(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun JsonObject.arr(k: String) = this[k]!!.jsonArray
    private fun JsonObject.obj(k: String) = this[k]!!.jsonObject
    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content
    private fun sentBody() = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    private fun cand(parts: String, finish: String = "STOP") =
        """{"candidates":[{"content":{"role":"model","parts":$parts},"finishReason":"$finish"}]}"""

    @Test fun parsesFunctionCalls() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"},{"functionCall":{"name":"phone_tap","args":{"ref":"a1"}}},{"functionCall":{"name":"phone_tap","args":{}}}]""")))
        val r = model().complete("s", user, emptyList())
        assertEquals(
            listOf(Part.Text("ok"), Part.ToolCall("gemini-0-phone_tap", "phone_tap", """{"ref":"a1"}"""), Part.ToolCall("gemini-1-phone_tap", "phone_tap", "{}")),
            r.parts,
        )
        assertEquals(StopReason.ToolUse, r.stopReason)
        val req = server.takeRequest()
        assertEquals("/v1beta/models/gemini-x:generateContent", req.path)
        assertEquals("gk", req.getHeader("x-goog-api-key"))
    }

    @Test fun baseUrlEndingInV1betaIsNotDoubled() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        GeminiModel(server.url("/google/v1beta/").toString(), "gk", "gemini-x", Capabilities(true, false, 1000000, false), OkHttpClient())
            .complete("s", user, emptyList())
        assertEquals("/google/v1beta/models/gemini-x:generateContent", server.takeRequest().path)
    }

    @Test fun streamingBaseUrlEndingInV1betaIsNotDoubled() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: " + cand("""[{"text":"ok"}]""") + "\n\n"))
        GeminiModel(server.url("/google/v1beta/").toString(), "gk", "gemini-x", Capabilities(true, false, 1000000, false), OkHttpClient())
            .completeStreaming("s", user, emptyList()) {}
        assertEquals("/google/v1beta/models/gemini-x:streamGenerateContent?alt=sse", server.takeRequest().path)
    }

    /** 密钥被拒的回调要带上 HTTP 状态码(接线处据此区分 429 冷却与 401/403 耗尽),并就地换下一把 key 重试。 */
    @Test fun keyRejectionCallbackCarriesStatusAndRotates() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"permission denied"}}"""))
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        val keys = ArrayDeque(listOf("gk-bad", "gk-good"))
        val rejected = mutableListOf<Triple<String, Long?, Int>>()
        val m = GeminiModel(
            server.url("/").toString().trimEnd('/'), "gk-static", "gemini-x",
            Capabilities(true, false, 1000000, false), OkHttpClient(),
            keySupplier = { keys.removeFirstOrNull() },
            keyLedger = { key, retryMs, status -> rejected += Triple(key, retryMs, status) },
        )
        val r = m.complete("s", user, emptyList())
        assertEquals(listOf(Triple("gk-bad", null, 403)), rejected)
        assertEquals("gk-bad", server.takeRequest().getHeader("x-goog-api-key"))
        assertEquals("gk-good", server.takeRequest().getHeader("x-goog-api-key"))
        assertEquals(listOf(Part.Text("ok")), r.parts)
    }

    @Test fun usesIdWhenPresent() = runTest {
        server.enqueue(ok(cand("""[{"functionCall":{"id":"c9","name":"phone_tap","args":{}}}]""")))
        assertEquals(Part.ToolCall("c9", "phone_tap", "{}"), model().complete("s", user, emptyList()).parts[0])
    }

    @Test fun sendsThinkingLevelOnlyWhenChosen() = runTest {
        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        model(reasoningEffort = "medium").complete("s", user, emptyList())
        val cfg = sentBody().obj("generationConfig").obj("thinkingConfig")
        assertEquals("MEDIUM", cfg.str("thinkingLevel"))
        assertEquals("true", cfg["includeThoughts"]!!.jsonPrimitive.content)

        server.enqueue(ok(cand("""[{"text":"ok"}]""")))
        model(reasoningEffort = "none").complete("s", user, emptyList())
        val off = sentBody().obj("generationConfig").obj("thinkingConfig")
        assertEquals("0", off["thinkingBudget"]!!.jsonPrimitive.content)
        assertFalse(off.containsKey("thinkingLevel"))
    }

    @Test fun parsesThoughtParts() = runTest {
        server.enqueue(ok(cand("""[{"text":"想","thought":true},{"text":"好"}]""")))
        val r = model().complete("s", user, emptyList())
        assertEquals(listOf(Part.Thinking("想"), Part.Text("好")), r.parts)
        assertEquals(StopReason.EndTurn, r.stopReason)
        assertFalse(sentBody().toString().contains("thinkingConfig"))
    }

    @Test fun systemAndToolsInRequest() = runTest {
        server.enqueue(ok(cand("""[]""")))
        val schema = """{"${'$'}schema":"x","type":"object","additionalProperties":false,"properties":{"a":{"type":"object","additionalProperties":false,"properties":{"b":{"type":"string","default":"d"}}}}}"""
        model().complete("SYS", user, listOf(ToolSpec("t", "d", schema), ToolSpec("noargs", "d", """{"type":"object","additionalProperties":false}""")))
        val j = sentBody()
        assertEquals("SYS", j.obj("systemInstruction").arr("parts")[0].jsonObject.str("text"))
        val decl = j.arr("tools")[0].jsonObject.arr("functionDeclarations")
        val p = decl[0].jsonObject.obj("parameters")
        assertFalse(p.containsKey("additionalProperties")); assertFalse(p.containsKey("\$schema"))
        val inner = p.obj("properties").obj("a")
        assertFalse(inner.containsKey("additionalProperties"))
        assertEquals("d", inner.obj("properties").obj("b").str("default"))
        assertFalse(decl[1].jsonObject.containsKey("parameters"))
    }

    @Test fun blankSystemOmitted() = runTest {
        server.enqueue(ok(cand("""[]""")))
        model().complete("", user, emptyList())
        assertFalse(sentBody().containsKey("systemInstruction"))
    }

    @Test fun toolResultAsFunctionResponse() = runTest {
        server.enqueue(ok(cand("""[]""")))
        val history = listOf(
            Message(Role.User, listOf(Part.Text("go")), Author.Mika),
            Message(Role.Assistant, listOf(Part.Thinking("t"), Part.Text("a"), Part.ToolCall("gemini-0-phone_tap", "phone_tap", """{"ref":"x"}""")), Author.Mika),
            Message(Role.Tool, listOf(Part.ToolResult("gemini-0-phone_tap", "done", false)), Author.Mika),
            Message(Role.User, listOf(Part.Text("next")), Author.Mika),
        )
        model().complete("s", history, emptyList())
        val c = sentBody().arr("contents")
        assertEquals(listOf("user", "model", "user"), c.map { it.jsonObject.str("role") })
        val mp = c[1].jsonObject.arr("parts")
        assertEquals(2, mp.size)
        val fc = mp[1].jsonObject.obj("functionCall")
        assertEquals("phone_tap", fc.str("name")); assertEquals("x", fc.obj("args").str("ref"))
        val up = c[2].jsonObject.arr("parts")
        val fr = up[0].jsonObject.obj("functionResponse")
        assertEquals("phone_tap", fr.str("name"))
        assertEquals("done", fr.obj("response").str("content"))
        assertFalse(fr.obj("response").containsKey("is_error"))
        assertEquals("next", up[1].jsonObject.str("text"))
    }

    @Test fun errorToolResultFlagged() = runTest {
        server.enqueue(ok(cand("""[]""")))
        val history = listOf(
            Message(Role.Assistant, listOf(Part.ToolCall("c", "phone_tap", "{}")), Author.Mika),
            Message(Role.Tool, listOf(Part.ToolResult("c", "boom", true)), Author.Mika),
        )
        model().complete("s", history, emptyList())
        val fr = sentBody().arr("contents")[1].jsonObject.arr("parts")[0].jsonObject.obj("functionResponse")
        assertEquals("true", fr.obj("response").str("is_error"))
    }

    @Test fun imagesOnlyWhenVision() = runTest {
        val msgs = listOf(Message(Role.User, listOf(Part.Image("B64")), Author.Mika))
        server.enqueue(ok(cand("""[]""")))
        model(vision = true).complete("s", msgs, emptyList())
        val inline = sentBody().arr("contents")[0].jsonObject.arr("parts")[0].jsonObject.obj("inlineData")
        assertEquals("image/png", inline.str("mimeType")); assertEquals("B64", inline.str("data"))
        server.enqueue(ok(cand("""[]""")))
        model(vision = false).complete("s", msgs, emptyList())
        val p = sentBody().arr("contents")[0].jsonObject.arr("parts")[0].jsonObject
        assertEquals("[screenshot omitted: the current model cannot see images]", p.str("text"))
    }

    @Test fun sendsJpegMime() = runTest {
        val msgs = listOf(Message(Role.User, listOf(Part.Image("B64", mime = "image/jpeg")), Author.Mika))
        server.enqueue(ok(cand("""[]""")))
        model(vision = true).complete("s", msgs, emptyList())
        val inline = sentBody().arr("contents")[0].jsonObject.arr("parts")[0].jsonObject.obj("inlineData")
        assertEquals("image/jpeg", inline.str("mimeType"))
    }

    private suspend fun errorOf(status: Int, body: String, vararg headers: Pair<String, String>): ModelError {
        val r = MockResponse().setResponseCode(status).setBody(body)
        headers.forEach { r.setHeader(it.first, it.second) }
        server.enqueue(r)
        try { model().complete("s", user, emptyList()) } catch (e: ModelError) { return e }
        fail("expected error"); throw IllegalStateException()
    }
    private fun err(code: Int, status: String, msg: String) = """{"error":{"code":$code,"status":"$status","message":"$msg"}}"""

    @Test fun mapsErrors() = runTest {
        assertTrue(errorOf(400, err(400, "INVALID_ARGUMENT", "The input token count (2000000) exceeds the maximum number of tokens allowed (1048576).")) is ModelError.ContextTooLong)
        assertTrue(errorOf(400, err(400, "INVALID_ARGUMENT", "bad field")) is ModelError.Server)
        assertTrue(errorOf(401, err(401, "UNAUTHENTICATED", "no")) is ModelError.Auth)
        assertTrue(errorOf(403, err(403, "PERMISSION_DENIED", "no")) is ModelError.Auth)
        val rl = errorOf(429, err(429, "RESOURCE_EXHAUSTED", "slow down"), "Retry-After" to "3")
        assertEquals(3000L, (rl as ModelError.RateLimited).retryAfterMs)
        assertTrue(errorOf(429, err(429, "RESOURCE_EXHAUSTED", "You exceeded your current quota")) is ModelError.RateLimited)
        // 这个模型的免费额度为零:等也没用,认成这个账号用不了这个模型,试调用时接着试下一个
        val zero = errorOf(429, err(429, "RESOURCE_EXHAUSTED", "Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: 0, model: gemini-x"))
        assertTrue(zero is ModelError.ModelNotAvailable)
        assertTrue(errorOf(404, err(404, "NOT_FOUND", "models/x is not found for API version v1beta, or is not supported for generateContent.")) is ModelError.ModelNotFound)
        assertTrue(errorOf(400, err(400, "INVALID_ARGUMENT", "models/x is not found for API version v1beta, or is not supported for generateContent.")) is ModelError.ModelNotFound)
        assertTrue(errorOf(404, err(404, "NOT_FOUND", "Gemini x is no longer available.")) is ModelError.ModelNotAvailable)
        assertEquals("models/x not found", (errorOf(404, err(404, "NOT_FOUND", "models/x not found")) as ModelError.ModelNotFound).detail)
        assertTrue(errorOf(403, err(403, "PERMISSION_DENIED", "Your project does not have access to model x")) is ModelError.ModelNotAvailable)
        // 失效的 Key:400 + API_KEY_INVALID,按鉴权失败处理(坏 Key 才会被耗尽)
        assertTrue(errorOf(400, err(400, "INVALID_ARGUMENT", "API key not valid. Please pass a valid API key.")) is ModelError.Auth)
        assertEquals(503, (errorOf(503, err(503, "UNAVAILABLE", "busy")) as ModelError.Server).status)
    }

    @Test fun onlyGeminiInvalidKeyBodiesCountAsInvalidKeys() {
        val keyed = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT","details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"API_KEY_INVALID"}]}}"""
        assertTrue(ModelHttp.isGeminiInvalidKey(400, keyed))
        assertTrue(ModelHttp.isGeminiInvalidKey(400, """{"error":{"message":"API key not valid."}}"""))
        // 别的 400、别的状态码都不算
        assertFalse(ModelHttp.isGeminiInvalidKey(400, """{"error":{"code":400,"message":"Invalid value at 'contents'","status":"INVALID_ARGUMENT"}}"""))
        assertFalse(ModelHttp.isGeminiInvalidKey(400, "Bad Request"))
        assertFalse(ModelHttp.isGeminiInvalidKey(401, keyed))
        assertFalse(ModelHttp.isGeminiInvalidKey(403, keyed))
    }

    @Test fun usage() = runTest {
        server.enqueue(ok("""{"candidates":[{"content":{"parts":[{"text":"x"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":100,"candidatesTokenCount":5,"cachedContentTokenCount":40}}"""))
        assertEquals(Usage(100, 5, 40), model().complete("s", user, emptyList()).usage)
    }

    @Test fun finishReasons() = runTest {
        server.enqueue(ok(cand("""[{"text":"x"}]""", "MAX_TOKENS")))
        assertEquals(StopReason.MaxTokens, model().complete("s", user, emptyList()).stopReason)
        server.enqueue(ok(cand("""[{"text":"x"}]""", "SAFETY")))
        try { model().complete("s", user, emptyList()); fail() } catch (e: ModelError) { assertTrue(e is ModelError.ContentRefused) }
        server.enqueue(ok("""{"candidates":[{"finishReason":"SAFETY"}]}"""))
        try { model().complete("s", user, emptyList()); fail() } catch (e: ModelError) { assertTrue(e is ModelError.ContentRefused) }
        server.enqueue(ok("""{"promptFeedback":{"blockReason":"SAFETY"}}"""))
        try { model().complete("s", user, emptyList()); fail() } catch (e: ModelError) { assertTrue(e is ModelError.ContentRefused) }
    }

    @Test fun thoughtSignatureRoundTrip() = runTest {
        server.enqueue(ok(cand("""[{"functionCall":{"name":"phone_tap","args":{}},"thoughtSignature":"SIG=="},{"functionCall":{"name":"phone_back","args":{}}}]""")))
        val r = model().complete("s", user, emptyList())
        val calls = r.parts.filterIsInstance<Part.ToolCall>()
        assertEquals("SIG==", calls[0].opaque); assertEquals(null, calls[1].opaque)
        server.takeRequest()
        server.enqueue(ok(cand("""[]""")))
        model().complete("s", user + Message(Role.Assistant, r.parts, Author.Mika), emptyList())
        val mp = sentBody().arr("contents")[1].jsonObject.arr("parts")
        assertEquals("SIG==", mp[0].jsonObject.str("thoughtSignature"))
        assertFalse(mp[1].jsonObject.containsKey("thoughtSignature"))
    }

    // 别的模型产生的调用(没有签名):一轮里第一个调用发跳过校验的占位签名,其余照旧不带
    @Test fun foreignCallGetsSkipSignature() = runTest {
        server.enqueue(ok(cand("""[]""")))
        val foreign = Message(Role.Assistant, listOf(Part.Text("看看"), Part.ToolCall("c1", "phone_tap", "{}"), Part.ToolCall("c2", "phone_back", "{}")), Author.Mika)
        model().complete("s", user + foreign, emptyList())
        val mp = sentBody().arr("contents")[1].jsonObject.arr("parts")
        assertEquals("skip_thought_signature_validator", mp[1].jsonObject.str("thoughtSignature"))
        assertFalse(mp[0].jsonObject.containsKey("thoughtSignature"))
        assertFalse(mp[2].jsonObject.containsKey("thoughtSignature"))
    }

    @Test fun outputTokensIncludeThoughts() = runTest {
        server.enqueue(ok("""{"candidates":[{"content":{"parts":[{"text":"x"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":5,"thoughtsTokenCount":7}}"""))
        // 思考另记一份:不算上下文增长(见 UsageMeter)
        assertEquals(Usage(10, 12, 0, reasoningTokens = 7), model().complete("s", user, emptyList()).usage)
    }

    @Test fun sanitizeKeepsPropertyNamesLikeKeywords() = runTest {
        server.enqueue(ok(cand("""[]""")))
        val schema = """{"type":"object","${'$'}defs":{},"properties":{"additionalProperties":{"type":"string","additionalProperties":false},"${'$'}id":{"type":"string"}}}"""
        model().complete("s", user, listOf(ToolSpec("t", "d", schema)))
        val p = sentBody().arr("tools")[0].jsonObject.arr("functionDeclarations")[0].jsonObject.obj("parameters")
        assertFalse(p.containsKey("\$defs"))
        val props = p.obj("properties")
        assertTrue(props.containsKey("additionalProperties")); assertTrue(props.containsKey("\$id"))
        assertFalse(props.obj("additionalProperties").containsKey("additionalProperties"))
    }

    // 插话打断后:半截回复是只有一段文字的 model 回合(没有 thought);插话和运行时状态并进下一个 user 回合,角色交替
    @Test fun interruptedReplyIsATextOnlyModelTurnBeforeTheSteer() = runTest {
        server.enqueue(ok(cand("""[{"text":"好"}]""")))
        model().complete("s", InterruptedHistory.messages, emptyList())
        val contents = sentBody().arr("contents").map { it.jsonObject }
        assertEquals(listOf("user", "model", "user"), contents.map { it.str("role") })
        val modelParts = contents[1].arr("parts").map { it.jsonObject }
        assertEquals(1, modelParts.size)
        assertEquals(setOf("text"), modelParts[0].keys)
        assertEquals(InterruptedHistory.PARTIAL, modelParts[0].str("text"))
        val texts = contents[2].arr("parts").map { it.jsonObject.str("text") }
        assertEquals(listOf(InterruptedHistory.STEER, InterruptedHistory.RUNTIME), texts)
    }

    @Test fun sanitizesExtendedKeywordsCombinatorsAndMalformedContainers() = runTest {
        server.enqueue(ok(cand("""[]""")))
        val schema = """
            {
              "type": "object",
              "${'$'}schema": "https://json-schema.org/draft/2020-12/schema",
              "definitions": {"A": {"type": "string"}},
              "title": "RootTitle",
              "properties": {
                "nullableText": {"type": ["string", "null"], "default": "fallback", "minLength": 1},
                "nullScalar": {"type": "null"},
                "nullableUnion": {"anyOf": [{"type": "integer"}, {"type": "null"}]},
                "kind": {"const": "page"},
                "countConst": {"const": 42},
                "defaultObj": {"type": "string", "default": {"nestedKey": "v"}},
                "tags": {"type": "array"},
                "emptyObj": {"type": "object", "properties": {}},
                "strWithProps": {"type": "string", "properties": {"ignored": {"type": "string"}}, "required": ["ignored"]},
                "nested": {"oneOf": [{"type": "string"}], "${'$'}comment": "x", "examples": ["a"]}
              },
              "required": ["nullableText", "kind"]
            }
        """.trimIndent()
        model().complete("s", user, listOf(ToolSpec("t", "d", schema)))
        val p = sentBody().arr("tools")[0].jsonObject.arr("functionDeclarations")[0].jsonObject.obj("parameters")
        assertFalse(p.containsKey("\$schema"))
        assertFalse(p.containsKey("definitions"))
        assertEquals("RootTitle", p.str("title"))
        val props = p.obj("properties")
        val nullableText = props.obj("nullableText")
        assertEquals("string", nullableText.str("type"))
        assertEquals("true", nullableText["nullable"]!!.jsonPrimitive.content)
        assertEquals("fallback", nullableText.str("default"))
        assertEquals("1", nullableText["minLength"]!!.jsonPrimitive.content)
        val nullScalar = props.obj("nullScalar")
        assertEquals("string", nullScalar.str("type"))
        assertEquals("true", nullScalar["nullable"]!!.jsonPrimitive.content)
        val nullableUnion = props.obj("nullableUnion")
        assertEquals("integer", nullableUnion.str("type"))
        assertEquals("true", nullableUnion["nullable"]!!.jsonPrimitive.content)
        assertFalse(nullableUnion.containsKey("anyOf"))
        val kind = props.obj("kind")
        assertEquals("string", kind.str("type"))
        assertFalse(kind.containsKey("const"))
        assertEquals("page", kind.arr("enum")[0].jsonPrimitive.content)
        val countConst = props.obj("countConst")
        assertEquals("integer", countConst.str("type"))
        assertFalse(countConst.containsKey("enum"))
        val defaultObj = props.obj("defaultObj")
        assertEquals("v", defaultObj.obj("default").str("nestedKey"))
        val tags = props.obj("tags")
        assertEquals("string", tags.obj("items").str("type"))
        val emptyObj = props.obj("emptyObj")
        assertEquals("object", emptyObj.str("type"))
        assertFalse(emptyObj.containsKey("properties"))
        val strWithProps = props.obj("strWithProps")
        assertFalse(strWithProps.containsKey("properties"))
        assertFalse(strWithProps.containsKey("required"))
        val nested = props.obj("nested")
        assertEquals("string", nested.str("type"))
        assertFalse(nested.containsKey("oneOf"))
        assertFalse(nested.containsKey("\$comment"))
        assertFalse(nested.containsKey("examples"))
    }

    // do_steps 的 steps[].args、read_script 的 args 都是不写 properties 的「任意键值」object;
    // 降成 string 后模型会传字符串,工具按「必须是对象」拒掉
    @Test fun freeFormNestedObjectsStayObjects() = runTest {
        server.enqueue(ok(cand("""[]""")))
        val schema = """
            {
              "type": "object",
              "properties": {
                "steps": {"type": "array", "items": {"type": "object", "properties": {
                  "tool": {"type": "string"},
                  "args": {"type": "object", "description": "arguments for the tool"}
                }, "required": ["tool"]}},
                "choice": {"oneOf": [{"type": "string"}, {"type": "integer"}]},
                "pointer": {"${'$'}ref": "#/${'$'}defs/A"},
                "anything": {"description": "no type"}
              }
            }
        """.trimIndent()
        model().complete("s", user, listOf(ToolSpec("t", "d", schema)))
        val props = sentBody().arr("tools")[0].jsonObject.arr("functionDeclarations")[0].jsonObject
            .obj("parameters").obj("properties")
        val args = props.obj("steps").obj("items").obj("properties").obj("args")
        assertEquals("object", args.str("type"))
        assertEquals("arguments for the tool", args.str("description"))
        val choice = props.obj("choice")
        assertFalse(choice.containsKey("oneOf"))
        assertEquals(listOf("string", "integer"), choice.arr("anyOf").map { it.jsonObject.str("type") })
        assertEquals("string", props.obj("pointer").str("type"))
        assertFalse(props.obj("anything").containsKey("type"))
    }

    @Test fun stripsUnsupportedExtensionKeysAndFormatsWithStrictAllowlist() = runTest {
        server.enqueue(ok(cand("""[]""")))
        val schema = """
            {
              "type": "object",
              "title": "StrictCheck",
              "description": "Root desc",
              "additionalProperties": false,
              "x-root-custom": true,
              "multipleOf": 2,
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
              "${'$'}defs": {
                "Limit": {
                  "type": "integer",
                  "exclusiveMinimum": 0,
                  "exclusiveMaximum": 100,
                  "multipleOf": 5
                }
              },
              "properties": {
                "x-mcp-header": {
                  "type": "string",
                  "description": "Parameter literally named x-mcp-header must survive",
                  "x-mcp-header": "must-strip-keyword-value"
                },
                "additionalProperties": {
                  "type": "string",
                  "additionalProperties": false,
                  "description": "Literal property named additionalProperties"
                },
                "const": {
                  "type": "integer",
                  "exclusiveMinimum": 0,
                  "description": "Literal property named const"
                },
                "malformedProps": {
                  "type": "object",
                  "properties": "not-an-object",
                  "items": "not-an-object",
                  "required": "not-an-array",
                  "anyOf": "not-an-array",
                  "enum": "not-an-array",
                  "propertyOrdering": "not-an-array",
                  "description": "Structural keys with primitive values must be dropped"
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
                "refDef": {"${'$'}ref": "#/definitions/HeaderMap"},
                "refLimit": {"${'$'}ref": "#/${'$'}defs/Limit"}
              },
              "required": ["uriField", "dateTimeField"]
            }
        """.trimIndent()

        model().complete("SYS", user, listOf(ToolSpec("strict_allowlist", "desc", schema)))
        val rawBody = server.takeRequest().body.readUtf8()
        val params = Json.parseToJsonElement(rawBody).jsonObject.arr("tools")[0].jsonObject.arr("functionDeclarations")[0].jsonObject.obj("parameters")
        val props = params.obj("properties")

        assertFalse(params.containsKey("additionalProperties"))
        assertFalse(params.containsKey("x-root-custom"))
        assertFalse(params.containsKey("multipleOf"))
        assertFalse(params.containsKey("definitions"))
        assertFalse(params.containsKey("\$defs"))
        assertEquals("StrictCheck", params.str("title"))
        assertEquals("Root desc", params.str("description"))
        assertEquals(listOf("uriField", "dateTimeField"), params.arr("required").map { it.jsonPrimitive.content })

        // Literal property names survive while keyword occurrences are stripped
        assertTrue(props.containsKey("x-mcp-header"))
        assertFalse(props.obj("x-mcp-header").containsKey("x-mcp-header"))
        assertEquals("Parameter literally named x-mcp-header must survive", props.obj("x-mcp-header").str("description"))
        assertTrue(props.containsKey("additionalProperties"))
        assertFalse(props.obj("additionalProperties").containsKey("additionalProperties"))
        assertTrue(props.containsKey("const"))
        assertFalse(props.obj("const").containsKey("exclusiveMinimum"))

        // Structural schema keys with primitive values are rejected by PRIMITIVE_SCHEMA_KEYS split
        val malformed = props.obj("malformedProps")
        assertFalse(malformed.containsKey("properties"))
        assertFalse(malformed.containsKey("items"))
        assertFalse(malformed.containsKey("required"))
        assertFalse(malformed.containsKey("anyOf"))
        assertFalse(malformed.containsKey("enum"))
        assertFalse(malformed.containsKey("propertyOrdering"))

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

        // $ref into definitions and $defs resolved and sanitized
        val refDef = props.obj("refDef")
        assertFalse(refDef.containsKey("x-mcp-header"))
        assertFalse(refDef.containsKey("additionalProperties"))
        assertEquals("object", refDef.str("type"))
        val target = refDef.obj("properties").obj("target")
        assertEquals("string", target.str("type"))
        assertFalse(target.containsKey("format"))
        assertFalse(target.containsKey("x-mcp-header"))

        val refLimit = props.obj("refLimit")
        assertEquals("integer", refLimit.str("type"))
        assertFalse(refLimit.containsKey("exclusiveMinimum"))
        assertFalse(refLimit.containsKey("exclusiveMaximum"))
        assertFalse(refLimit.containsKey("multipleOf"))
    }

    @Test fun sanitizesRealisticEverythingFetchAndGitHubMcpSchemas() = runTest {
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
}
