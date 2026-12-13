package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.model.oauth.VertexEndpoints
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.math.BigDecimal
import java.time.Instant

/**
 * Vertex AI 官方接口的近似计价(美元):
 * - `gemini-4-hydrogen`: 输入 $1.50 / 百万, 输出 $7.50 / 百万, 缓存命中 $0.075 / 百万。
 * - `gemini-3.8-flash`: 2026-12-31 UTC 前输入 $0.75 / 输出 $3.75 / 缓存 $0.075;
 *   2027-01-01 UTC 起输入 $1.50 / 输出 $7.50 / 缓存 $0.075。
 */
object VertexTariff : Tariff {
    override val id = "vertex"
    override val currency = "USD"
    const val INTRO_2026 = 0
    const val STANDARD_2027 = 1

    private val standardStart = Instant.parse("2027-01-01T00:00:00Z")
    private val regionalHost = Regex("^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?-aiplatform\\.googleapis\\.com$")

    override fun matches(baseUrl: String): Boolean = isOfficialEndpoint(baseUrl)

    override fun bucket(time: Instant): Int =
        if (time.isBefore(standardStart)) INTRO_2026 else STANDARD_2027

    override fun source(http: OkHttpClient): PriceSource = PriceSource { VertexPriceTable }

    fun isOfficialEndpoint(baseUrl: String): Boolean {
        val url = baseUrl.trim().toHttpUrlOrNull() ?: return false
        if (url.scheme != "https") return false
        if (url.query != null || url.fragment != null) return false
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val host = url.host.lowercase()
        return host == "aiplatform.googleapis.com" || regionalHost.matches(host)
    }
}

object VertexPriceTable : PriceTable {
    private val hydrogen = Rates(
        hit = BigDecimal("0.075"),
        miss = BigDecimal("1.50"),
        output = BigDecimal("7.50"),
    )
    private val flashIntro2026 = Rates(
        hit = BigDecimal("0.075"),
        miss = BigDecimal("0.75"),
        output = BigDecimal("3.75"),
    )
    private val flashStandard2027 = Rates(
        hit = BigDecimal("0.075"),
        miss = BigDecimal("1.50"),
        output = BigDecimal("7.50"),
    )

    override fun rates(model: String, bucket: Int): Pair<Rates, Rates>? {
        val normalized = VertexEndpoints.cleanModelId(model).lowercase()
        return when (normalized) {
            "gemini-4-hydrogen" -> hydrogen to hydrogen
            "gemini-3.8-flash" -> {
                val r = if (bucket == VertexTariff.INTRO_2026) flashIntro2026 else flashStandard2027
                r to r
            }
            else -> null
        }
    }
}
