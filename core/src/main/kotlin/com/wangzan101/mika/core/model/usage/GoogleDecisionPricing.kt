package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.model.decision.DecisionConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.math.BigDecimal

/**
 * Google Gemini Decisions API 官方接口的近似计价(美元):
 * - `gemini-decision-2` / `gemini-decision-1`: 输入 $0.10 / 百万, 缓存命中 $0.10 / 百万, 输出免费($0.00 / 百万)。
 */
object GoogleDecisionTariff : Tariff {
    override val id = "google-decision"
    override val currency = "USD"

    override fun matches(baseUrl: String): Boolean = isOfficialEndpoint(baseUrl)

    override fun source(http: OkHttpClient): PriceSource = PriceSource { GoogleDecisionPriceTable }

    fun isOfficialEndpoint(baseUrl: String): Boolean {
        val url = baseUrl.trim().toHttpUrlOrNull() ?: return false
        if (url.scheme != "https") return false
        if (url.query != null || url.fragment != null) return false
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        return url.host.equals("generativelanguage.googleapis.com", ignoreCase = true) &&
            url.encodedPath.trimEnd('/').endsWith("/decisions")
    }
}

object GoogleDecisionPriceTable : PriceTable {
    private val decisionRates = Rates(
        hit = BigDecimal("0.10"),
        miss = BigDecimal("0.10"),
        output = BigDecimal("0.00"),
    )

    override fun rates(model: String, bucket: Int): Pair<Rates, Rates>? =
        when (model.trim().lowercase()) {
            DecisionConfig.GOOGLE_MODEL, DecisionConfig.GOOGLE_LEGACY_MODEL -> decisionRates to decisionRates
            else -> null
        }
}
