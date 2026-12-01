package com.wangzan101.mika.chat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 空对话上方的 App 星云:用户手机上的 App 图标排在一个慢慢转的球面上,中间是 Mika。
 * 还没进去的 App 是淡色、隔着一层磨砂;Mika 放出一道光,打到哪个 App,它的颜色从下往上揭开,
 * 同时 [onShow] 把这个 App 的示例交给下面那条。推广按顺序最先出。
 * [paused](键盘弹起)时整个停住;系统关了动画时静止,亮着几个。
 */
@Composable
internal fun AppNebula(
    apps: List<NebulaApp>,
    promos: List<Promo>,
    paused: Boolean,
    reduceMotion: Boolean,
    onShow: (Idea, Promo?, Color) -> Unit,
    onTap: (NebulaApp) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sim = remember(apps) { NebulaSim(apps, promos, Random(System.nanoTime())) }
    var frame by remember { mutableLongStateOf(0L) }
    val show by rememberUpdatedState(onShow)
    val tap by rememberUpdatedState(onTap)
    val pausedNow by rememberUpdatedState(paused)
    LaunchedEffect(sim, reduceMotion) {
        if (reduceMotion) {
            sim.still { idea, promo, tint -> show(idea, promo, tint) }
            frame++
            return@LaunchedEffect
        }
        var last = 0L
        while (true) {
            if (pausedNow) {
                snapshotFlow { pausedNow }.first { !it }
                last = 0L
            }
            withFrameNanos { now ->
                val dt = if (last == 0L) 16f else ((now - last) / 1e6f).coerceAtMost(48f)
                last = now
                sim.step(dt) { idea, promo, tint -> show(idea, promo, tint) }
                frame++
            }
        }
    }
    val colors = MikaTheme.colors
    val logo = painterResource(R.drawable.mika_launcher_art)
    Canvas(
        modifier.testTag("empty-nebula").pointerInput(sim) {
            detectTapGestures { pos -> sim.hit(pos)?.let { node -> sim.tap(node); tap(node.app) } }
        },
    ) {
        if (frame < 0) return@Canvas // 读一下 frame:每帧重画
        drawNebula(sim, colors.isDark, logo)
    }
}

private const val TILT = 0.42f
private val desaturate = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.28f) })

private class Node(val app: NebulaApp, val x: Float, val y: Float, val z: Float) {
    var open = 0f
    var reveal = 0f
    var ripple = 0f
}

private class Beam(val node: Node, val promo: Promo?, val side: Float) {
    var t = 0f
}

private class Star(val x: Float, val y: Float, val z: Float, val r: Float, val tw: Float)

/** 投影到画布上的一个点,画和点按都用它。 */
private class Spot(val node: Node, val x: Float, val y: Float, val z: Float, val depth: Float, val scale: Float)

/** 星云的状态和节奏;不依赖画布大小,画的时候再投影。 */
private class NebulaSim(apps: List<NebulaApp>, promos: List<Promo>, private val rnd: Random) {
    // 斐波那契球面:点数多少都铺得匀
    val nodes = apps.mapIndexed { i, a ->
        val y = 1 - (i + 0.5f) * 2 / apps.size
        val r = sqrt(1 - y * y)
        val t = i * 2.39996f
        Node(a, cos(t) * r, y, sin(t) * r)
    }
    val stars = List(70) {
        val u = rnd.nextFloat() * 2 - 1
        val t = rnd.nextFloat() * 2 * PI.toFloat()
        val rr = sqrt(1 - u * u)
        val k = 1.15f + rnd.nextFloat() * 0.45f
        Star(cos(t) * rr * k, u * k, sin(t) * rr * k, rnd.nextFloat() * 1.2f + 0.3f, rnd.nextFloat() * 6.28f)
    }
    private val queue = ArrayDeque(promos)
    var angle = 0.6f
    var breath = 0f
    private var wait = 1000f // 等星云淡入完再出第一道光
        var beam: Beam? = null
    private var lastShown: Node? = null
    var spots: List<Spot> = emptyList()

    /** 球面上的点转过 [angle]、再往前倾一点之后的坐标。 */
    fun rotate(x: Float, y: Float, z: Float): Triple<Float, Float, Float> {
        val ca = cos(angle); val sa = sin(angle); val ct = cos(TILT); val st = sin(TILT)
        val rx = x * ca + z * sa
        val rz = -x * sa + z * ca
        return Triple(rx, y * ct - rz * st, y * st + rz * ct)
    }

    private fun zOf(n: Node) = rotate(n.x, n.y, n.z).third

    fun step(dt: Float, emit: (Idea, Promo?, Color) -> Unit) {
        angle += dt * 0.054e-3f
        breath += dt * 0.0016f
        wait -= dt
        nodes.forEach { n ->
            if (n.open > 0 && beam?.node !== n) n.open = max(0f, n.open - dt * 0.00016f)
            if (n.ripple > 0) n.ripple = max(0f, n.ripple - dt * 0.0011f)
            if (n.open > 0 && n.reveal < 1) n.reveal = min(1f, n.reveal + dt / 520f)
            if (n.open == 0f) n.reveal = 0f
        }
        beam?.let { b ->
            b.t += dt / 900f
            if (b.t >= 1) arrive(b, emit)
        }
        if (beam == null && wait <= 0) launch(emit)
    }

    private fun launch(emit: (Idea, Promo?, Color) -> Unit) {
        queue.removeFirstOrNull()?.let { p ->
            val n = nodes.firstOrNull { it.app.key == p.appKey }
            if (n == null) {
                emit(p.idea, p, Color.Unspecified)
                wait = 2800f
            } else beam = Beam(n, promo = p, side = side())
            return
        }
        val withIdea = nodes.filter { it.app.idea != null && it.open < 0.15f && it !== lastShown }
        val c = withIdea.filter { zOf(it) > 0.15f }.ifEmpty { withIdea.filter { zOf(it) > -0.3f } }
        if (c.isEmpty()) { wait = 600f; return }
        beam = Beam(c.random(rnd), promo = null, side = side())
    }

    private fun side() = if (rnd.nextBoolean()) 1f else -1f

    private fun arrive(b: Beam, emit: (Idea, Promo?, Color) -> Unit) {
        val n = b.node
        n.open = 1f; n.reveal = 0f; n.ripple = 1f
        beam = null
        (b.promo?.idea ?: n.app.idea)?.let { emit(it, b.promo, n.app.tint) }
        lastShown = n
        wait = when {
            queue.isNotEmpty() -> 2800f
            else -> 4000f + rnd.nextFloat() * 2200f
        }
    }

    /** 用户点了一个图标:光线飞过去(正有一道在飞就不打断)。 */
    fun tap(n: Node) {
        if (beam == null) { beam = Beam(n, promo = null, side = side()); wait = 3000f }
    }

    /** 系统关了动画:不转不飞,随机亮着几个;下面那条给第一条推广或示例。 */
    fun still(emit: (Idea, Promo?, Color) -> Unit) {
        nodes.shuffled(rnd).take(5).forEach { it.open = 1f; it.reveal = 1f }
        val p = queue.firstOrNull()
        if (p != null) emit(p.idea, p, nodes.firstOrNull { it.app.key == p.appKey }?.app?.tint ?: Color.Unspecified)
        else nodes.firstOrNull { it.app.idea != null }?.let { emit(it.app.idea!!, null, it.app.tint) }
    }

    /** 图标边长的基准(px),画的时候更新;点按按它判断点中了哪个。 */
    var iconBase = 0f

    fun hit(pos: Offset): Node? = spots.lastOrNull { s ->
        val half = iconBase * s.scale / 2 * 1.2f
        s.z > -0.2f && kotlin.math.abs(s.x - pos.x) < half && kotlin.math.abs(s.y - pos.y) < half
    }?.node
}

private fun DrawScope.drawNebula(sim: NebulaSim, dark: Boolean, logo: Painter) {
    val unit = 1.dp.toPx()
    val radius = min(size.width * 0.34f, size.height * 0.36f)
    val k = radius / (132 * unit) // demo 里 132dp 的球,其他尺寸按它等比缩放
    val cx = size.width / 2
    val cy = size.height / 2
    val spots = sim.nodes.map { n ->
        val (x, y, z) = sim.rotate(n.x, n.y, n.z)
        val d = (z + 1) / 2
        Spot(n, cx + x * radius, cy + y * radius, z, d, 0.58f + 0.5f * d)
    }.sortedBy { it.z }
    sim.spots = spots

    // 底:一层很淡的紫晕;打开过的 App 把自己的颜色晕在身后
    drawCircle(Brush.radialGradient(listOf(Color(0xFF786EFF).copy(alpha = if (dark) 0.10f else 0.07f), Color.Transparent), Offset(cx, cy), radius * 1.5f), radius * 1.5f, Offset(cx, cy))
    spots.forEach { s ->
        val o = s.node.open
        if (o < 0.02f) return@forEach
        val r = 90 * unit * k * s.scale
        drawCircle(Brush.radialGradient(listOf(s.node.app.tint.copy(alpha = 0.16f * o * (if (dark) 1.4f else 1f)), Color.Transparent), Offset(s.x, s.y), r), r, Offset(s.x, s.y))
    }

    // 星点
    sim.stars.forEach { st ->
        val (x, y, z) = sim.rotate(st.x, st.y, st.z)
        if (z < -0.2f) return@forEach
        val a = (0.25f + 0.5f * (z + 1) / 2) * (0.6f + 0.4f * sin(sim.breath * 1.3f + st.tw))
        drawCircle(if (dark) Color.White.copy(alpha = a * 0.7f) else Color(0xFF5A5A6E).copy(alpha = a * 0.45f), st.r * unit * 0.8f, Offset(cx + x * radius, cy + y * radius))
    }

    // 轨道细环
    val ring = if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
    listOf(1f, 1.28f).forEach { f ->
        val w = radius * f
        val h = w * sin(TILT) * 1.05f
        drawOval(ring, Offset(cx - w, cy - h), Size(w * 2, h * 2), style = Stroke(unit))
    }

    val iconBase = 38 * unit * k
    sim.iconBase = iconBase
    spots.filter { it.z < 0 }.forEach { drawNode(it, iconBase, unit, dark) }
    drawCenter(cx, cy, k, unit, dark, sim.breath, logo)
    sim.beam?.let { b -> spots.firstOrNull { it.node === b.node }?.let { drawBeam(cx, cy, it, b, unit) } }
    spots.filter { it.z >= 0 }.forEach { drawNode(it, iconBase, unit, dark) }
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun DrawScope.drawNode(s: Spot, base: Float, unit: Float, dark: Boolean) {
    val n = s.node
    val o = n.open
    val w = base * s.scale
    val r = w * 0.27f
    val a = min(1f, lerp(0.35f, 1f, s.depth) + o * 0.3f)
    val left = s.x - w / 2
    val top = s.y - w / 2
    val tint = n.app.tint

    if (n.ripple > 0) {
        val rw = w + (1 - n.ripple) * 34 * unit
        drawRoundRect(tint.copy(alpha = n.ripple * 0.6f * a), Offset(s.x - rw / 2, s.y - rw / 2), Size(rw, rw), CornerRadius(r + 6 * unit), style = Stroke(1.5f * unit))
    }
    if (o > 0.05f) {
        drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = 0.45f * o * a), Color.Transparent), Offset(s.x, s.y + 3 * unit * o), w * 0.95f), w * 0.95f, Offset(s.x, s.y + 3 * unit * o))
    } else if (!dark) {
        drawRoundRect(Color.Black.copy(alpha = 0.06f * a), Offset(left, top + 2 * unit), Size(w, w), CornerRadius(r))
    }

    val shape = Path().apply { addRoundRect(RoundRect(left, top, left + w, top + w, CornerRadius(r))) }
    val dst = IntOffset(left.toInt(), top.toInt())
    val dstSize = IntSize(w.toInt(), w.toInt())
    val src = IntSize(n.app.icon.width, n.app.icon.height)
    clipPath(shape) {
        if (o < 0.98f) {
            drawImage(n.app.icon, IntOffset.Zero, src, dst, dstSize, alpha = a * (if (dark) 0.62f else 0.78f), colorFilter = desaturate, filterQuality = FilterQuality.Medium)
            // 磨砂:像隔着一层玻璃
            drawRect(if (dark) Color(0xFF1B1B1F).copy(alpha = a * 0.28f) else Color.White.copy(alpha = a * 0.32f), Offset(left, top), Size(w, w))
        }
        if (o > 0.02f) {
            // 颜色从下往上揭开,边上一道亮线;回落时整体淡出
            val rv = 1 - (1 - n.reveal).pow(3)
            val cut = top + w * (1 - rv)
            clipRect(left, cut, left + w, top + w) {
                drawImage(n.app.icon, IntOffset.Zero, src, dst, dstSize, alpha = a * o, filterQuality = FilterQuality.Medium)
            }
            if (rv < 1) {
                drawRect(
                    Brush.verticalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.95f * a), Color.Transparent), cut - 5 * unit, cut + 3 * unit),
                    Offset(left, cut - 5 * unit), Size(w, 8 * unit),
                )
            }
        }
    }
    drawRoundRect(
        (if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.06f)).let { it.copy(alpha = it.alpha * a * (1 - o * 0.6f)) },
        Offset(left + 0.5f, top + 0.5f), Size(w - 1, w - 1), CornerRadius(r), style = Stroke(unit),
    )
}

private fun DrawScope.drawCenter(cx: Float, cy: Float, k: Float, unit: Float, dark: Boolean, breath: Float, logo: Painter) {
    val b = (sin(breath) + 1) / 2
    val halo = (80 + b * 10) * unit * k
    drawCircle(Brush.radialGradient(listOf(if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f), Color.Transparent), Offset(cx, cy), halo), halo, Offset(cx, cy))
    val s = 58 * unit * k
    val shadow = s * 0.9f
    drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = if (dark) 0.45f else 0.18f), Color.Transparent), Offset(cx, cy + 6 * unit), shadow), shadow, Offset(cx, cy + 6 * unit))
    val shape = Path().apply { addRoundRect(RoundRect(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2, CornerRadius(s * 0.29f))) }
    clipPath(shape) {
        translate(cx - s / 2, cy - s / 2) { with(logo) { draw(Size(s, s)) } }
    }
}

private fun DrawScope.drawBeam(cx: Float, cy: Float, p: Spot, b: Beam, unit: Float) {
    val dx = p.x - cx
    val dy = p.y - cy
    val len = hypot(dx, dy).takeIf { it > 0 } ?: 1f
    val bend = 34 * unit * b.side
    val qx = cx + dx / 2 - dy / len * bend
    val qy = cy + dy / 2 + dx / len * bend
    fun at(t: Float) = Offset((1 - t) * (1 - t) * cx + 2 * (1 - t) * t * qx + t * t * p.x, (1 - t) * (1 - t) * cy + 2 * (1 - t) * t * qy + t * t * p.y)
    val t1 = 1 - (1 - b.t).pow(3)
    val t0 = max(0f, t1 - 0.45f)
    val col = p.node.app.tint
    val steps = 22
    for (i in 0 until steps) {
        val f = i.toFloat() / steps
        drawLine(col.copy(alpha = f * 0.85f), at(lerp(t0, t1, f)), at(lerp(t0, t1, (i + 1f) / steps)), (0.6f + 1.6f * f) * unit, StrokeCap.Round)
    }
    val head = at(t1)
    drawCircle(Brush.radialGradient(listOf(col, Color.Transparent), head, 10 * unit), 10 * unit, head)
    drawCircle(Color.White, 2 * unit, head)
}
