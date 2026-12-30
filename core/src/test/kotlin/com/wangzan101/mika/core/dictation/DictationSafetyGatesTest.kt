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
