package com.wangzan101.mika.cap.web

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView
import com.wangzan101.mika.core.cap.web.cdp.CdpSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 标签的视图。用户的触摸从 [dispatchTouchEvent] 进来,先过 [FingerMouse];
 * Agent 的原生触摸走 [injectTouch],不过那一层。
 */
class TabWebView(context: Context) : WebView(context) {
    internal var finger: FingerMouse? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        finger?.dispatch(this, ev) { super.dispatchTouchEvent(it) } ?: super.dispatchTouchEvent(ev)

    fun injectTouch(ev: MotionEvent): Boolean = super.dispatchTouchEvent(ev)
}

/**
 * 桌面版网页上用户的手指(接管界面、浏览器页里的桌面版标签)。
 *
 * 桌面版的页面认定自己没有触摸能力(见 DesktopProfile 的身份补丁),拖动类的控件(滑块验证、拖拽排序、画布)只听鼠标;
 * 而手指的拖动只产生触摸事件,内核只在「轻点」时补发鼠标按下和抬起,拖动途中没有 mousemove,这些控件就拖不动。
 *
 * 规则:手指按下时照常当触摸发给页面,同时问页面这一点上横向、纵向各能不能滚;手指移出点按范围时看拖动的方向——
 * 页面在这个方向上能滚,这一下就还是触摸(滚动、缩放后的平移照旧);滚不动,触摸本来什么也做不了,
 * 就撤掉这一下触摸,换成鼠标左键从按下处拖过来(经 DevTools 发,页面收到的是可信的鼠标事件),直到抬手。
 * 轻点、长按、多指手势不变;手机版网页不变;没有 DevTools 会话、或页面没来得及回话时不变。
 */
internal class FingerMouse(private val tab: WebTab, context: Context) {
    private enum class Mode { Touch, Undecided, Mouse }
    private class Probe(val scrollsX: Boolean, val scrollsY: Boolean, val cssWidth: Double)
    private class Step(val type: String, val x: Double, val y: Double)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    // 以下只在主线程上动
    private var mode = Mode.Touch
    private var gesture = 0
    private var downX = 0f
    private var downY = 0f
    private var probe: Probe? = null
    private var session: CdpSession? = null
    private var steps: Channel<Step>? = null
    private var dragPointerId = 0
    private var lastMove = Step(MOVED, 0.0, 0.0)
    /** 视图像素换成 CSS 像素的系数。 */
    private var css = 1.0

    fun dispatch(view: WebView, ev: MotionEvent, pass: (MotionEvent) -> Boolean): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(view, ev)
            MotionEvent.ACTION_POINTER_DOWN -> if (mode == Mode.Undecided) mode = Mode.Touch
        }
        if (mode == Mode.Undecided) when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> decide(view, ev, pass)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = Mode.Touch
        }
        if (mode != Mode.Mouse) return pass(ev)
        drag(ev)
        return true
    }

    private fun begin(view: WebView, ev: MotionEvent) {
        release()
        mode = Mode.Touch
        probe = null
        val g = ++gesture
        val s = (if (tab.devtools.isMobile(tab)) null else tab.devtools.session(tab)) ?: return
        if (view.width <= 0 || view.height <= 0) return
        session = s
        downX = ev.x
        downY = ev.y
        mode = Mode.Undecided
        view.evaluateJavascript("$PROBE(${ev.x / view.width},${ev.y / view.height})") { raw ->
            if (g == gesture) probe = parse(raw)
        }
    }

    // 手指移出点按范围:定下这一下是触摸还是鼠标拖动
    private fun decide(view: WebView, ev: MotionEvent, pass: (MotionEvent) -> Boolean) {
        val dx = ev.x - downX
        val dy = ev.y - downY
        if (hypot(dx, dy) <= slop) return
        val p = probe
        if (p == null || (if (abs(dx) >= abs(dy)) p.scrollsX else p.scrollsY)) {
            mode = Mode.Touch
            return
        }
        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
        pass(cancel)
        cancel.recycle()
        mode = Mode.Mouse
        dragPointerId = ev.getPointerId(0)
        css = p.cssWidth / view.width
        steps = Channel<Step>(Channel.UNLIMITED).also { ch ->
            val s = session ?: return@also
            scope.launch { send(s, ch) }
            ch.trySend(Step(PRESSED, downX * css, downY * css))
        }
    }

    private fun drag(ev: MotionEvent) {
        val ch = steps ?: return
        // 多指时索引会变。只跟随开始拖动的手指，它抬起后继续消费剩余触摸，直到下一次 DOWN。
        val index = ev.findPointerIndex(dragPointerId)
        if (index < 0) {
            release()
            return
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Unit
            MotionEvent.ACTION_POINTER_UP -> if (ev.actionIndex != index) return
            else -> return
        }
        lastMove = Step(MOVED, ev.getX(index) * css, ev.getY(index) * css)
        ch.trySend(lastMove)
        if (ev.actionMasked != MotionEvent.ACTION_MOVE) release()
    }

    private fun release() {
        val ch = steps ?: return
        steps = null
        ch.trySend(Step(RELEASED, lastMove.x, lastMove.y))
        ch.close()
    }

    // 按顺序发;攒着的连续移动只发最新一个
    private suspend fun send(s: CdpSession, ch: Channel<Step>) {
        var step = ch.receiveCatching().getOrNull()
        while (step != null) {
            val next = ch.tryReceive().getOrNull()
            if (step.type == MOVED && next?.type == MOVED) {
                step = next
                continue
            }
            val now = step
            runCatching {
                s.send(
                    "Input.dispatchMouseEvent",
                    buildJsonObject {
                        put("type", now.type); put("x", now.x * s.inputScale); put("y", now.y * s.inputScale)
                        put("button", "left"); put("buttons", if (now.type == RELEASED) 0 else 1)
                        put("clickCount", if (now.type == MOVED) 0 else 1)
                        put("pointerType", "mouse")
                    },
                    timeoutMs = SEND_TIMEOUT_MS,
                )
            }
            step = next ?: ch.receiveCatching().getOrNull()
        }
    }

    private fun parse(raw: String?): Probe? = runCatching {
        // evaluateJavascript 把字符串结果再包一层 JSON
        val o = Json.parseToJsonElement(Json.parseToJsonElement(raw!!).jsonPrimitive.content).jsonObject
        Probe(o.getValue("sx").jsonPrimitive.boolean, o.getValue("sy").jsonPrimitive.boolean, o.getValue("w").jsonPrimitive.double)
    }.getOrNull()

    private companion object {
        const val PRESSED = "mousePressed"
        const val MOVED = "mouseMoved"
        const val RELEASED = "mouseReleased"
        const val SEND_TIMEOUT_MS = 3_000L

        /**
         * 这一点(按视图宽高的比例给)上,手指横向、纵向拖动各能不能滚动页面:看这一点的元素和它的各级祖先
         * (穿过同源框架和影子根)有没有在这个方向上能滚的,页面本身有没有比看得见的范围大(放大后的平移也算)。
         * 一并给出看得见的范围有多少 CSS 像素宽(换算坐标用)。
         */
        val PROBE = """
(function (fx, fy) {
  try {
    var vv = window.visualViewport;
    var w = vv ? vv.width : innerWidth, h = vv ? vv.height : innerHeight;
    var x = fx * w + (vv ? vv.offsetLeft : 0), y = fy * h + (vv ? vv.offsetTop : 0);
    var sx = false, sy = false;
    function page(win, doc, vw, vh) {
      var se = doc.scrollingElement || doc.documentElement;
      var cs = [doc.documentElement, doc.body].filter(Boolean).map(function (e) { return win.getComputedStyle(e); });
      function open(p) { return cs.every(function (c) { return c[p] !== 'hidden' && c[p] !== 'clip'; }); }
      if (se.scrollWidth > vw + 1 && open('overflowX')) sx = true;
      if (se.scrollHeight > vh + 1 && open('overflowY')) sy = true;
    }
    if (w < innerWidth - 1) sx = true;
    if (h < innerHeight - 1) sy = true;
    var el = document.elementFromPoint(x, y);
    while (el && (el.tagName === 'IFRAME' || el.tagName === 'FRAME')) {
      var d = null;
      try { d = el.contentDocument; } catch (e) {}
      if (!d) break;
      var r = el.getBoundingClientRect();
      x -= r.left + el.clientLeft; y -= r.top + el.clientTop;
      var inner = d.elementFromPoint(x, y);
      if (!inner) break;
      el = inner;
    }
    while (el) {
      var doc = el.ownerDocument, win = doc.defaultView;
      for (var e = el; e && e !== doc.documentElement && e !== doc.body; e = e.parentElement || (e.parentNode && e.parentNode.host) || null) {
        var c = win.getComputedStyle(e);
        if (e.scrollWidth > e.clientWidth + 1 && /auto|scroll/.test(c.overflowX)) sx = true;
        if (e.scrollHeight > e.clientHeight + 1 && /auto|scroll/.test(c.overflowY)) sy = true;
      }
      if (win === window) { page(win, doc, w, h); break; }
      page(win, doc, win.innerWidth, win.innerHeight);
      el = win.frameElement;
    }
    return JSON.stringify({ sx: sx, sy: sy, w: w });
  } catch (e) { return null; }
})""".trim()
    }
}
