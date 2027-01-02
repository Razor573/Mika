package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.ListedModel

internal const val DOMI_LOGIN = "domi"
internal val Provider.isDomi get() = signIn == DOMI_LOGIN

internal fun validLocalLink(url: String, key: String): Boolean {
    val port = Regex("http://127[.]0[.]0[.]1:([1-9][0-9]{0,4})/v1").matchEntire(url)
        ?.groupValues?.get(1)?.toIntOrNull() ?: return false
    return port in 1..65535 && key.length >= 4 && key.all { it.code in 33..126 && it != ',' }
}

// Only merge a manually entered setup if the single key and endpoint both match exactly.
// A changed port must not orphan role assignments, groups or per-model preferences.
internal fun ProviderStore.connectDomi(url: String, key: String, models: List<ListedModel>): Provider = synchronized(this) {
    require(validLocalLink(url, key))
    val kind = ProviderConfig.Kind.OpenAiCompat
    val old = providers.value.firstOrNull { it.isDomi } ?: providers.value.singleOrNull {
        it.signIn == null && it.kind == kind && it.baseUrl.trimEnd('/') == url &&
            providerKeys(it.id) == listOf(key) && it.sessionHeader == null
    }
    if (old != null) {
        val next = old.copy(name = "Domi", baseUrl = url, kind = kind, signIn = DOMI_LOGIN)
        _providers.value = providers.value.map { if (it.id == old.id) next else it }
        _configs.value = list().map { if (it.providerId == old.id) it.copy(name = next.name, baseUrl = url) else it }
        if (old.baseUrl != url) health.clearProvider(old.id)
    }
    connect("Domi", kind, url, key, models.map { it.copy(endpoint = null) }, sessionHeader = null, signIn = DOMI_LOGIN)
}
