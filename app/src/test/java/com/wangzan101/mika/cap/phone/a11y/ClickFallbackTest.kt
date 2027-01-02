package com.wangzan101.mika.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickFallbackTest {
    private val w = 1080
    private val h = 2400

    @Test fun clipBottomButtonBeforeChoosingTheLargestKeyboardFreeRegion() {
        val button = listOf(50, 2250, 1000, 2800)
        val visible = ClickFallback.onScreen(button, w, h)!!
        assertEquals(listOf(50, 2250, 1000, 2400), visible)
        assertEquals(listOf(50, 2250, 1000, 2340),
            ClickFallback.clearOfKeyboard(listOf(0, 2340, w, h), visible))
        assertNull(ClickFallback.onScreen(listOf(0, h, w, h + 1), w, h))
        assertNull(ClickFallback.onScreen(listOf(-45, 0, -1, 50), w, h))
        assertEquals(listOf(0, 0, w, h), ClickFallback.onScreen(listOf(-4, -3, w + 5, h), w, h))
        assertTrue(ClickFallback.mayBeOutward(" OK ", null))
    }

    @Test fun touchesStayOnThePartTheKeyboardLeavesUncovered() {
        val ime = listOf(0, 1500, 1080, 2400)
        assertTrue(ClickFallback.underKeyboard(ime, 540, 1800))
        assertFalse(ClickFallback.underKeyboard(ime, 540, 1499))
        assertFalse(ClickFallback.underKeyboard(null, 540, 1800))
        val row = listOf(0, 1300, 1080, 1600)
        assertEquals("clipped to the visible strip", listOf(0, 1300, 1080, 1500), ClickFallback.clearOfKeyboard(ime, row))
        assertNull("fully covered", ClickFallback.clearOfKeyboard(ime, listOf(100, 1600, 300, 1700)))
        assertEquals("no keyboard", row, ClickFallback.clearOfKeyboard(null, row))
        assertEquals("beside a floating keyboard", listOf(0, 1000, 400, 1200),
            ClickFallback.clearOfKeyboard(listOf(400, 900, 1000, 1300), listOf(0, 1000, 700, 1200)))
    }

    @Test fun picksSmallestClickableTargetContainingPoint() {
        val card = ClickFallback.Candidate("card", 0, 200, 1080, 600, label = "Repository card")
        val star = ClickFallback.Candidate("star", 900, 240, 1040, 360, label = "Star")
        assertEquals("star", ClickFallback.pickTarget(960, 300, w, h, listOf(card, star)))
    }

    @Test fun rejectsLargeContainerScrollableAndWebView() {
        val fullScreen = ClickFallback.Candidate("root", 0, 0, 1080, 2200, label = "Container")
        val tallPane = ClickFallback.Candidate("tall", 0, 0, 500, 1300, label = "HalfHeight")
        val list = ClickFallback.Candidate("list", 0, 200, 1080, 500, scrollable = true)
        val web = ClickFallback.Candidate("web", 0, 200, 1080, 500, webView = true)
        assertNull(ClickFallback.pickTarget(200, 300, w, h, listOf(fullScreen, tallPane, list, web)))
    }

    @Test fun outwardButtonsAreNotRetriedOnSecondChannel() {
        assertTrue(ClickFallback.mayBeOutward("发送", null))
        assertTrue(ClickFallback.mayBeOutward("立即支付", null))
        assertTrue(ClickFallback.mayBeOutward("删除", null))
        assertTrue(ClickFallback.mayBeOutward("确认", null))
        assertTrue(ClickFallback.mayBeOutward("Submit", null))
        assertTrue(ClickFallback.mayBeOutward(null, "com.app:id/btn_send"))
        assertTrue(ClickFallback.mayBeOutward(null, "com.app:id/confirmButton"))

        assertFalse(ClickFallback.mayBeOutward("搜索", "com.github.android:id/search"))
        assertFalse(ClickFallback.mayBeOutward("Repositories", null))
        assertFalse(ClickFallback.mayBeOutward("设置", "com.app:id/settings_tab"))

        // 可点控件的名字长也照样认:点之前的不可逆判定不看总长,没名字的容器拿的是子节点的字连起来的
        assertTrue(ClickFallback.mayBeOutward("Send message to Alice Johnson", null))
        assertTrue(ClickFallback.mayBeOutward("立即支付 ¥1,299.00 (含运费¥12.00)", null))
        // 不可点的长正文不拦;开关词按包含比,长的不查
        assertFalse(ClickFallback.mayBeOutward("Post-processing runs on every frame before it is shown", null, clickable = false))
        assertFalse(ClickFallback.mayBeOutward("关注我们的公众号,每周推送最新的开源项目和工具教程", null))

        val sendBtn = ClickFallback.Candidate("send", 800, 2100, 1040, 2220, label = "发送")
        assertNull(ClickFallback.pickTarget(900, 2160, w, h, listOf(sendBtn)))
    }

    /** 开关类按钮点第二次会把刚打开的状态关回去(自绘图标在画面上又看不出变化),只能靠名字拦。 */
    @Test fun statefulTogglesAreNotRetriedOnSecondChannel() {
        assertTrue(ClickFallback.mayBeOutward("收藏", null))
        assertTrue(ClickFallback.mayBeOutward("已关注", null))
        assertTrue(ClickFallback.mayBeOutward("点赞(12)", null))
        assertTrue(ClickFallback.mayBeOutward("静音", null))
        assertTrue(ClickFallback.mayBeOutward("接听", null))
        assertTrue(ClickFallback.mayBeOutward("Follow", null))
        assertTrue(ClickFallback.mayBeOutward(null, "com.app:id/btn_follow"))
        assertTrue(ClickFallback.mayBeOutward(null, "com.app:id/likeButton"))

        assertFalse(ClickFallback.mayBeOutward("刷新", "com.app:id/refresh"))
        assertFalse(ClickFallback.mayBeOutward("Repositories", null))
    }

    /** 文字这一道走词库:别的语言的对外动作、确认、开关按钮同样不补点第二条通道。 */
    @Test fun outwardLabelsInOtherLanguagesAreNotRetried() {
        for (label in listOf("送信", "Enviar", "결제하기", "Удалить", "Onayla", "확인", "Permitir", "フォロー中", "좋아요 12", "Me gusta", "關注")) {
            assertTrue(label, ClickFallback.mayBeOutward(label, null))
        }
        for (label in listOf("Ajustes", "設定", "Подробнее", "Ara")) assertFalse(label, ClickFallback.mayBeOutward(label, null))
    }
}
