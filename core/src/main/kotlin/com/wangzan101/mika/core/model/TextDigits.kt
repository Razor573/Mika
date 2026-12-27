package com.wangzan101.mika.core.model

/**
 * 把任意十进制数字变体统一成 ASCII 数字:阿拉伯-印度数字(٠-٩)、扩展阿拉伯-印度数字(۰-۹)、全角数字等。
 * 系统和别的 App 在阿拉伯语等语言里会把数字按本地写法给出来(读屏的文字、短信正文),而代码按 ASCII 数字认;
 * 认数字之前先过这里,不在各处写 `[0-9]`、`in '0'..'9'` 只认 ASCII。
 */
fun String.digitsToAscii(): String = buildString(length) {
    for (c in this@digitsToAscii) {
        val d = Character.digit(c, 10)
        append(if (d >= 0) ('0' + d) else c)
    }
}
