package com.wangzan101.mika.cap.phone.a11y

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** 只在用户打开诊断预览时读当前任务的虚拟屏。不上主屏、不截帧、不读标题、正文、描述或资源 ID。 */
internal object WindowProbe {
    private const val NODE_LIMIT = 500
    private const val TIME_LIMIT_MS = 500L

    internal data class Owner(val display: Int, val task: Int, val user: Int?, val window: Int?)
    internal data class Counts(val visible: Int, val interactive: Int)

    /** 再取一次窗口与任务归属。切屏、切分身或没有完整统计时不输出任何计数。 */
    internal fun report(before: Owner, after: Owner?, state: String, counts: Counts?): String = buildString {
        val stable = before == after
        append("Mika accessibility, display=${before.display} task=${before.task}")
        before.user?.let { append(" user=$it") }
        before.window?.let { append(" focusedWindow=$it") }
        append(" stable=$stable")
        if (!stable) return@buildString
        append(" status=$state")
        if (counts != null) append(" visible=${counts.visible} interactive=${counts.interactive}")
    }

    fun sample(screen: AndroidScreen, selected: () -> Boolean): String? {
        val target = screen.target.value ?: return null
        val display = screen.displayId
        if (display <= 0 || target.taskId < 0) return null
        val shell = screen.shell

        fun locate(): Pair<Owner, AccessibilityNodeInfo?>? {
            if (!selected() || screen.target.value != target || screen.displayId != display ||
                ScreenAccessibility.instance.value !== screen.a11y
            ) return null
            val task = shell.topTaskId(display)
            if (task != target.taskId || shell.displayOfTask(task) != display ||
                shell.packageOfTask(task) != target.packageName
            ) return null
            val user = shell.userOfTask(task).takeIf { it >= 0 }
            if (target.userId >= 0 && target.userId != user) return null
            val window = screen.a11y.windowsOn(display).singleOrNull {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
            }
            val owner = Owner(display, task, user, window?.id)
            val root = window?.root
            if (root != null && (root.windowId != window.id || root.packageName?.toString() != target.packageName)) {
                return owner.copy(window = null) to null
            }
            return owner to root
        }

        return try {
            val (owner, root) = locate() ?: return "Mika accessibility, display=$display status=target_unmatched"
            val counts = root?.let { count(it, screen.screenWidth, screen.screenHeight) }
            val state = when {
                owner.window == null -> "window_unmatched"
                root == null -> "root_unavailable"
                counts == null -> "incomplete"
                else -> "ok"
            }
            val end = locate()
            val after = end?.first?.takeIf { (end.second == null) == (root == null) }
            report(owner, after, state, counts)
        } catch (_: Exception) {
            "Mika accessibility, display=$display status=unavailable"
        }
    }

    private fun count(root: AccessibilityNodeInfo, width: Int, height: Int): Counts? {
        val deadline = SystemClock.uptimeMillis() + TIME_LIMIT_MS
        val rect = Rect()
        var remaining = NODE_LIMIT
        var visible = 0
        var interactive = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (--remaining < 0 || depth > 80 || node.windowId != root.windowId || SystemClock.uptimeMillis() >= deadline) return false
            node.getBoundsInScreen(rect)
            if (node.isVisibleToUser && rect.intersect(0, 0, width, height)) {
                visible++
                if (node.isEnabled && (node.isClickable || node.isLongClickable || node.isEditable || node.isScrollable || node.isCheckable)) interactive++
            }
            for (i in 0 until node.childCount) {
                if (!visit(node.getChild(i) ?: return false, depth + 1)) return false
            }
            return true
        }
        return if (visit(root, 0)) Counts(visible, interactive) else null
    }
}
