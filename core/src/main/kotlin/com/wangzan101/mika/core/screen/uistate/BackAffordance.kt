package com.wangzan101.mika.core.screen.uistate

import com.wangzan101.mika.core.screen.words.UiText
import com.wangzan101.mika.core.screen.words.UiWord
import com.wangzan101.mika.core.screen.words.UiWords

/**
 * 从一屏的可交互元素里认出「返回」控件,给 back 注入失效时的降级用。
 *
 * 识别顺序(越靠前越可信):名字精确命中返回词 → 名字包含返回词 → 顶部起始侧无名字的图标型控件
 * (起始侧:从左往右排的界面是左上角,阿拉伯语、波斯语这类从右往左排的是右上角)。
 * 认不到就返回 null,让调用方决定要不要硬点——不在这里盲目点。
 */
object BackAffordance {
    // 返回的各语言说法在词库里;名字过 UiText.fold 再比(繁体的「後退」、大小写、全半角都一样认)
    private val EXACT = (UiWords.of(UiWord.BACK) + UiWords.of(UiWord.NAVIGATE_UP)).toSet()
    private val SYMBOLS = setOf("←", "↩", "‹", "＜")
    // 中英文:名字里包含就算;不含 "back":它的子串会误伤 feedback/backup/background
    private val CONTAINS = (UiWords.of(UiWord.BACK, "zh", "en") + UiWords.of(UiWord.NAVIGATE_UP, "zh", "en")) - "back"
    // 其余语言:「返回」只认整个名字(上面的 EXACT),系统给返回箭头的那句描述按整词包含认
    private val CONTAINS_BEYOND = UiWords.beyond(UiWord.NAVIGATE_UP)
    private val ICON_ROLES = setOf("ImageButton", "AppCompatImageButton", "ImageView", "Image")
    // 返回控件的资源 id 末段(去掉包名和 /id/ 前缀)
    private val RESOURCE_SEGMENTS = setOf("back", "navigate_up", "arrow_back", "btn_back", "toolbar_back", "action_bar_up")

    /** [rtl]:界面从右往左排(布局方向由 App 这边按系统语言给)。 */
    fun find(elements: List<UiElement>, screenWidth: Int, screenHeight: Int, rtl: Boolean = false): UiElement? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val clickable = elements.filter { it.clickable }
        clickable.firstOrNull { isExact(it.name) }?.let { return it }
        clickable.firstOrNull { isBackResource(it.resourceId) }?.let { return it }
        clickable.firstOrNull { isBackLike(it.name) }?.let { return it }
        return clickable.firstOrNull { it.name.isBlank() && isTopStartIcon(it, screenWidth, screenHeight, rtl) }
    }

    private fun isExact(name: String): Boolean {
        val n = UiText.fold(name)
        return n.isNotEmpty() && (n in EXACT || name.trim() in SYMBOLS)
    }

    private fun isBackLike(name: String): Boolean {
        val n = UiText.fold(name)
        return n.isNotEmpty() && (CONTAINS.any { n.contains(it) } || UiWords.mentioned(n, CONTAINS_BEYOND) != null)
    }

    private fun isBackResource(id: String?): Boolean {
        if (id == null) return false
        return id.substringAfterLast('/').lowercase() in RESOURCE_SEGMENTS
    }

    private fun isTopStartIcon(e: UiElement, screenWidth: Int, screenHeight: Int, rtl: Boolean): Boolean =
        e.role in ICON_ROLES &&
            (if (rtl) e.centerX >= screenWidth * (1 - TOP_START_X) else e.centerX <= screenWidth * TOP_START_X) &&
            e.centerY <= screenHeight * TOP_START_Y

    private const val TOP_START_X = 0.2
    private const val TOP_START_Y = 0.15
}
