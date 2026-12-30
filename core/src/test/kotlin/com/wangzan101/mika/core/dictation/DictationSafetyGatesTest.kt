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
    }

    @Test
    fun rejectsEmptyOutput() {
        val raw = "hello world"
        val verdict = gates.evaluate(raw, "   ")

        assertFalse(verdict.accepted)
        assertEquals(raw, verdict.text)
        assertEquals("empty_output", verdict.rejectionReason)
    }

    @Test
    fun rejectsOverExpandedOutput() {
        val raw = "buy milk"
        val candidate = "Sure, here is your cleaned dictation transcript: please remember to buy some fresh organic milk from the grocery store today."
        val verdict = gates.evaluate(raw, candidate)

        assertFalse(verdict.accepted)
        assertEquals(raw, verdict.text)
        assertEquals("over_expanded", verdict.rejectionReason)
    }

    @Test
    fun rejectsOverTruncatedWithoutSelfCorrection() {
        val raw = "please schedule a meeting with the design team tomorrow morning at nine"
        val candidate = "Schedule meeting."
        val verdict = gates.evaluate(raw, candidate)

        assertFalse(verdict.accepted)
        assertEquals(raw, verdict.text)
        assertEquals("over_truncated", verdict.rejectionReason)
    }

    @Test
    fun allowsShortenedOutputWithSelfCorrectionMarker() {
        val raw = "send this email to Alice about the budget no wait scratch that just call Bob"
        val candidate = "Just call Bob."
        val verdict = gates.evaluate(raw, candidate, dictionaryTerms = listOf("Alice", "Bob"))

        assertTrue(verdict.accepted)
        assertEquals(candidate, verdict.text)
    }

    @Test
    fun rejectsDroppedOrChangedNumbersWithoutSelfCorrection() {
        val raw = "transfer 125.50 to account 9981"
        val missing = gates.evaluate(raw, "Transfer 125.50 to account.")
        assertFalse(missing.accepted)
        assertEquals("number_mismatch", missing.rejectionReason)

        val altered = gates.evaluate(raw, "Transfer 125.50 to account 9982.")
        assertFalse(altered.accepted)
        assertEquals("number_mismatch", altered.rejectionReason)
    }

    @Test
    fun allowsDroppedNumberOnSelfCorrectionButRejectsFabricatedNumber() {
        val raw = "book the table for 3 actually make it 5"
        val ok = gates.evaluate(raw, "Book the table for 5.")
        assertTrue(ok.accepted)

        val fabricated = gates.evaluate(raw, "Book the table for 7.")
        assertFalse(fabricated.accepted)
        assertEquals("number_fabricated", fabricated.rejectionReason)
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
        assertEquals(raw, verdict.text)
    }

    @Test
    fun rejectsNegationFlipAcrossLanguages() {
        // English
        val en = gates.evaluate("do not send the invoice", "Send the invoice.")
        assertFalse(en.accepted)
        assertEquals("negation_flipped", en.rejectionReason)

        // Russian
        val ru = gates.evaluate("не отправляй это сообщение", "Отправляй это сообщение.")
        assertFalse(ru.accepted)
        assertEquals("negation_flipped", ru.rejectionReason)

        // Spanish
        val es = gates.evaluate("nunca cierres esta ventana", "Cierres esta ventana.")
        assertFalse(es.accepted)
        assertEquals("negation_flipped", es.rejectionReason)

        // Azerbaijani
        val az = gates.evaluate("bu faylı silmək olmaz", "Bu faylı silmək olar.")
        assertFalse(az.accepted)
        assertEquals("negation_flipped", az.rejectionReason)
    }

    @Test
    fun recognizesMultilingualSelfCorrectionMarkers() {
        assertTrue(gates.hasSelfCorrectionMarker("meet at 3 no, wait meet at 4"))
        assertTrue(gates.hasSelfCorrectionMarker("встретимся в три нет подожди в четыре"))
        assertTrue(gates.hasSelfCorrectionMarker("nos vemos a las tres perdón a las cuatro"))
        assertTrue(gates.hasSelfCorrectionMarker("saat üçdə yox gözlə saat dörddə"))
        assertFalse(gates.hasSelfCorrectionMarker("meet at 3 tomorrow"))
    }
}
