package com.wangzan101.mika.core.cap.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** 文本收集两屏合并:同一条气泡的「已读」/ 时间两屏顺序不同时,内容行对得上就不重复接。 */
class PhoneAutomationEngineMergeTest {
    private fun content(xs: List<String>) = xs.map { it.replace("​", "").trim() }.filter { it.length > 2 && !Regex("""\d{1,2}:\d{2}""").matches(it) }

    // 第一屏:最下面那条「明天下午有位子吗」的「已读」排在时间后面
    private val first = listOf("12/17(三)", "想订两位", "​", "已读", "9:25", "好的帮您保留", "​", "已读", "11:01", "明天下午有位子吗", "​", "已读", "13:51")
    // 第二屏:往下滚了一点,同一条的「已读」被排到了内容前面
    private val second = listOf("好的帮您保留", "​", "已读", "11:01", "已读", "明天下午有位子吗", "​", "13:51", "12/18(四)", "三点可以吗", "​", "16:31")

    @Test fun statusLinesInADifferentOrderDoNotDoubleTheChat() {
        val merged = PhoneAutomationEngine.appendPage(first, second)
        assertEquals(listOf("12/17(三)", "想订两位", "好的帮您保留", "明天下午有位子吗", "12/18(四)", "三点可以吗"), content(merged))
    }

    @Test fun prependIsSymmetric() {
        assertEquals(content(PhoneAutomationEngine.appendPage(first, second)), content(PhoneAutomationEngine.prependPage(second, first)))
    }

    /** 「好的」看着像状态行,但上一屏没有:是新消息,不能丢。 */
    @Test fun aNewShortMessageAfterTheOverlapIsKept() {
        val a = listOf("明天几点开会", "下午三点可以吗", "已读", "16:31")
        val b = listOf("明天几点开会", "下午三点可以吗", "16:31", "已读", "好的", "16:32", "那到时候见")
        assertEquals(a + listOf("好的", "16:32", "那到时候见"), PhoneAutomationEngine.appendPage(a, b))
        val older = listOf("那就这样", "嗯", "明天几点开会", "已读", "下午三点可以吗", "16:31")
        val newer = listOf("明天几点开会", "下午三点可以吗", "已读", "16:31", "再见啦")
        assertEquals(listOf("那就这样", "嗯") + newer, PhoneAutomationEngine.prependPage(newer, older))
    }

    @Test fun exactOverlapAndSingleLineMatchUnchanged() {
        assertEquals(listOf("a1", "b1", "c1", "d1"), PhoneAutomationEngine.appendPage(listOf("a1", "b1", "c1"), listOf("b1", "c1", "d1")))
        val acc = listOf("第一条消息", "已读", "第二条消息", "9:01")
        val page = listOf("第二条消息", "已读", "第三条消息")
        assertEquals("只有 1 行内容相同不算重叠,照旧整段接", acc + page, PhoneAutomationEngine.appendPage(acc, page))
    }

    // 顶端吸附的提示条每屏都排在第一行:不认出来的话,两屏内容行对不上,整屏重复接
    private val banner = "设置标签"
    private val stickyTops = listOf(mapOf(banner to setOf(80), "消息C" to setOf(300)), mapOf(banner to setOf(81), "消息C" to setOf(700)))

    @Test fun stickyBannerScrollingUpDoesNotDoubleTheChat() {
        val newer = listOf(banner, "消息C", "10:01", "消息D", "10:02", "消息E", "10:03")
        val older = listOf(banner, "消息A", "9:01", "消息B", "9:02", "消息C", "10:01", "消息D", "10:02")
        val sticky = PhoneAutomationEngine.stickyLines(stickyTops)
        assertEquals(setOf(banner), sticky)
        val out = PhoneAutomationEngine.keepStickyOnce(PhoneAutomationEngine.prependPage(newer, older, sticky), sticky)
        assertEquals(listOf(banner, "消息A", "9:01", "消息B", "9:02", "消息C", "10:01", "消息D", "10:02", "消息E", "10:03"), out)
    }

    @Test fun stickyBannerScrollingDownDoesNotDoubleTheChat() {
        val first = listOf(banner, "消息A", "9:01", "消息B", "9:02", "消息C", "10:01")
        val second = listOf(banner, "消息B", "9:02", "消息C", "10:01", "消息D", "10:02")
        val out = PhoneAutomationEngine.appendPage(first, second, PhoneAutomationEngine.stickyLines(stickyTops))
        assertEquals(first + listOf("消息D", "10:02"), out)
    }

    /** 每屏都有但高度跟着滚动变(消息)不算;只在部分屏出现不算;只有 1 屏不算。 */
    @Test fun movingOrPartialLinesAreNotSticky() {
        val p1 = mapOf("同一句话" to setOf(300), "顶端条" to setOf(80), "只在一屏" to setOf(500))
        val p2 = mapOf("同一句话" to setOf(620), "顶端条" to setOf(82))
        val p3 = mapOf("同一句话" to setOf(150), "顶端条" to setOf(79), "只在一屏" to setOf(500))
        assertEquals(setOf("顶端条"), PhoneAutomationEngine.stickyLines(listOf(p1, p2, p3)))
        assertEquals(emptySet<String>(), PhoneAutomationEngine.stickyLines(listOf(p1)))
    }

    /** 列表短、滚不动(或撞底):两屏完全一样,重复的时间 / 「已读」/ 同文字消息一行都不能少。 */
    @Test fun unscrolledScreensKeepEveryRepeatedLine() {
        val lines = listOf(banner, "好的收到", "已读", "9:01", "好的收到", "已读", "10:01")
        val tops = mapOf(banner to setOf(80), "好的收到" to setOf(300, 500), "已读" to setOf(340, 540), "9:01" to setOf(350), "10:01" to setOf(550))
        val sticky = PhoneAutomationEngine.stickyLines(listOf(tops, tops, tops))
        assertEquals(emptySet<String>(), sticky)
        assertEquals(lines, PhoneAutomationEngine.keepStickyOnce(PhoneAutomationEngine.appendPage(lines, lines, sticky), sticky))
    }

    /** 同一屏里出现 2 次的文字不算吸附;认出来超过 3 行也不认。 */
    @Test fun repeatedInOneScreenOrTooManyAreNotSticky() {
        val p1 = mapOf("顶端条" to setOf(80), "已读" to setOf(300, 500), "消息" to setOf(400))
        val p2 = mapOf("顶端条" to setOf(81), "已读" to setOf(302, 498), "消息" to setOf(150))
        assertEquals(setOf("顶端条"), PhoneAutomationEngine.stickyLines(listOf(p1, p2)))
        val many = (1..4).associate { "条$it" to setOf(it * 20) }
        assertEquals(emptySet<String>(), PhoneAutomationEngine.stickyLines(listOf(many + ("消息" to setOf(400)), many + ("消息" to setOf(150)))))
    }

    @Test fun sameTextAtTheSameHeightBetweenDifferentRowsIsNotSticky() {
        val p1 = mapOf("置顶" to setOf(50), "Alice" to setOf(100), "收到谢谢" to setOf(200), "9:01" to setOf(300), "底部" to setOf(400))
        val p2 = mapOf("置顶" to setOf(50), "Bob" to setOf(100), "收到谢谢" to setOf(200), "10:02" to setOf(300), "底部" to setOf(400))
        val sticky = PhoneAutomationEngine.stickyLines(listOf(p1, p2))
        assertEquals(setOf("置顶", "底部"), sticky)
        val merged = PhoneAutomationEngine.appendPage(p1.keys.toList(), p2.keys.toList(), sticky)
        assertEquals(2, PhoneAutomationEngine.keepStickyOnce(merged, sticky).count { it == "收到谢谢" })
    }

    /** 不同时间发的同文字消息不是吸附行,输出里照留。 */
    @Test fun repeatedRealMessagesAreKept() {
        val lines = listOf(banner, "好的收到", "9:01", banner, "好的收到", "10:01")
        assertEquals(listOf(banner, "好的收到", "9:01", "好的收到", "10:01"), PhoneAutomationEngine.keepStickyOnce(lines, setOf(banner)))
    }

    // 顶端大标题栏展开把列表往下推:这一屏 = 上一屏少最后一行,画面没往前
    private val contacts = listOf("王小明", "李大华", "张美玲", "陈志强", "林雅婷", "黄俊杰")

    @Test fun aScreenThatIsPartOfWhatWasReadAddsNothing() {
        val pushedDown = contacts.dropLast(1)
        assertEquals(contacts, PhoneAutomationEngine.appendPage(contacts, pushedDown))
        assertEquals(contacts, PhoneAutomationEngine.prependPage(contacts, contacts.drop(1)))
        // 接着真的往前了:照常接上新的
        assertEquals(contacts + "赵子龙", PhoneAutomationEngine.appendPage(PhoneAutomationEngine.appendPage(contacts, pushedDown), contacts.takeLast(3) + "赵子龙"))
    }

    @Test fun shortOrOutOfOrderScreensAreNotTreatedAsStalled() {
        val two = listOf("王小明", "李大华")
        assertEquals("不到 3 行不认", contacts + two, PhoneAutomationEngine.appendPage(contacts, two))
        val reordered = listOf("李大华", "王小明", "张美玲")
        assertEquals("不是连续的一段不认", contacts + reordered, PhoneAutomationEngine.appendPage(contacts, reordered))
    }

    /** 新一屏跟很早以前的某段一样(不在上一屏范围):是新消息,照接。 */
    @Test fun aScreenMatchingAnOldSegmentFarBackIsStillNew() {
        val early = listOf("好的收到", "9:01", "明天见吧", "9:02", "路上小心", "9:03")
        val middle = (1..10).map { "第${it}条消息" }
        val acc = early + middle
        assertEquals(acc + early, PhoneAutomationEngine.appendPage(acc, early))
        val newerFirst = middle + early
        assertEquals(early + newerFirst, PhoneAutomationEngine.prependPage(newerFirst, early))
    }

    /** 只有状态行的 3 行(已读 / 时间)不认。 */
    @Test fun threeStatusLinesAreNotTreatedAsStalled() {
        val acc = contacts.take(3) + listOf("已读", "9:01", "10:01", "王小五")
        val page = listOf("已读", "9:01", "10:01")
        assertEquals(acc + page, PhoneAutomationEngine.appendPage(acc, page))
    }
}
