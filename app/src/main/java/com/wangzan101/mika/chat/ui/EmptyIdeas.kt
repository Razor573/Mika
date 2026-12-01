package com.wangzan101.mika.chat.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.uiLocale
import kotlin.math.max
import kotlin.random.Random
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 一条空对话里的示例:点了把 [task] 的提示词填进输入框;[app] 是手机上对应 App 的图标,
 * 没有时看 [site](网站自带的标志),再没有用 [fallback]。
 */
internal data class Idea(val task: RecommendedTask, val app: ImageBitmap?, val fallback: ImageVector, val site: Int? = null, val blurb: String? = null)

/** 星云里的一个点:图标、从图标取的主色;[idea] 是它的门面示例,有的才会被光线打到,只做背景的为空。 */
internal data class NebulaApp(val key: String, val icon: ImageBitmap, val tint: Color, val idea: Idea?)

/** 推广:固定排在问候下面那条的最前面。[appKey] 是星云里对应的点,没有(比如「分享 Mika」)就不放光线。 */
internal data class Promo(val id: String, val idea: Idea, val appKey: String?)

/** 内置的灵感示例:文字 + 用哪类系统动作找到接它的 App。找不到 App 的不显示。 */
private class Seed(val id: String, val text: Int, val intent: () -> Intent, val fallback: ImageVector)

private val seeds = listOf(
    Seed("maps", R.string.chat_idea_maps, { Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=coffee")) }, MikaIcons.Globe),
    Seed("camera", R.string.chat_idea_camera, { Intent(MediaStore.ACTION_IMAGE_CAPTURE) }, MikaIcons.Camera),
    Seed("sms", R.string.chat_idea_sms, { Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")) }, MikaIcons.Message),
    Seed("news", R.string.chat_idea_news, { Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")) }, MikaIcons.Search),
    Seed("dark", R.string.chat_idea_dark, { Intent(Settings.ACTION_SETTINGS) }, MikaIcons.Moon),
    Seed("music", R.string.chat_idea_music, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC) }, MikaIcons.Spark),
    Seed("email", R.string.chat_idea_email, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL) }, MikaIcons.Message),
    Seed("screenshot", R.string.chat_idea_screenshot, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY) }, MikaIcons.Photo),
    Seed("meeting", R.string.chat_idea_meeting, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR) }, MikaIcons.Calendar),
)

/** 案例库里手机装了的少于这么多条,就拿系统动作的示例补上。 */
private const val MIN_LIBRARY = 8

/** 星云里最多放这么多个点;再多挤不下。 */
internal const val NEBULA_MAX = 24

private const val ICON_PX = 128

/**
 * 空对话的内容:星云里的点、问候下面那条最先出的推广、点输入框后那一排示例。
 * 星云按先后放:推广对应的 App → 有门面示例的 → 案例库里其他装了的 → 名单里的常见 App(只做背景)。
 */
internal data class EmptyIdeas(val apps: List<NebulaApp>, val promos: List<Promo>, val suggestions: List<Idea>)


/** 用户点过的推广记在这里,以后不再排在最前面。 */
internal object PromoSeen {
    private const val PREFS = "chat_empty_state"
    private const val KEY = "promos_done"
    fun all(context: Context): Set<String> = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty()
    fun mark(context: Context, id: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(KEY, prefs.getStringSet(KEY, emptySet()).orEmpty() + id).apply()
    }
}

/** 读 PackageManager、画图标,放在后台线程调用。 */
internal fun loadEmptyIdeas(context: Context, random: Random): EmptyIdeas {
    val pm = context.packageManager
    fun iconOf(pkg: String): ImageBitmap? = icons.getOrPut(pkg) {
        runCatching { renderIcon(pm.getApplicationIcon(pkg)).asImageBitmap() }.getOrNull() ?: return null
    }
    fun installed(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0); true }.getOrDefault(false)
    fun handler(intent: Intent): String? = runCatching {
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }.firstOrNull { it != "android" && !isOwn(context, it) }
    }.getOrNull()

    val nodes = LinkedHashMap<String, NebulaApp>()
    fun addNode(key: String, icon: ImageBitmap, idea: Idea?) {
        val old = nodes[key]
        if (old == null) nodes[key] = NebulaApp(key, icon, tintOf(key, icon), idea)
        else if (old.idea == null && idea != null) nodes[key] = old.copy(idea = idea)
    }

    // 推广:网页那条用 GitHub 标志当星云里的一个点;关注博主看小红书(海外是 X);群聊看微信;分享没有对应的点
    val zh = uiLocale().language == "zh"
    val promos = ChatCopy.promos.mapIndexedNotNull { i, p ->
        val task = RecommendedTask("promo-$i", p.title, p.prompt)
        val (key, icon) = when (p.kind) {
            ChatCopy.ExampleKind.Web -> "site:github" to siteTile(context, R.drawable.ic_site_github)
            ChatCopy.ExampleKind.Follow -> when {
                zh -> "com.xingin.xhs".let { k -> k to (iconOf(k) ?: return@mapIndexedNotNull null) }
                installed("com.twitter.android") -> "com.twitter.android".let { k -> k to iconOf(k) }
                else -> "site:x" to siteTile(context, R.drawable.ic_site_x)
            }
            ChatCopy.ExampleKind.GroupChat -> "com.tencent.mm".let { k -> k to (iconOf(k) ?: return@mapIndexedNotNull null) }
            ChatCopy.ExampleKind.Share -> null to iconOf(context.packageName)
            else -> null to null
        }
        Promo(p.kind.name, Idea(task, icon, fallbackFor(p.kind), blurb = p.blurb), key)
    }
    promos.forEach { p -> if (p.appKey != null && p.idea.app != null) addNode(p.appKey, p.idea.app, null) }

    val library = IdeaLibrary.load(context, uiLocale()).mapIndexedNotNull { i, e ->
        val pkg = e.packages.firstOrNull { iconOf(it) != null } ?: return@mapIndexedNotNull null
        Triple(e, pkg, Idea(RecommendedTask("idea-lib-$i", e.text, e.text), iconOf(pkg), MikaIcons.Spark))
    }
    val filler = if (library.size >= MIN_LIBRARY) emptyList() else seeds.mapNotNull { seed ->
        val pkg = handler(seed.intent()) ?: return@mapNotNull null
        val text = tr(seed.text)
        pkg to Idea(RecommendedTask("idea-${seed.id}", text, text), iconOf(pkg), seed.fallback)
    }
    val heroes = library.filter { IdeaLibrary.isHero(it.first) }.map { it.second to it.third } + filler
    heroes.shuffled(random).forEach { (pkg, idea) -> idea.app?.let { addNode(pkg, it, idea) } }
    library.forEach { (_, pkg, idea) -> idea.app?.let { addNode(pkg, it, null) } }
    IdeaLibrary.knownPackages(context).shuffled(random).forEach { pkg ->
        if (nodes.size < NEBULA_MAX && pkg !in nodes && !isOwn(context, pkg)) iconOf(pkg)?.let { addNode(pkg, it, null) }
    }

    // 点输入框后那一排:同类错开,取前几条
    val rows = IdeaLibrary.arrange(library.map { it.first.scene to it.third } + filler.map { "system" to it.second }, { it.first }, random)
    val suggestions = (0 until (rows.maxOfOrNull { it.size } ?: 0)).flatMap { i -> rows.mapNotNull { it.getOrNull(i)?.second } }.take(8)
    val seen = PromoSeen.all(context)
    return EmptyIdeas(nodes.values.take(NEBULA_MAX), promos.filter { it.id !in seen }, suggestions)
}

/**
 * 把 App 图标画成一张铺满的方图,星云里统一裁成同一种圆角。
 * 自适应图标直接画前景和背景两层(外圈本来就是给系统裁形状用的,裁掉);老式图标去掉四周的透明留白。
 */
private fun renderIcon(d: android.graphics.drawable.Drawable): Bitmap {
    val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    if (d is android.graphics.drawable.AdaptiveIconDrawable && (d.background != null || d.foreground != null)) {
        // 两层是 108dp,能看见的是中间 72dp:每边多出 18/72 = 25%
        val pad = ICON_PX / 4
        listOf(d.background, d.foreground).forEach { layer ->
            layer ?: return@forEach
            layer.setBounds(-pad, -pad, ICON_PX + pad, ICON_PX + pad)
            layer.draw(canvas)
        }
        return bmp
    }
    val raw = d.toBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    val px = IntArray(ICON_PX * ICON_PX).also { raw.getPixels(it, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX) }
    var l = ICON_PX; var t = ICON_PX; var r = -1; var b = -1
    for (y in 0 until ICON_PX) for (x in 0 until ICON_PX) if ((px[y * ICON_PX + x] ushr 24) > 24) {
        if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
    }
    if (r < l || b < t) return raw
    val side = max(r - l, b - t) + 1
    val cx = (l + r) / 2; val cy = (t + b) / 2
    val src = android.graphics.Rect(cx - side / 2, cy - side / 2, cx - side / 2 + side, cy - side / 2 + side)
    canvas.drawBitmap(raw, src, android.graphics.Rect(0, 0, ICON_PX, ICON_PX), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    return bmp
}

/** Mika 自己(以及开发版、测试版)不进星云,中间已经是它了。 */
private fun isOwn(context: Context, pkg: String) = pkg == context.packageName || pkg.startsWith("com.wangzan101.mika")

/** 网站标志画成一块深色底的方图标,和 App 图标一起放进星云。 */
private fun siteTile(context: Context, res: Int): ImageBitmap = icons.getOrPut("site:$res") {
    val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(0xFF181717.toInt())
    val mark = ContextCompat.getDrawable(context, res)!!.mutate().apply { setTint(0xFFFFFFFF.toInt()) }
    val inset = (ICON_PX * 0.2f).toInt()
    mark.setBounds(inset, inset, ICON_PX - inset, ICON_PX - inset)
    mark.draw(canvas)
    bmp.asImageBitmap()
}

/** 光线、光晕用的颜色:网站标志用固定的品牌色,App 从图标里取。 */
private fun tintOf(key: String, icon: ImageBitmap): Color = when (key) {
    "site:github" -> Color(0xFF2F81F7)
    "site:x" -> Color(0xFF8A8A8A)
    else -> {
        val small = Bitmap.createScaledBitmap(icon.asAndroidBitmap(), 24, 24, true)
        val px = IntArray(24 * 24).also { small.getPixels(it, 0, 24, 0, 0, 24, 24) }
        Color(dominantColor(px))
    }
}

/**
 * 图标的主色:取够鲜艳的像素平均;鲜艳的太少(黑白图标)就用全部不透明像素的平均。
 * 结果太暗时提亮一点,免得光线在深色底上看不见。
 */
internal fun dominantColor(argb: IntArray): Int {
    fun ch(px: Int) = intArrayOf((px shr 16) and 0xFF, (px shr 8) and 0xFF, px and 0xFF)
    val opaque = argb.filter { (it ushr 24) > 200 }
    if (opaque.isEmpty()) return 0xFF8A8A8A.toInt()
    val vivid = opaque.filter { px ->
        val c = ch(px); val max = c.max(); val min = c.min()
        max > 64 && (max - min).toFloat() / max > 0.35f
    }
    val src = if (vivid.size > opaque.size * 0.08) vivid else opaque
    val avg = IntArray(3) { k -> src.sumOf { ch(it)[k] } / src.size }
    val max = avg.max()
    val lift = if (max in 1 until 115) 115f / max else 1f
    val (r, g, b) = avg.map { (it * lift).toInt().coerceAtMost(255) }
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

/** 已经画好的 App 图标,按包名;App 换了图标要等进程重启才更新,够用。 */
private val icons = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

private fun fallbackFor(kind: ChatCopy.ExampleKind): ImageVector = when (kind) {
    ChatCopy.ExampleKind.Web -> MikaIcons.Globe
    ChatCopy.ExampleKind.Follow -> MikaIcons.Person
    ChatCopy.ExampleKind.GroupChat -> MikaIcons.Message
    ChatCopy.ExampleKind.Share -> MikaIcons.Share
    ChatCopy.ExampleKind.Alarm -> MikaIcons.Alarm
    ChatCopy.ExampleKind.Schedule -> MikaIcons.Calendar
}
