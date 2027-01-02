package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.SubActions
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.ScreenEvent
import com.wangzan101.mika.core.screen.uistate.SystemCommandResult
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.UiTreeNode
import com.wangzan101.mika.core.screen.uistate.UiWindowTree
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneAutomationToolsTest {
    private fun tree() = ScreenSnapshot("p1", "com.example.app", emptyList(), 1080, 2400, windows = listOf(
        UiWindowTree(1, "application", 0, "会话", "com.example.app", true, true, listOf(
            UiTreeNode("List", listOf(0, 100, 999, 900), resourceId = "id/messages", children = listOf(
                UiTreeNode("TextView", listOf(30, 200, 900, 260), ref = "@e2", text = "午餐 350", resourceId = "id/message"),
                UiTreeNode("EditText", listOf(30, 900, 900, 950), ref = "@e3", text = "123456", secret = true),
            )),
        )),
    ))

    @Test fun queryKeepsParentRelationshipAndHidesSecret() {
        val found = PhoneAutomationEngine.find(tree(), PhoneAutomationEngine.Query(text = "午餐"), 20)
        assertEquals(1, found["total"]!!.jsonPrimitive.content.toInt())
        val item = found["matches"]!!.jsonArray.single().jsonObject
        assertEquals("@e2", item["ref"]!!.jsonPrimitive.content)
        assertTrue(item["parents"]!!.jsonArray.isNotEmpty())
        assertEquals(0, PhoneAutomationEngine.find(tree(), PhoneAutomationEngine.Query(text = "123456"), 20)["total"]!!.jsonPrimitive.content.toInt())
    }

    @Test fun queryReturnsClickableAncestorForTextOnlyChild() {
        val screen = ScreenSnapshot("p1", "com.example.app", emptyList(), 1080, 2400, windows = listOf(
            UiWindowTree(1, "application", 0, null, "com.example.app", true, true, listOf(
                UiTreeNode("Row", listOf(0, 100, 999, 200), ref = "@e1", clickable = true, children = listOf(
                    UiTreeNode("TextView", listOf(30, 110, 600, 180), text = "打开群聊"),
                )),
            )),
        ))
        val item = PhoneAutomationEngine.find(screen, PhoneAutomationEngine.Query(text = "打开群聊"), 10)["matches"]!!.jsonArray.single().jsonObject
        assertEquals("@e1", item["actionRef"]!!.jsonPrimitive.content)
    }

    @Test fun resourceIdMatchResolvesNameFromClickableDescendant() {
        // do_each 用 resourceId 命中可点容器(tile/列表项),自身无文字、可见文字在子节点上;name 从后代取(和元素表 labelOf 一致),
        // 供 contentKey 去重;点按另走 ref。标题 + 摘要两个子节点,拼成全名。
        val screen = ScreenSnapshot("p1", "com.example.app", emptyList(), 1080, 2400, windows = listOf(
            UiWindowTree(1, "application", 0, null, "com.example.app", true, true, listOf(
                UiTreeNode("LinearLayout", listOf(0, 100, 999, 200), ref = "@t1", clickable = true, resourceId = "id/tile", children = listOf(
                    UiTreeNode("TextView", listOf(30, 110, 600, 180), text = "WLAN"),
                    UiTreeNode("TextView", listOf(30, 150, 600, 190), text = "已连接"),
                )),
            )),
        ))
        val found = PhoneAutomationEngine.find(screen, PhoneAutomationEngine.Query(resourceId = "id/tile"), 10)
        assertEquals(1, found["total"]!!.jsonPrimitive.content.toInt())
        val item = found["matches"]!!.jsonArray.single().jsonObject
        assertEquals("@t1", item["actionRef"]!!.jsonPrimitive.content)
        assertEquals("WLAN 已连接", item["name"]!!.jsonPrimitive.content)
    }

    @Test fun queryDoesNotEncodeImageEvenWhenRunRecordsFrames() = runTest {
        var screenshots = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot = tree()
            override suspend fun screenshotPng(): ByteArray? { screenshots++; return byteArrayOf(1) }
        }
        val result = toolDispatcher(screen, recordFrames = true).executeRead(Part.ToolCall("q", "phone_query", """{"text":"午餐"}"""))
        assertEquals("true", result.content["ok"]!!.jsonPrimitive.content)
        assertEquals(0, screenshots)
    }

    @Test fun collectMergesOverlapAndStopsAfterTwoPagesWithoutNewText() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        val pages = listOf(listOf("甲", "乙"), listOf("乙", "丙"), listOf("丙", "丁"), listOf("丙", "丁"), listOf("丙", "丁"))
        var reads = 0
        var scrolls = 0
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_scroll") {
                scrolls++
                ToolExecution(buildJsonObject { put("ok", true) })
            } else {
                val names = pages[reads++].mapIndexed { index, name -> buildJsonObject {
                    put("name", name)
                    put("center", buildJsonObject { put("x", 500); put("y", 145 + index * 100) })
                    put("size", JsonArray(listOf(999, 90).map(::JsonPrimitive)))
                } }
                ToolExecution(buildJsonObject {
                    put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p$reads")
                    put("elements", JsonArray(names))
                })
            }
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":10}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content
        assertEquals("no_new_content", result["stoppedBecause"]!!.jsonPrimitive.content)
        assertEquals(5, reads)
        assertEquals(4, scrolls)
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("甲\n乙\n丙\n丁"))
        assertFalse(result["truncated"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test fun collectRetriesAccessibilityScrollAtContentCenter() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        val pages = listOf(listOf("甲", "乙"), listOf("乙", "丙"))
        var reads = 0
        val scrollCalls = mutableListOf<JsonObject>()
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_scroll") {
                val args = Json.parseToJsonElement(call.argsJson).jsonObject
                scrollCalls += args
                if ("x" in args) ToolExecution(buildJsonObject { put("ok", true) })
                else ToolExecution(buildJsonObject {
                    put("ok", false); put("error", "action_failed"); put("recoverable", true)
                })
            } else {
                val names = pages[reads++].mapIndexed { index, name -> buildJsonObject {
                    put("name", name)
                    put("center", buildJsonObject { put("x", 500); put("y", 145 + index * 100) })
                    put("size", JsonArray(listOf(999, 90).map(::JsonPrimitive)))
                } }
                ToolExecution(buildJsonObject {
                    put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p$reads")
                    put("elements", JsonArray(names))
                })
            }
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement(
            """{"direction":"down","pages":2,"fromY":100,"toY":900}"""
        ).jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content

        assertEquals("true", result["ok"]!!.jsonPrimitive.content)
        assertEquals("page_limit", result["stoppedBecause"]!!.jsonPrimitive.content)
        assertEquals(2, result["pagesInspected"]!!.jsonPrimitive.content.toInt())
        assertEquals(1, result["scrolls"]!!.jsonPrimitive.content.toInt())
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("甲\n乙\n丙"))
        assertEquals(2, scrollCalls.size)
        assertFalse("x" in scrollCalls.first())
        assertEquals(500, scrollCalls.last()["x"]!!.jsonPrimitive.content.toInt())
        assertEquals(500, scrollCalls.last()["y"]!!.jsonPrimitive.content.toInt())
    }

    private fun pagedSub(pages: List<List<String>>): SubActions {
        var reads = 0
        return SubActions { call ->
            if (call.name == "phone_scroll") ToolExecution(buildJsonObject { put("ok", true) })
            else {
                val names = pages[minOf(reads++, pages.size - 1)].mapIndexed { index, name -> buildJsonObject {
                    put("name", name)
                    put("center", buildJsonObject { put("x", 500); put("y", 145 + index * 100) })
                    put("size", JsonArray(listOf(999, 90).map(::JsonPrimitive)))
                } }
                ToolExecution(buildJsonObject {
                    put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p$reads")
                    put("elements", JsonArray(names))
                })
            }
        }
    }

    @Test fun collectCountsFixedHeadersOnceForItemLimitsAndTruncation() = runTest {
        suspend fun collect(pages: Int, limit: Int): JsonObject {
            val dispatcher = toolDispatcher(FakeScreen())
            dispatcher.ctx.sub = pagedSub(listOf(
                listOf("固定提示", "第一条", "第二条"),
                listOf("固定提示", "第三条", "第四条"),
                listOf("固定提示", "第五条", "第六条"),
            ))
            val args = Args(PhoneCollect.def, Json.parseToJsonElement(
                """{"direction":"down","pages":$pages,"maxItems":$limit}""").jsonObject)
            return PhoneCollect.execute(args, dispatcher.ctx).content
        }
        val full = collect(3, 6)
        assertEquals(JsonPrimitive(3), full["pagesInspected"])
        assertEquals(JsonPrimitive(6), full["items"])
        assertTrue(full["text"]!!.jsonPrimitive.content.contains("第五条"))
        assertEquals(JsonPrimitive(true), full["truncated"])
        val exact = collect(2, 5)
        assertEquals(JsonPrimitive(5), exact["items"])
        assertEquals(JsonPrimitive(false), exact["truncated"])
        assertEquals(JsonPrimitive("page_limit"), collect(2, 6)["stoppedBecause"])
    }

    @Test fun collectRereadsAPageThatChangedWhileItWasBeingRead() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        fun read(vararg names: String, changed: Boolean = false): ToolExecution {
            val elements = names.mapIndexed { index, name -> buildJsonObject {
                put("name", name)
                put("center", buildJsonObject { put("x", 500); put("y", 145 + index * 100) })
                put("size", JsonArray(listOf(999, 90).map(::JsonPrimitive)))
            } }
            return ToolExecution(buildJsonObject {
                put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p${names.size}$changed")
                put("elements", JsonArray(elements))
                // 读的时候列表还在加载:只读到占位的那一行,界面就变了
                if (changed) put("screenChangedDuringRead", true)
            })
        }
        val results = ArrayDeque(listOf(read("加载中…", changed = true), read("甲", "乙", "丙"), read("甲", "乙", "丙"), read("甲", "乙", "丙")))
        var reads = 0
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_scroll") ToolExecution(buildJsonObject { put("ok", true) })
            else { reads++; results.removeFirst() }
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":10}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content

        val text = result["text"]!!.jsonPrimitive.content
        assertFalse("the loading placeholder read mid-change must not be collected: $text", text.contains("加载中…"))
        assertTrue(text.contains("甲\n乙\n丙"))
        // 第一屏读了两次(变了再读一次),之后两屏各一次
        assertEquals(4, reads)
    }

    @Test fun collectExplainsPageLimitWhenLastPageStillHadNewRows() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.sub = pagedSub(listOf(listOf("甲", "乙"), listOf("乙", "丙")))
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":2,"fromY":100,"toY":900}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content

        assertEquals("page_limit", result["stoppedBecause"]!!.jsonPrimitive.content)
        assertTrue(result["pageLimitNote"]!!.jsonPrimitive.content.contains("pages limit"))
    }

    /** 读到条数上限才停:停下的那一屏刚加进来新行,列表同样多半没到底,#1631 只给页数上限加了说明。 */
    @Test fun collectExplainsItemLimitWhenTheListIsCutByMaxItems() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.sub = pagedSub(listOf(listOf("甲", "乙", "丙", "丁", "戊"), listOf("己")))
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":3,"maxItems":4,"fromY":100,"toY":900}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content

        assertEquals("item_limit", result["stoppedBecause"]!!.jsonPrimitive.content)
        assertEquals(4, result["items"]!!.jsonPrimitive.content.toInt())
        assertTrue(result["itemLimitNote"]!!.jsonPrimitive.content.contains("maxItems limit"))
    }

    @Test fun collectHasNoPageLimitNoteWhenListStoppedChanging() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.sub = pagedSub(listOf(listOf("甲", "乙"), listOf("甲", "乙"), listOf("甲", "乙")))
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":5,"fromY":100,"toY":900}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content

        assertEquals("no_new_content", result["stoppedBecause"]!!.jsonPrimitive.content)
        assertFalse("pageLimitNote" in result)
    }

    @Test fun collectInterleavesOcrOnlyLinesInVisualOrder() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.sub = SubActions {
            val elements = listOf("第一条" to 100, "第三条" to 300).map { (name, y) -> buildJsonObject {
                put("name", name)
                put("center", buildJsonObject { put("x", 500); put("y", y + 25) })
                put("size", JsonArray(listOf(800, 50).map(::JsonPrimitive)))
            } }
            ToolExecution(buildJsonObject {
                put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p1")
                put("elements", JsonArray(elements))
                put("visibleText", JsonArray(listOf(buildJsonObject {
                    put("text", "第二条")
                    put("bounds", JsonArray(listOf(100, 200, 900, 250).map(::JsonPrimitive)))
                })))
            })
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":1}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("第一条\n第二条\n第三条"))
    }

    @Test fun collectUsesOcrWhenAccessibilityTextIsUnreadable() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.sub = SubActions {
            ToolExecution(buildJsonObject {
                put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p1")
                put("readable", false); put("imageReason", "empty_elements")
                put("elements", JsonArray(emptyList()))
                put("visibleText", JsonArray(listOf(buildJsonObject {
                    put("text", "群聊消息正文")
                    put("bounds", JsonArray(listOf(100, 200, 900, 250).map(::JsonPrimitive)))
                })))
            })
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":1}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content
        assertEquals("true", result["ok"]!!.jsonPrimitive.content)
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("群聊消息正文"))
    }

    @Test fun collectFallsBackToElementsWhenTreeHasNoText() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.sub = SubActions {
            // 骨架 tree:只有 role/ref/children,没有 text/bounds(和 UiTreeJson 骨架一致)
            val tree = JsonArray(listOf(buildJsonObject {
                put("id", 1); put("type", "application"); put("layer", 0)
                put("nodes", JsonArray(listOf(buildJsonObject {
                    put("role", "RecyclerView"); put("scrollable", true)
                    put("children", JsonArray(listOf(
                        buildJsonObject { put("role", "TextView"); put("ref", "@e1") },
                        buildJsonObject { put("role", "TextView"); put("ref", "@e2") },
                    )))
                })))
            }))
            val elements = listOf("第一条" to 100, "第二条" to 200).map { (name, y) -> buildJsonObject {
                put("name", name)
                put("center", buildJsonObject { put("x", 500); put("y", y + 25) })
                put("size", JsonArray(listOf(800, 50).map(::JsonPrimitive)))
            } }
            ToolExecution(buildJsonObject {
                put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p1")
                put("tree", tree); put("elements", JsonArray(elements))
            })
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":1}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("第一条\n第二条"))
    }

    @Test fun runResolvesTargetsAgainAndStopsOnAmbiguity() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        val calls = mutableListOf<String>()
        dispatcher.ctx.sub = SubActions { call ->
            calls += call.name
            when (call.name) {
                "phone_query" -> {
                    val target = Json.parseToJsonElement(call.argsJson).jsonObject["text"]!!.jsonPrimitive.content
                    ToolExecution(buildJsonObject {
                        put("ok", true); put("snapshotId", "p${calls.size}")
                        put("matches", JsonArray((if (target == "重复") listOf("@e1", "@e2") else listOf("@e1")).map { ref ->
                            buildJsonObject { put("ref", ref); put("name", target); put("clickable", true) }
                        }))
                    })
                }
                "phone_list_elements" -> ToolExecution(buildJsonObject { put("ok", true); put("snapshotId", "p-final") })
                else -> ToolExecution(buildJsonObject { put("ok", true) })
            }
        }
        val json = """{"commands":[{"op":"tap","targetText":"搜索"},{"op":"tap","targetText":"结果"},{"op":"tap","targetText":"重复"}]}"""
        val result = PhoneRun.execute(Args(PhoneRun.def, Json.parseToJsonElement(json).jsonObject), dispatcher.ctx).content
        assertEquals("phone_run_stopped", result["error"]!!.jsonPrimitive.content)
        assertEquals("ambiguous_target", result["reason"]!!.jsonPrimitive.content)
        assertEquals(2, result["completed"]!!.jsonPrimitive.content.toInt())
        assertEquals(2, calls.count { it == "phone_tap" })
        assertEquals(3, calls.count { it == "phone_query" })
    }

    /** 同名的两个输入框:先前打字成功过的 resourceId 只对上一个 → 打到那个;没打过字照旧 ambiguous_target。 */
    @Test fun runTypesIntoTheFieldTypedBeforeWhenNamesCollide() = runTest {
        fun dispatcherWith(typed: Set<String>, typedInto: MutableList<String>) = toolDispatcher(FakeScreen()).also { d ->
            d.ctx.typedResourceIds += typed.map { "mail" to it }
            d.ctx.sub = SubActions { call ->
                when (call.name) {
                    "phone_query" -> ToolExecution(buildJsonObject {
                        put("ok", true); put("snapshotId", "p1"); put("currentApp", "mail")
                        put("matches", JsonArray(listOf("@e1" to "id/search_edit", "@e2" to "id/search_placeholder").map { (ref, id) ->
                            buildJsonObject { put("ref", ref); put("name", "搜索邮件"); put("editable", true); put("resourceId", id) }
                        }))
                    })
                    "phone_type_text" -> {
                        typedInto += Json.parseToJsonElement(call.argsJson).jsonObject["ref"]!!.jsonPrimitive.content
                        ToolExecution(buildJsonObject { put("ok", true) })
                    }
                    else -> ToolExecution(buildJsonObject { put("ok", true); put("snapshotId", "p-final") })
                }
            }
        }
        val json = Json.parseToJsonElement("""{"commands":[{"op":"type","targetText":"搜索邮件","text":"发票"}]}""").jsonObject
        val typedInto = mutableListOf<String>()
        val picked = PhoneRun.execute(Args(PhoneRun.def, json), dispatcherWith(setOf("id/search_edit"), typedInto).ctx).content
        assertEquals("true", picked["ok"]!!.jsonPrimitive.content)
        assertEquals(listOf("@e1"), typedInto)
        assertEquals(1, picked["typedFieldPick"]!!.jsonPrimitive.content.toInt())
        val untouched = mutableListOf<String>()
        val ambiguous = PhoneRun.execute(Args(PhoneRun.def, json), dispatcherWith(emptySet(), untouched).ctx).content
        assertEquals("ambiguous_target", ambiguous["reason"]!!.jsonPrimitive.content)
        assertTrue(untouched.isEmpty())
    }

    @Test fun typedHistoryCannotChooseBetweenDifferentNamesOrApps() = runTest {
        suspend fun attempt(selector: String, names: List<String>, app: String = "mail") {
            val d = toolDispatcher(FakeScreen())
            d.ctx.typedResourceIds += "mail" to "id/old"
            val calls = mutableListOf<String>()
            d.ctx.sub = SubActions { call ->
                calls += call.name
                ToolExecution(buildJsonObject {
                    put("ok", true); put("snapshotId", "p1"); put("currentApp", app)
                    put("matches", JsonArray(names.mapIndexed { index, name ->
                        buildJsonObject {
                            put("ref", "@e$index"); put("name", name); put("editable", true)
                            put("resourceId", if (index == 0) "id/old" else "id/new")
                        }
                    }))
                })
            }
            val json = Json.parseToJsonElement("""{"commands":[{"op":"clear",$selector}]}""").jsonObject
            val result = PhoneRun.execute(Args(PhoneRun.def, json), d.ctx).content
            assertTrue("phone_clear_text" !in calls)
            assertEquals("ambiguous_target", result["reason"]?.jsonPrimitive?.content)
        }
        attempt(""""targetText":"地址"""", listOf("旧地址", "新地址"))
        attempt(""""role":"EditText"""", listOf("旧地址", "新地址"))
        attempt(""""targetText":"地址"""", listOf("地址", "地址"), "contacts")
    }

    @Test fun runTapsDirectRefWithoutQuery() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        val calls = mutableListOf<String>()
        dispatcher.ctx.sub = SubActions { call ->
            calls += call.name
            ToolExecution(buildJsonObject { put("ok", true) })
        }
        val json = """{"commands":[{"op":"tap","ref":"@e1","snapshotId":"p1"}]}"""
        val result = PhoneRun.execute(Args(PhoneRun.def, Json.parseToJsonElement(json).jsonObject), dispatcher.ctx).content
        assertEquals("true", result["ok"]!!.jsonPrimitive.content)
        assertEquals(0, calls.count { it == "phone_query" })  // 直接给 ref,不按字重找
        assertEquals(1, calls.count { it == "phone_tap" })
    }

    @Test fun observeCollectsBoundedQueryValuesBeforeReturningToList() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        val calls = mutableListOf<String>()
        dispatcher.ctx.sub = SubActions { call ->
            calls += call.name
            if (call.name == "phone_query") {
                assertEquals("id/price", Json.parseToJsonElement(call.argsJson).jsonObject["resourceId"]!!.jsonPrimitive.content)
                ToolExecution(buildJsonObject {
                    put("ok", true)
                    put("matches", JsonArray(listOf("€10", "x".repeat(120), "€30", "extra").map { value ->
                        buildJsonObject { put("name", value); put("ref", "@internal") }
                    }))
                })
            } else ToolExecution(buildJsonObject { put("ok", true) })
        }
        val json = """{"commands":[{"op":"observe","resourceId":"id/price"},{"op":"back"}]}"""
        val result = PhoneRun.execute(Args(PhoneRun.def, Json.parseToJsonElement(json).jsonObject), dispatcher.ctx).content
        val row = result.getValue("steps").jsonArray.first().jsonObject
        assertEquals(listOf("phone_query", "phone_back", "phone_list_elements"), calls)
        assertEquals(listOf("€10", "x".repeat(96), "€30"), row.getValue("values").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(JsonPrimitive(true), row["truncated"])
        assertFalse(result.toString().contains("@internal"))
    }

    @Test fun interruptedBatchDoesNotSkipAheadOrLoseItemData() = runTest {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = tree()
        }
        val dispatcher = toolDispatcher(screen)
        var calls = 0
        dispatcher.ctx.sub = SubActions { call ->
            assertEquals("phone_run", call.name)
            calls++
            ToolExecution(Json.parseToJsonElement("""{"ok":false,"reason":"app_switched","steps":[
                {"n":1,"op":"observe","ok":true,"values":["lunch"],"extra":"secret"},
                {"n":2,"op":"tap","ok":false}]}""").jsonObject)
        }
        val json = """{"item":{"role":"TextView"},"on_error":"skip","body":[{"op":"observe","role":"TextView"}]}"""
        val result = DoEach.execute(Args(DoEach.def, Json.parseToJsonElement(json).jsonObject), dispatcher.ctx).content
        assertEquals(1, calls)
        assertEquals(JsonPrimitive("app_switched"), result["reason"])
        assertEquals("lunch", result.getValue("perItem").jsonArray.single().jsonObject.getValue("observations")
            .jsonArray.single().jsonObject.getValue("values").jsonArray.single().jsonPrimitive.content)
        assertFalse(result.toString().contains("secret"))
    }

    @Test fun interruptedScrollEndsTheLoopBeforeItReadsAnotherScreen() = runTest {
        var stopped = false
        val dispatcher = toolDispatcher(object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot {
                assertFalse(stopped)
                return tree()
            }
        })
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_scroll") {
                stopped = true
                ToolExecution(buildJsonObject { put("ok", false); put("error", "steered") })
            } else ToolExecution(buildJsonObject { put("ok", true) })
        }
        val json = """{"item":{"role":"TextView"},"on_error":"skip","body":[{"op":"observe"}]}"""
        val result = DoEach.execute(Args(DoEach.def, Json.parseToJsonElement(json).jsonObject), dispatcher.ctx).content
        assertEquals(JsonPrimitive(false), result["ok"])
        assertEquals(JsonPrimitive("steered"), result["reason"])
    }

    @Test fun doEachResolvesItemToDirectRef() = runTest {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot =
                ScreenSnapshot("p1", "com.example.app", emptyList(), 1080, 2400, windows = listOf(
                    UiWindowTree(1, "application", 0, null, "com.example.app", true, true, listOf(
                        UiTreeNode("LinearLayout", listOf(0, 100, 999, 200), ref = "@t1", clickable = true, resourceId = "id/tile", children = listOf(
                            UiTreeNode("TextView", listOf(30, 110, 600, 180), text = "WLAN"),
                        )),
                        UiTreeNode("LinearLayout", listOf(0, 210, 999, 310), ref = "@t2", clickable = true, resourceId = "id/tile", children = listOf(
                            UiTreeNode("TextView", listOf(30, 220, 600, 290), text = "蓝牙"),
                        )),
                    )),
                ))
        }
        val dispatcher = toolDispatcher(screen)
        val runCalls = mutableListOf<String>()
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_run") runCalls += call.argsJson
            ToolExecution(buildJsonObject { put("ok", true) })
        }
        val json = """{"item":{"resourceId":"id/tile"},"body":[{"op":"tap","targetText":"@item"},{"op":"observe"},{"op":"back"}]}"""
        val result = DoEach.execute(Args(DoEach.def, Json.parseToJsonElement(json).jsonObject), dispatcher.ctx).content
        assertEquals("true", result["ok"]!!.jsonPrimitive.content)
        assertEquals(2, result["done"]!!.jsonPrimitive.content.toInt())
        // @item 换成 ref 直点(带 snapshotId),不靠名字回找
        assertEquals(listOf("@t1", "@t2"), runCalls.map { args ->
            Json.parseToJsonElement(args).jsonObject["commands"]!!.jsonArray[0].jsonObject["ref"]!!.jsonPrimitive.content
        })
    }

    @Test fun runHidesNestedTypedTextInRecord() {
        val redacted = Redactor.args(Verb.PhoneRun, """{"commands":[{"op":"type","text":"秘密"},{"op":"tap","targetText":"发送"}]}""", true)
        assertFalse(redacted.contains("秘密"))
        assertTrue(redacted.contains("发送"))
    }

    @Test fun findScrollsUntilContentContainsTarget() = runTest {
        var page = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot {
                val row = UiTreeNode("TextView", listOf(20, 200, 900, 300), ref = "@e1", text = if (page >= 2) "目标" else "第$page 页")
                val list = UiTreeNode("List", listOf(0, 100, 999, 900), children = listOf(row))
                return tree().copy(windows = listOf(UiWindowTree(1, "application", 0, null, "com.example.app", true, true, listOf(list))))
            }
        }
        val dispatcher = toolDispatcher(screen)
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_scroll") page++
            ToolExecution(buildJsonObject { put("ok", true) })
        }
        val args = Args(PhoneFind.def, Json.parseToJsonElement("""{"text":"目标","direction":"down"}""").jsonObject)
        val result = PhoneFind.execute(args, dispatcher.ctx).content
        assertEquals("true", result["found"]!!.jsonPrimitive.content)
        assertEquals("2", result["scrolls"]!!.jsonPrimitive.content)
        assertEquals("@e1", result["matches"]!!.jsonArray.single().jsonObject["ref"]!!.jsonPrimitive.content)
    }

    @Test fun extractGroupsListRowsAndOmitsSecretValue() = runTest {
        val base = tree()
        val root = base.windows.single().nodes.single()
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot = base.copy(windows = base.windows.map {
                it.copy(nodes = listOf(root.copy(scrollable = true, children = root.children.map { child ->
                    if (child.secret) child.copy(editable = true) else child
                })))
            })
        }
        val dispatcher = toolDispatcher(screen)
        val list = PhoneExtract.execute(Args(PhoneExtract.def, Json.parseToJsonElement("""{"mode":"list"}""").jsonObject), dispatcher.ctx).content
        assertEquals("1", list["count"]!!.jsonPrimitive.content)
        assertTrue(list.toString().contains("午餐 350"))
        assertFalse(list.toString().contains("123456"))
        val form = PhoneExtract.execute(Args(PhoneExtract.def, Json.parseToJsonElement("""{"mode":"form"}""").jsonObject), dispatcher.ctx).content
        assertEquals("true", form["items"]!!.jsonArray.single().jsonObject["secret"]!!.jsonPrimitive.content)
        assertFalse(form.toString().contains("123456"))
    }

    @Test fun waitUsesScreenConditionAndCommandUsesSystemPort() = runTest {
        var condition = ""
        var command = ""
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun waitFor(c: String, value: String?, timeoutMs: Long): Boolean {
                condition = "$c:$value:$timeoutMs"; return true
            }
            override suspend fun systemCommand(c: String): SystemCommandResult {
                command = c; return SystemCommandResult(0, "shell")
            }
        }
        val dispatcher = toolDispatcher(screen)
        val wait = PhoneWait.execute(Args(PhoneWait.def, Json.parseToJsonElement("""{"condition":"appear","value":"完成","timeoutMs":8000}""").jsonObject), dispatcher.ctx)
        assertEquals("true", wait.content["met"]!!.jsonPrimitive.content)
        assertEquals("appear:完成:8000", condition)
        val cmd = PhoneCommand.execute(Args(PhoneCommand.def, Json.parseToJsonElement("""{"command":"pm list packages"}""").jsonObject), dispatcher.ctx)
        assertEquals("pm list packages", command)
        assertTrue(cmd.content["output"]!!.jsonPrimitive.content.contains("shell"))
        assertFalse(Redactor.args(Verb.PhoneCommand, """{"command":"echo private"}""", false).contains("private"))
    }

    @Test fun gestureConvertsTwoFingerPathsToPixels() = runTest {
        var paths: List<List<Pair<Int, Int>>> = emptyList()
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot = tree()
            override suspend fun gesture(p: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult {
                paths = p; return ActionResult.Ok(changed = true)
            }
        }
        val dispatcher = toolDispatcher(screen)
        val args = Args(PhoneGesture.def, Json.parseToJsonElement("""{"paths":[[[400,500],[200,500]],[[600,500],[800,500]]]}""").jsonObject)
        val result = PhoneGesture.execute(args, dispatcher.ctx)
        assertEquals("true", result.content["ok"]!!.jsonPrimitive.content)
        assertEquals(2, paths.size)
        assertTrue(paths[0][0].first < paths[1][0].first)
    }

    @Test fun eventWatchReturnsSeveralNotificationsFromOneSubscription() = runTest {
        var requested = ""
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> {
                requested = "$kind:$packageName:$durationMs:$maxEvents"
                return listOf(ScreenEvent("notification", "com.example.app", "第一条"), ScreenEvent("notification", "com.example.app", "第二条"))
            }
        }
        val dispatcher = toolDispatcher(screen)
        val args = Args(PhoneEventTool.def, Json.parseToJsonElement("""{"kind":"notification","mode":"watch","packageName":"com.example.app","timeoutMs":9000,"maxEvents":5}""").jsonObject)
        val result = PhoneEventTool.execute(args, dispatcher.ctx).content
        assertEquals("notification:com.example.app:9000:5", requested)
        assertEquals("2", result["count"]!!.jsonPrimitive.content)
        assertTrue(result.toString().contains("第二条"))
    }
}
