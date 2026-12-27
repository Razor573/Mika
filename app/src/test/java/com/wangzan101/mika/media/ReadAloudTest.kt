package com.wangzan101.mika.media

import com.wangzan101.mika.core.model.TtsRequest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudTest {
    @Test fun longStreamingReplyKeepsShortParagraphsAndCompleteListItemsTogether() = runTest {
        val intro = "句".repeat(24) + "。\n\n"
        val firstItems = "- ${"甲".repeat(30)}\n- ${"乙".repeat(16)}\n"
        val remainingItems = "- ${"丙".repeat(16)}\n- ${"丁".repeat(16)}\n\n"
        val closing = "${"尾".repeat(18)}？"

        val requests = streamingRequests(intro + firstItems + remainingItems + closing)

        assertEquals(listOf(intro + firstItems, remainingItems + closing).map { TtsRequest(it, "alloy", 1f, "wav") }, requests)
    }

    @Test fun splittingPreservesWholeGraphemes() = runTest {
        val beforeEmoji = "甲".repeat(75) + "aa"
        val first = beforeEmoji + "👩‍💻"
        val text = first + "乙".repeat(77)

        val requests = streamingRequests(text)

        assertEquals(first, requests.first().text)
        assertEquals(text, requests.joinToString("") { it.text })
    }

    /** 不限字数:再长的回答也整条读完,每段都在单次请求的长度以内(分段不看模型能不能流式)。 */
    @Test fun longReplyIsReadInFullInSegments() = runTest {
        val text = ("这是一句很普通的话，用来凑长度。".repeat(4) + "\n\n").repeat(60) + "Plain English sentences follow here. ".repeat(80)
        val requests = streamingRequests(text)
        assertTrue(text.length > 4000)
        assertTrue(requests.size > 10)
        assertEquals(text.replace(Regex("\\s+"), ""), requests.joinToString("") { it.text }.replace(Regex("\\s+"), ""))
        assertTrue(requests.all { it.text.length <= 228 })
    }

    @Test fun longLatinReplySplitsBetweenWords() = runTest {
        val text = "ordinary words ".repeat(28)
        val requests = streamingRequests(text)

        assertEquals(text, requests.joinToString("") { it.text })
        assertEquals(true, requests.dropLast(1).all { it.text.endsWith(" ") })
        assertEquals(true, requests.all { it.text.trim().length <= 228 })
    }

    @Test fun whitespaceBetweenParagraphsNeverBecomesARequest() = runTest {
        val text = "首段。\n\n" + " ".repeat(400) + "末段。"

        assertEquals(listOf("首段。", "末段。"), streamingRequests(text).map { it.text.trim() })
    }

    /** 朗读([readAloud])交给播放器的分段请求。 */
    private fun streamingRequests(text: String): List<TtsRequest> = speechRequests(text, "alloy", 1f)
}
