package com.wangzan101.mika.media

import android.webkit.MimeTypeMap

/**
 * 按文件名、扩展名推 MIME 的唯一一处。先问系统的表(MimeTypeMap);系统不认的(各版本、各品牌的表不一样)查 [EXTRA]。
 * 要多认一种扩展名加在 [EXTRA],别在调用处各补各的;调用处只管「不是我要的这一类时用什么」(如 `?.takeIf { it.startsWith("audio/") } ?: "audio/wav"`)。
 */
internal object Mimes {
    /** 系统的表里常缺的扩展名。 */
    private val EXTRA = mapOf(
        "md" to "text/markdown",
        "json" to "application/json",
    )

    /** [ext] 不带点,大小写不限;认不出为 null。[system] 是系统的表,测试里换掉。 */
    fun ofExtension(ext: String, system: (String) -> String? = { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }): String? {
        val e = ext.lowercase()
        if (e.isEmpty()) return null
        return system(e) ?: EXTRA[e]
    }

    /** 文件名或路径最后一个点后面的扩展名对应的 MIME;没有扩展名或认不出为 null。 */
    fun ofName(name: String, system: (String) -> String? = { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }): String? =
        ofExtension(name.substringAfterLast('.', ""), system)
}
