package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.ToolInfo
import com.wangzan101.mika.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class RouteImportTest {
    private val tap = RouteStep("phone_tap", """{"ref":"@e1"}""",
        Selector("button", "签到", "jd:id/sign", listOf(10, 20, 30, 40), 0, uniqueAtRecord = true),
        Anchors("com.jingdong", listOf("我的")), Anchors("com.jingdong", listOf("签到成功")))

    private val mine = Route(
        id = "r1", template = "去京东签到", slots = 0, packages = listOf("com.jingdong"),
        appVersions = mapOf("com.jingdong" to "12.0"), steps = listOf(tap),
        successes = 7, consecutiveMisses = 1, missStep = 0, disabled = true, lastUsedMs = 123L,
    )

    private val tools = ToolIndex(listOf(object : ToolInfo {
        override val name = "phone_tap"
        override val verb = Verb.Tap
        override val capability = "phone"
        override val batchable = false
        override val routable = true
        override val label = null
    }))

    /** 导出的文字导入回来:路径、App、模板原样;自己的使用记录不带出去,收下时换新编号、名字取标题。 */
    @Test fun exportThenImportRoundtrips() {
        val text = RouteImport.export(mine).encode()
        // 聊天软件转来常带前后的话
        val share = RouteImport.parse("看看这条:\n$text\n好用", tools)
        assertEquals("去京东签到", share.title)
        val local = RouteImport.toLocal(share, "new", nowMs = 9L)
        assertEquals("new", local.id)
        assertEquals("去京东签到", local.title)
        assertEquals(mine.template, local.template)
        assertEquals(mine.packages, local.packages)
        assertEquals(mine.appVersions, local.appVersions)
        assertEquals(mine.steps, local.steps)
        assertEquals(0, local.successes)
        assertEquals(0, local.consecutiveMisses)
        assertNull(local.missStep)
        assertEquals(false, local.disabled)
        assertEquals(9L, local.lastUsedMs)
        assertEquals(RouteFingerprint.of(mine), RouteFingerprint.of(local))
        // 带了名字的再导出,名字跟着走
        assertEquals("京东签到 (2)", RouteImport.parse(RouteImport.export(local.copy(title = "京东签到 (2)")).encode(), tools).title)
    }

    /** 不是路线、版本认不出、内容过不了校验:各自给出原因,不收。 */
    @Test fun brokenContentFailsWithReason() {
        fun kind(text: String) = try {
            RouteImport.parse(text, tools); fail("should not parse: $text"); null
        } catch (e: RouteImportException) {
            e
        }
        val good = RouteImport.export(mine).encode()
        assertEquals(RouteImportException.Kind.NotRoute, kind("hello")!!.kind)
        assertEquals(RouteImportException.Kind.NotRoute, kind("{not json}")!!.kind)
        assertEquals(RouteImportException.Kind.NotRoute, kind("""{"a":1}""")!!.kind)
        assertEquals(RouteImportException.Kind.NotRoute, kind(good.take(good.length / 2) + "}")!!.kind)
        assertEquals(RouteImportException.Kind.NotRoute, kind(good.replace("\"fingerprint\"", "\"fp\""))!!.kind)
        assertEquals(RouteImportException.Kind.Unsupported, kind(good.replace("\"schema\":1", "\"schema\":2"))!!.kind)
        // 内容被改过、指纹没跟着改
        val tampered = kind(good.replace("签到成功", "已签").replace("\"name\":\"签到\"", "\"name\":\"退出\""))!!
        assertEquals(RouteImportException.Kind.Invalid, tampered.kind)
        assertEquals(true, tampered.problems.any { it.startsWith("fingerprint") })
        // 这一版不认识的工具
        val unknown = kind(RouteImport.export(mine.copy(steps = listOf(tap.copy(tool = "no_such")))).encode())!!
        assertEquals(RouteImportException.Kind.Invalid, unknown.kind)
    }

    /** 同模板算重复;另存副本的名字取第一个空着的编号,已带编号的接着编。 */
    @Test fun duplicatesAndCopyNames() {
        val imported = RouteImport.toLocal(RouteImport.parse(RouteImport.export(mine).encode(), tools), "x", 0L)
        assertEquals(listOf(mine), RouteImport.duplicates(imported, listOf(mine, mine.copy(id = "r2", template = "去淘宝签到"))))
        assertEquals("京东签到", RouteImport.copyName("京东签到", setOf("去京东签到")))
        assertEquals("去京东签到 (2)", RouteImport.copyName("去京东签到", setOf("去京东签到")))
        assertEquals("去京东签到 (4)", RouteImport.copyName("去京东签到", setOf("去京东签到", "去京东签到 (2)", "去京东签到 (3)")))
        assertEquals("去京东签到 (3)", RouteImport.copyName("去京东签到 (2)", setOf("去京东签到", "去京东签到 (2)")))
    }

    /** 收下后再学会同一模板(putReplacing):导入时取的名字沿用。 */
    @Test fun relearningKeepsImportedTitle() {
        val relearned = mine.copy(id = "r9", title = null)
        assertEquals("京东签到", replacing(relearned, listOf(mine.copy(title = "京东签到"))).title)
    }
}
