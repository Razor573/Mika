package com.wangzan101.mika.core.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationSafetyGatesTest {
    private val gates = DictationSafetyGates()

    @Test
    fun acceptsCleanPunctuatedOutput() {
        val raw = "send 50 dollars to Baku office tomorrow at 10:30"
        val candidate = "Send 50 dollars to the Baku office tomorrow at 10:30."
        val verdict = gates.evaluate(raw, candidate, dictionaryTerms = listOf("Baku"))

        assertTrue(verdict.accepted)
        assertEquals(candidate, verdict.text)
        assertNull(verdict.rejectionReason)
        assertNull(verdict.gateName)
    }

    @Test
    fun rejectsEmptyOutput() {
        val raw = "hello world"
        val verdict = gates.evaluate(raw, "   ")

        assertFalse(verdict.accepted)
        assertEquals(raw, verdict.text)
        assertEquals("empty_output", verdict.rejectionReason)
        assertEquals("empty_output", verdict.gateName)
    }

    @Test
    fun unspacedChineseSentencesAreLengthChecked() {
        val raw = "今天下午麻烦你把昨天开会的所有记录整理成一份文档然后发给小王"
        assertEquals("over_truncated", gates.evaluate(raw, "发给小王。").gateName)
        assertEquals("over_expanded", gates.evaluate("你好", raw).gateName)
        assertTrue(gates.evaluate(raw, "$raw。").accepted)
    }

    @Test
    fun rejectsOverExpandedOutput() {
        val raw = "buy milk"
        val candidate = "Sure, here is your cleaned dictation transcript: please remember to buy some fresh organic milk from the grocery store today."
        val verdict = gates.evaluate(raw, candidate)

        assertFalse(verdict.accepted)
        assertEquals(raw, verdict.text)
        assertEquals("over_expanded", verdict.rejectionReason)
        assertEquals("over_expanded", verdict.gateName)
    }

    @Test
    fun rejectsOverTruncatedWithoutSelfCorrection() {
        val raw = "please schedule a meeting with the design team tomorrow morning at nine"
        val candidate = "Schedule meeting."
        val verdict = gates.evaluate(raw, candidate)

        assertFalse(verdict.accepted)
        assertEquals(raw, verdict.text)
        assertEquals("over_truncated", verdict.rejectionReason)
        assertEquals("over_truncated", verdict.gateName)
    }

    @Test
    fun allowsShortenedOutputWithSelfCorrectionMarker() {
        val raw = "send this email to Alice about the budget no wait scratch that just call Bob"
        val candidate = "Just call Bob."
        val verdict = gates.evaluate(raw, candidate, dictionaryTerms = listOf("Alice", "Bob"))

        assertTrue(verdict.accepted)
        assertEquals(candidate, verdict.text)
        assertNull(verdict.gateName)
    }

    @Test
    fun allowsEnglishAndAzerbaijaniSelfCorrectionExamples() {
        val en = gates.evaluate("4 apples oh no wait 5 apples", "5 apples")
        assertTrue(en.accepted)
        assertEquals("5 apples", en.text)
        assertNull(en.gateName)

        val azRaw = "Ay. Salam, beş alma almaq istərdim. Xeyr, bağışlayın, dörd alma."
        val az = gates.evaluate(azRaw, "Salam, dörd alma.")
        assertTrue(az.accepted)
        assertEquals("Salam, dörd alma.", az.text)
        assertNull(az.gateName)
    }

    @Test
    fun rejectsDroppedOrChangedNumbersWithoutSelfCorrection() {
        val raw = "transfer 125.50 to account 9981"
        val missing = gates.evaluate(raw, "Transfer 125.50 to account.")
        assertFalse(missing.accepted)
        assertEquals("number_mismatch", missing.rejectionReason)
        assertEquals("number_mismatch", missing.gateName)

        val altered = gates.evaluate(raw, "Transfer 125.50 to account 9982.")
        assertFalse(altered.accepted)
        assertEquals("number_mismatch", altered.rejectionReason)
        assertEquals("number_mismatch", altered.gateName)
    }

    @Test
    fun numbersKeepOrderMultiplicityAndFinalCorrection() {
        assertFalse(gates.evaluate("转 125 给 9981", "转 9981 给 125").accepted)
        assertFalse(gates.evaluate("买 2 份送 2 份", "买 2 份送一份").accepted)
        val raw = "book for 3 actually make it 5"
        assertFalse(gates.evaluate(raw, "Book for 3.").accepted)
        assertFalse(gates.evaluate(raw, "Book.").accepted)
        assertTrue(gates.evaluate(raw, "Book for 5.").accepted)
    }

    @Test
    fun correctionPreservesUnrelatedNumbersAndTheirMultiplicity() {
        val raw = "send 5 files to folder 7, actually folder 8"
        assertFalse(gates.evaluate(raw, "Send files to folder 8.").accepted)
        assertFalse(gates.evaluate(raw, "Send 7 files to folder 8.").accepted)
        assertTrue(gates.evaluate(raw, "Send 5 files to folder 8.").accepted)
        assertFalse(gates.evaluate("send 5 files, actually send them tomorrow", "Send them tomorrow.").accepted)
        assertFalse(gates.evaluate("pay 5 for 5 items, actually make it 6", "Pay for 6 items.").accepted)
        assertFalse(gates.evaluate("send 5 files, actually use folder 8", "Use folder 8.").accepted)
        assertTrue(gates.evaluate("book for 3 actually 4 sorry 5", "Book for 5.").accepted)
        assertFalse(gates.evaluate("send 5 files, actually 8 folders", "Send 8 folders.").accepted)
        assertFalse(gates.evaluate("pay 5, actually 5", "Pay 5.").accepted)
        val withTime = "send 5 files to folder 7, actually folder 8 at 10:30"
        assertTrue(gates.evaluate(withTime, "Send 5 files to folder 8 at 10:30.").accepted)
        assertEquals(withTime, gates.evaluate(withTime, "Send 5 files to folder 8.").text)
    }

    @Test
    fun allowsDroppedNumberOnSelfCorrectionButRejectsFabricatedNumber() {
        val raw = "book the table for 3 actually make it 5"
        val ok = gates.evaluate(raw, "Book the table for 5.")
        assertTrue(ok.accepted)
        assertNull(ok.gateName)

        val fabricated = gates.evaluate(raw, "Book the table for 7.")
        assertFalse(fabricated.accepted)
        assertEquals("number_fabricated", fabricated.rejectionReason)
        assertEquals("number_fabricated", fabricated.gateName)
    }

    @Test
    fun rejectsDroppedDictionaryTermOutsideSelfCorrectionPrefix() {
        val raw = "please deploy Mika on SherpaOnnx today"
        val verdict = gates.evaluate(
            raw = raw,
            candidate = "Please deploy Mika on the local engine today.",
            dictionaryTerms = listOf("Mika", "SherpaOnnx"),
        )

        assertFalse(verdict.accepted)
        assertEquals("dictionary_term_dropped", verdict.rejectionReason)
        assertEquals("dictionary_term_dropped", verdict.gateName)
        assertEquals(raw, verdict.text)
    }

    @Test
    fun preservesSingleChineseNegation() {
        assertEquals("negation_flipped", gates.evaluate("不发给小王", "发给小王。").gateName)
        assertEquals("negation_flipped", gates.evaluate("发给小王", "不发给小王。").gateName)
        assertTrue(gates.evaluate("不发给小王", "不发给小王。").accepted)
    }

    @Test
    fun rejectsNegationFlipAcrossLanguages() {
        // English
        val en = gates.evaluate("do not send the invoice", "Send the invoice.")
        assertFalse(en.accepted)
        assertEquals("negation_flipped", en.rejectionReason)
        assertEquals("negation_flipped", en.gateName)

        // Russian
        val ru = gates.evaluate("не отправляй это сообщение", "Отправляй это сообщение.")
        assertFalse(ru.accepted)
        assertEquals("negation_flipped", ru.rejectionReason)
        assertEquals("negation_flipped", ru.gateName)

        // Spanish
        val es = gates.evaluate("nunca cierres esta ventana", "Cierres esta ventana.")
        assertFalse(es.accepted)
        assertEquals("negation_flipped", es.rejectionReason)
        assertEquals("negation_flipped", es.gateName)

        // Azerbaijani
        val az = gates.evaluate("bu faylı silmək olmaz", "Bu faylı silmək olar.")
        assertFalse(az.accepted)
        assertEquals("negation_flipped", az.rejectionReason)
        assertEquals("negation_flipped", az.gateName)
    }

    @Test
    fun rejectsNegationFlipInLanguagesWithoutWordSpaces() {
        // 粤语、泰语都在语言选择器里;中文单独的「不」也要认
        val yue = gates.evaluate("唔好送俾阿明", "送俾阿明")
        assertFalse(yue.accepted)
        assertEquals("negation_flipped", yue.rejectionReason)
        assertEquals("唔好送俾阿明", yue.text)

        val th = gates.evaluate("อย่าส่งข้อความนี้", "ส่งข้อความนี้")
        assertFalse(th.accepted)
        assertEquals("negation_flipped", th.rejectionReason)

        val zh = gates.evaluate("我今天不去了", "我今天去了")
        assertFalse(zh.accepted)
        assertEquals("negation_flipped", zh.rejectionReason)

        // 否定还留着的清理输出照常采用
        val kept = gates.evaluate("我今天不去了", "我今天不去了。")
        assertTrue(kept.accepted)
    }

    @Test
    fun judgesTruncationAndExpansionOfUnspacedScriptsByCharacter() {
        // 一句中文没有空格,按空格数词时整句只算一个词:删成半截不判截断,凭空扩写不判扩写
        val long = "请帮我把这份二十页的报告整理成会议纪要明天发给张伟"
        val truncated = gates.evaluate(long, "发给张伟")
        assertFalse(truncated.accepted)
        assertEquals("over_truncated", truncated.rejectionReason)
        assertEquals(long, truncated.text)

        val expanded = gates.evaluate("买牛奶", "好的这是你整理后的听写内容请记得今天去超市买一些新鲜有机牛奶")
        assertFalse(expanded.accepted)
        assertEquals("over_expanded", expanded.rejectionReason)

        // 只补了个标点的照常采用
        val punctuated = gates.evaluate(long, "$long。")
        assertTrue(punctuated.accepted)
    }

    @Test
    fun checksEachNegationEvenWhenAnotherOneSurvives() {
        val raw = "不要取消，通知小李"
        val changed = "不要取消，不通知小李。"
        assertEquals("negation_flipped", gates.evaluate(raw, changed).gateName)
        assertEquals("negation_flipped", gates.evaluate(changed, raw).gateName)
        assertEquals("negation_flipped", gates.evaluate("我不是不去", "我不是去").gateName)
        assertEquals("negation_flipped", gates.evaluate("别发消息，没收到", "别发消息，收到").gateName)
        assertEquals("negation_flipped", gates.evaluate("唔好送，冇时间", "唔好送，有时间").gateName)
    }

    @Test
    fun detectsMovedNegationWhileAllowingPunctuation() {
        val raw = "不发给小王发给小李"
        val moved = gates.evaluate(raw, "发给小王，不发给小李。")
        assertEquals("negation_flipped", moved.gateName)
        assertEquals(raw, moved.text)
        assertFalse(gates.evaluate("不要发给小王，发给小李", "发给小王，不要发给小李").accepted)
        assertTrue(gates.evaluate("嗯，今天不去", "今天不去。").accepted)
        assertTrue(gates.evaluate(raw, "不发给小王，发给小李。").accepted)
        assertTrue(gates.evaluate("我没时间不去了", "我没时间，不去了。").accepted)
        assertTrue(gates.evaluate("don't send it", "Do not send it.").accepted)
    }

    @Test
    fun detectsNegationsAtEitherEndOfUnspacedText() {
        for ((raw, flipped) in listOf(
            "我沒去" to "我去",
            "冇時間" to "有時間",
            "今日は行かない" to "今日は行く",
            "오늘은 안 가" to "오늘은 가",
            "ไม่ไป" to "ไป",
            "ห้ามส่ง" to "ส่ง",
        )) {
            assertEquals(raw, "negation_flipped", gates.evaluate(raw, flipped).gateName)
            assertEquals(raw, "negation_flipped", gates.evaluate(flipped, raw).gateName)
            assertTrue(raw, gates.evaluate(raw, "$raw!").accepted)
        }
    }

    @Test
    fun countsSupplementaryHanByCodePoint() {
        val long = "𠮷".repeat(10)
        assertEquals("over_truncated", gates.evaluate(long, "𠮷").gateName)
        assertEquals("over_expanded", gates.evaluate("𠮷", long).gateName)
        assertTrue(gates.evaluate("𠮷".repeat(5), "𠮷").accepted)
    }

    @Test
    fun lengthChecksCoverKanaHangulAndThaiAndKeepLatinWordsIntact() {
        for (sentence in listOf("あしたのよてい", "カタカナテスト", "내일회의준비해", "กรอกเอกสาร")) {
            assertEquals(sentence, "over_truncated", gates.evaluate(sentence, sentence.take(1)).gateName)
            assertTrue(gates.evaluate(sentence, "$sentence!").accepted)
        }
        assertTrue(gates.evaluate("用speech-to-text模型", "用 Speech-to-text 模型。").accepted)
        assertTrue(gates.evaluate("看１２３４５６７８９", "看 １２３４５６７８９").accepted)
        assertTrue(gates.evaluate("请整理今天会议的全部记录", "请-整-理-今-天-会-议-的-全-部-记-录").accepted)
    }

    @Test
    fun recognizesMultilingualSelfCorrectionMarkers() {
        // EN
        assertTrue(gates.hasSelfCorrectionMarker("4 apples oh no wait 5 apples"))
        assertTrue(gates.hasSelfCorrectionMarker("meet at 3 no, wait meet at 4"))
        assertTrue(gates.hasSelfCorrectionMarker("actually make it Tuesday"))
        assertTrue(gates.hasSelfCorrectionMarker("I mean Friday"))
        assertTrue(gates.hasSelfCorrectionMarker("sorry, tomorrow"))
        assertTrue(gates.hasSelfCorrectionMarker("scratch that call Bob"))
        assertTrue(gates.hasSelfCorrectionMarker("never mind skip it"))
        assertTrue(gates.hasSelfCorrectionMarker("wait no keep it"))
        // AZ
        assertTrue(gates.hasSelfCorrectionMarker("Ay. Salam, beş alma almaq istərdim. Xeyr, bağışlayın, dörd alma."))
        assertTrue(gates.hasSelfCorrectionMarker("üzr istəyirəm, sabah"))
        assertTrue(gates.hasSelfCorrectionMarker("saat üçdə yox gözlə saat dörddə"))
        assertTrue(gates.hasSelfCorrectionMarker("gözlə beş dəqiqə"))
        assertTrue(gates.hasSelfCorrectionMarker("daha doğrusu Bakıda"))
        assertTrue(gates.hasSelfCorrectionMarker("yəni sabah"))
        assertTrue(gates.hasSelfCorrectionMarker("bağışla səhv dedim"))
        // RU
        assertTrue(gates.hasSelfCorrectionMarker("встретимся в три нет подожди в четыре"))
        assertTrue(gates.hasSelfCorrectionMarker("подожди, пять яблок"))
        assertTrue(gates.hasSelfCorrectionMarker("извини, завтра"))
        assertTrue(gates.hasSelfCorrectionMarker("прости, четыре"))
        assertTrue(gates.hasSelfCorrectionMarker("то есть в понедельник"))
        assertTrue(gates.hasSelfCorrectionMarker("точнее в пять"))
        assertTrue(gates.hasSelfCorrectionMarker("вернее в шесть"))
        assertTrue(gates.hasSelfCorrectionMarker("ой, нет, другой"))
        // ES
        assertTrue(gates.hasSelfCorrectionMarker("no espera cuatro"))
        assertTrue(gates.hasSelfCorrectionMarker("nos vemos a las tres perdón a las cuatro"))
        assertTrue(gates.hasSelfCorrectionMarker("o sea mañana"))
        assertTrue(gates.hasSelfCorrectionMarker("mejor dicho el lunes"))
        // Non-correction
        assertFalse(gates.hasSelfCorrectionMarker("meet at 3 tomorrow"))
    }
}
