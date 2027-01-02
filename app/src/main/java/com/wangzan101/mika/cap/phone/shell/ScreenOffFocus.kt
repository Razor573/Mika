package com.wangzan101.mika.cap.phone.shell

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.WindowManager
import androidx.annotation.ChecksSdkIntAtLeast
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.diag.MikaLog

private const val FOCUS_DISPLAY = "mika-screen-off-focus"

/** 只在临时屏上提供一个空白窗口,不展示内容,不接收触摸。 */
class ScreenOffFocusActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ScreenOffFocus.needed(Build.VERSION.SDK_INT) || display?.name != FOCUS_DISPLAY) {
            finishAndRemoveTask()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_SECURE)
    }
}

/**
 * 主屏熄灭后可能没有顶层焦点窗口。AOSP AccessibilityController 此时会跳过所有屏的窗口更新(安卓 13 到 16 的源码都是这样)。
 * 任务屏不能抢焦点(用户亮屏后还要继续工作),因此熄屏期间用一块临时小屏提供焦点窗口。
 * 所有任务共用,主屏亮起或最后一个任务屏关闭即销毁。状态变化在助手主线程串行处理。
 *
 * 主屏亮灭由这里每 [POLL_MS] 查一次,不用 [com.wangzan101.mika.device.MainScreen.watch]:安卓 14 起系统把显示事件
 * 压着不发给缓存状态的 uid,助手跑在 shell(uid 2000)下,通常正是这个状态,主屏灭了、亮了都可能等不到通知。
 */
internal class ScreenOffFocus(private val shell: ShellService) {
    private val main = Handler(Looper.getMainLooper())
    private val active = mutableSetOf<Int>()
    private var focus: AutoCloseable? = null
    private val attempts = FocusAttempts()
    private var mainOn = true
    private val poll = object : Runnable {
        override fun run() {
            if (shell.mainScreen.on != mainOn || (!mainOn && focus == null && attempts.canTry)) update()
            if (active.isNotEmpty()) main.postDelayed(this, POLL_MS)
        }
    }

    fun add(id: Int) = main.post {
        if (!shell.ownDisplay(id)) return@post
        active.add(id)
        update()
        main.removeCallbacks(poll)
        main.postDelayed(poll, POLL_MS)
    }

    fun remove(id: Int) = main.post { if (active.remove(id)) update() }
    fun clear() = main.post { active.clear(); update() }

    private fun update() {
        mainOn = shell.mainScreen.on
        if (active.isEmpty() || mainOn) {
            attempts.reset()
            val old = focus
            focus = null
            old?.close()
        } else if (focus == null && attempts.take()) {
            // 不支持额外虚拟屏时仍然保留原任务屏,由实际读屏结果判断兼容性。
            focus = runCatching { open() }
                .onFailure { MikaLog.w(ShellService.TAG, "screen-off focus unavailable", it) }.getOrNull()
        }
    }

    private fun open(): AutoCloseable {
        val reader = ImageReader.newInstance(120, 160, PixelFormat.RGBA_8888, 2)
        try {
            val flags = ShellService.displayFlags(Build.VERSION.SDK_INT, trusted = true, focusWindow = true)
            val vd = shell.displayManager.createVirtualDisplay(FOCUS_DISPLAY, 120, 160, 160, reader.surface, flags)
            try {
                val id = vd.display.displayId
                check(id > Display.DEFAULT_DISPLAY && !shell.mainScreen.on)
                val page = Intent().setClassName(BuildConfig.APPLICATION_ID, ScreenOffFocusActivity::class.java.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                val options = ActivityOptions.makeBasic().setLaunchDisplayId(id)
                check(shell.startAsShell(page, null, options.toBundle(), shell.myUser, "screen-off focus"))
                return AutoCloseable { try { vd.release() } finally { reader.close() } }
            } catch (t: Throwable) {
                vd.release()
                throw t
            }
        } catch (t: Throwable) {
            reader.close()
            throw t
        }
    }

    companion object {
        private const val POLL_MS = 300L

        /** 安卓 14 起任务屏带 STEAL_TOP_FOCUS_DISABLED(见 [ShellService.displayFlags]),熄屏后补不上顶层焦点;更早的任务屏自己就能拿到。 */
        @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        fun needed(sdk: Int): Boolean = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    }
}

/** 熄屏过渡中系统可能暂时拒绝建屏或启动。下次轮询只补一次,直至亮屏或任务屏全部关闭。 */
internal class FocusAttempts {
    private var remaining = 2
    val canTry get() = remaining > 0

    fun take(): Boolean {
        if (!canTry) return false
        remaining--
        return true
    }

    fun reset() { remaining = 2 }
}
