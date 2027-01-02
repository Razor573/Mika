package com.wangzan101.mika.core.cap.phone

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * phone_collect 每滚一次都会再调一次 phone_list_elements,可是 phone_scroll 的结果里差异太大时已经带了滚完那一整屏
 * (`screen.full = true`,元素、visibleText 跟紧接着那次读取一样)。
 * 这里把那一屏转成跟读取一样的形状,收集下一屏直接用,省掉每轮一次读取。
 * 只收整屏、没截断、有元素、有 currentApp、滚动真的动了(changed = true)的;其他(差异、截断、没动、受保护页)回 null → 照旧再读一次。
 */
internal object ScrolledScreen {
    fun asRead(scroll: JsonObject): JsonObject? {
        if (scroll["ok"] != JsonPrimitive(true) || scroll["changed"] != JsonPrimitive(true)) return null
        val screen = scroll["screen"] as? JsonObject ?: return null
        if (screen["full"] != JsonPrimitive(true) || screen["truncated"] == JsonPrimitive(true)) return null
        // 读取期间界面发生了变化，复用这一帧会把过渡画面拼入列表。
        if (screen["screenChangedDuringRead"] == JsonPrimitive(true)) return null
        if ((screen["elements"] as? JsonArray).isNullOrEmpty()) return null
        if (screen["currentApp"] !is JsonPrimitive) return null
        return JsonObject(screen + ("ok" to JsonPrimitive(true)))
    }
}
