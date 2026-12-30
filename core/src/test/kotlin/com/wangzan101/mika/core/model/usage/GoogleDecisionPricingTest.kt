package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.model.Usage
import com.wangzan101.mika.core.model.decision.DecisionConfig
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class GoogleDecisionPricingTest {
    @Test fun matchesOfficialGoogleDecisionsEndpointsOnly() {
        assertEquals(GoogleDecisionTariff, Tariffs.forEndpoint(DecisionConfig.GOOGLE_ENDPOINT))
        assertEquals(GoogleDecisionTariff, Tariffs.forEndpoint("https://generativelanguage.googleapis.com/v1/decisions"))
        assertTrue(GoogleDecisionTariff.isOfficialEndpoint("https://generativelanguage.googleapis.com/v1beta/decisions/"))
        assertFalse(GoogleDecisionTariff.isOfficialEndpoint("http://generativelanguage.googleapis.com/v1beta/decisions"))
        assertFalse(GoogleDecisionTariff.isOfficialEndpoint("https://generativelanguage.googleapis.com.example.test/v1beta/decisions"))
        assertFalse(GoogleDecisionTariff.isOfficialEndpoint("https://generativelanguage.googleapis.com/v1beta/decisions?key=1"))
        // Bare Gemini Developer API base URL (used for chat models) must NOT match GoogleDecisionTariff
        assertNull(Tariffs.forEndpoint("https://generativelanguage.googleapis.com"))
    }

    @Test fun pricesBothGeminiDecision2AndLegacyDecision1AtTenCentsPerMillionInputTokens() = runTest {
        val priceBook = PriceBook(OkHttpClient())
        val table = checkNotNull(priceBook.table(GoogleDecisionTariff.id))
        val tables = mapOf(GoogleDecisionTariff.id to table)
        val now = Instant.parse("2026-12-30T00:00:00Z")

        for (model in listOf(DecisionConfig.GOOGLE_MODEL, DecisionConfig.GOOGLE_LEGACY_MODEL)) {
            val cost = RunCost()
            // 1,000,000 input tokens (400k cached + 600k miss) + 250,000 output tokens -> $0.10 USD (output is free)
            cost.add(
                GoogleDecisionTariff,
                model,
                now,
                Usage(inputTokens = 1_000_000, outputTokens = 250_000, cachedInputTokens = 400_000),
                httpAttempts = 1,
            )
            assertEquals(setOf("google-decision"), cost.tariffsWithUsage())
            assertEquals(
                TaskCost("0.1", "0.1", partial = false, currency = "USD"),
                cost.estimate(tables),
            )
        }

        // Unknown model is marked partial
        val unknown = RunCost()
        unknown.add(GoogleDecisionTariff, "unknown-decision-model", now, Usage(1000, 0), httpAttempts = 1)
        assertEquals(TaskCost(null, null, partial = true, currency = "USD"), unknown.estimate(tables))
    }
}
