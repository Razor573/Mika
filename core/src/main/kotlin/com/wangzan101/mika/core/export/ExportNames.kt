package com.wangzan101.mika.core.export

import com.wangzan101.mika.core.workspace.FileNames

/** 文件名与包内路径的清洗;规则和现有分享/附件保持同一方向,但这里不依赖沙箱能力包。 */
object ExportNames {
    const val MAX_NAME = 120
    const val MAX_NAME_BYTES = 240

    fun safeFileName(name: String, fallback: String = "attachment"): String = fit(FileNames.clean(name, fallback))

    /** 按字符数和 UTF-8 字节数截短,保留扩展名和字符边界。 */
    fun fit(name: String): String = FileNames.fit(name, MAX_NAME_BYTES, MAX_NAME)

    /** 同名时加「 (2)」「 (3)」……,扩展名留在最后。 */
    fun unique(name: String, used: MutableSet<String>): String =
        FileNames.unique(fit(name), MAX_NAME_BYTES, MAX_NAME) { it in used }.also { used += it }

    /** zip 条目只接受相对路径;拒绝绝对路径、反斜杠、`.`/`..` 段、盘符和空段。 */
    fun entryPath(path: String): String {
        require(path.isNotBlank()) { "empty entry path" }
        require(!path.startsWith("/") && !path.startsWith("\\")) { "absolute entry path: $path" }
        require('\\' !in path) { "backslash in entry path: $path" }
        require(':' !in path.substringBefore('/')) { "drive or scheme in entry path: $path" }
        for (part in path.split('/')) {
            require(part.isNotEmpty() && part != "." && part != "..") { "bad entry path: $path" }
        }
        return path
    }
}
