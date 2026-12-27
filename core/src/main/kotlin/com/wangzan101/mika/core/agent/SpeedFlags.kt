package com.wangzan101.mika.core.agent

/** 还在实验的开关,默认全关。已转正的提速(分级读屏、连续操作、按需看图、经验回放、大小模型分工、元素表)一直开,不在这里。 */
data class SpeedFlags(
    /** 直接打开页面(网页链接深链)。 */
    val deepLinks: Boolean = false,
) {
    private fun on(): Map<String, Boolean> = mapOf("deepLinks" to deepLinks)

    /** 打开的开关名按字母序用逗号连接;全关为 "none"。[parse] 可读回。 */
    fun describe(): String = on().filterValues { it }.keys.sorted().joinToString(",").ifEmpty { NONE }

    companion object {
        private const val NONE = "none"
        val OFF = SpeedFlags()
        private val KEYS = OFF.on().keys
        /** 已转正或撤掉的开关:存着的设置、评测参数里还可能有,读到就略过。 */
        private val RETIRED = setOf(
            "cacheFriendlyPrune", "parallelTasks", "structuredCompaction",
            "inlineScreen", "batchSteps", "replay", "lightSteps", "adaptiveVision", "tablesAtBirth",
        )

        /** "none"(或空)= 全关;否则逗号分隔的 `键=on|off` 或只写键名(= on)。未知键或值抛 [IllegalArgumentException]。 */
        fun parse(spec: String): SpeedFlags {
            val s = spec.trim()
            if (s.isEmpty() || s == NONE) return OFF
            val set = mutableMapOf<String, Boolean>()
            for (item in s.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val key = item.substringBefore('=').trim()
                val value = if ('=' in item) item.substringAfter('=').trim() else "on"
                if (key in RETIRED) continue
                require(key in KEYS) { "unknown speed flag: $key" }
                set[key] = when (value) {
                    "on" -> true
                    "off" -> false
                    else -> throw IllegalArgumentException("speed flag $key must be on or off, got $value")
                }
            }
            return SpeedFlags(deepLinks = set["deepLinks"] ?: false)
        }
    }
}
