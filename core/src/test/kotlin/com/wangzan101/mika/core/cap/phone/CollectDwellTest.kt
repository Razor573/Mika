package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.tool.Verb
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * phone_collect 只滚动读列表时,宿主名单里的 App 跳过停留;不在收集、不是滚动、拿不到包名、名单外、限制浏览快慢的 App 都照停。
 */
class CollectDwellTest {
    private val chat = "org.example.chat"
    private val shop = "org.example.shop"
    private val list: (String) -> Boolean = { it == chat }

    @Test fun scrollWhileCollectingInListedAppSkipsDwell() {
        assertTrue(skipsCollectDwell(collecting = true, verb = Verb.Scroll, pkg = chat, skips = list))
    }

    @Test fun everythingElseKeepsDwell() {
        assertFalse("名单外照停", skipsCollectDwell(true, Verb.Scroll, shop, list))
        assertFalse("没在收集照停", skipsCollectDwell(false, Verb.Scroll, chat, list))
        assertFalse("不是滚动照停", skipsCollectDwell(true, Verb.Tap, chat, list))
        assertFalse("拿不到包名照停", skipsCollectDwell(true, Verb.Scroll, null, list))
        assertFalse("默认名单(都不跳)照停", skipsCollectDwell(true, Verb.Scroll, chat, skips = { false }))
        assertFalse("名单内但限制浏览快慢(计屏数)照停", skipsCollectDwell(true, Verb.Scroll, chat, list) { it == chat })
    }
}
