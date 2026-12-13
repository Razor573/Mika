package com.wangzan101.mika

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.calls.CallStandbyRecoveryJob
import com.wangzan101.mika.cap.sandbox.RuntimePreparer
import com.wangzan101.mika.mcp.McpService
import com.wangzan101.mika.miniapp.NoticeFeedListener
import com.wangzan101.mika.sandbox.SandboxService
import com.wangzan101.mika.settings.ChatGptSignInService
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.task.TriggerRuntime

/**
 * 完全退出 Mika:用户滑掉界面、或进程被系统回收时,无障碍服务还开着,悬浮胶囊和后台任务会一直在。
 * 这里由用户明确点「退出」来做一次真正的退出:
 * 记下退出标记([FeatureFlags.quitRequested]),收起浮层,停掉任务、电脑连接和几个前台服务,收掉通知,最后结束进程。
 * 无障碍服务本身不关(那是用户自己的系统设置,下次打开 Mika 还要用);系统把它重新绑起来时,进程按退出标记安静地待着,
 * 不画胶囊、不补起电脑连接、也不替用户恢复,直到用户自己打开 Mika([resume])。
 */
object MikaQuit {
    private val handler = Handler(Looper.getMainLooper())
    private var exit: Runnable? = null

    /**
     * 从这里退出。界面在前台时传 Activity(顺带关掉这一屏);悬浮胶囊等没有界面的地方传应用上下文。
     * 先立刻收起胶囊、停服务,过 [EXIT_DELAY_MS] 再清一遍通知并结束进程,留一点时间让服务停下来的善后做完
     * (任务服务销毁时会标中断、关掉留在后台的那一页)。
     */
    fun quit(context: Context) {
        val app = context.applicationContext as MikaApp
        FeatureFlags.get(app).setQuitRequested(true)
        // 先撤掉系统闹钟和进程内的长任务,再停前台服务;服务被系统重交启动请求时也会按退出标记拒绝工作
        runCatching { TriggerRuntime.suspendAlarms(app) }
        stopAll(app)
        (context as? Activity)?.finishAndRemoveTask()
        // 小应用各占一格任务:留在最近任务里的话,进程结束后它顶到最前,系统会为它把 Mika 又拉起来
        runCatching { closeAllTasks(app.getSystemService(ActivityManager::class.java).appTasks) { it.finishAndRemoveTask() } }
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancelAll() }
        scheduleExit(app, EXIT_DELAY_MS, clearNotifications = true)
    }

    /**
     * 定时任务跑完、手上没别的事时自动退出(设置在定时任务页,默认关,#962)。和 [quit] 一样停掉服务、结束进程,
     * 但定时任务的闹钟照排,下一个到点时由 [resumeForSchedule] 自己恢复;任务结果的通知也留着。
     */
    fun exitAfterSchedule(app: MikaApp) {
        // 任务收尾在后台线程，电话的 work 和锁屏拨号状态由主线程管理。
        handler.post {
            val flags = FeatureFlags.get(app)
            if (!flags.exitAfterScheduled() || flags.quitRequested() || hasWorkAfterSchedule(app)) return@post
            flags.setQuitRequested(true, keepSchedules = true)
            stopAll(app)
            scheduleExit(app, SCHEDULE_EXIT_DELAY_MS, clearNotifications = false) {
                if (!flags.quitRequested() || !flags.quitKeepsSchedules()) return@scheduleExit false
                if (!hasWorkAfterSchedule(app)) return@scheduleExit true
                resume(app)
                false
            }
        }
    }

    private fun hasWorkAfterSchedule(app: MikaApp): Boolean =
        app.foreground.visible.value || app.taskState.busy.value || app.taskState.runs.value.isNotEmpty() ||
            app.runningCalls?.let { it.work != null || it.lockedDial != null } == true

    /** 自动退出后定时任务到点:清掉退出标记,补上退出时略过的事,接着开跑。 */
    fun resumeForSchedule(context: Context) {
        val app = context.applicationContext as MikaApp
        val flags = FeatureFlags.get(app)
        if (!flags.quitRequested() || !flags.quitKeepsSchedules()) return
        handler.post {
            exit?.let(handler::removeCallbacks)
            exit = null
            app.capsule.resume()
        }
        flags.setQuitRequested(false)
        app.resumeAfterQuit()
    }

    private fun stopAll(app: MikaApp) {
        // 浮层挂在无障碍服务上,进程结束前也可能还活着:先当场拆掉,别等进程
        runCatching { app.capsule.stopNow() }
        // 来电待命的周期检查一并撤掉;重新打开 Mika 时按原授权再排上
        CallStandbyRecoveryJob.reconcile(app, authorized = false)
        runCatching { RuntimePreparer.stop(app) }
        // 每个远程渠道停下监听、停掉保活服务
        runCatching { app.channels.stopAll { app.stopService(Intent(app, it)) } }
        // 主动能力开着时不再读通知:请系统解绑监听,免得系统为了它把进程又拉起来
        runCatching { if (FeatureFlags.get(app).proactive()) app.proactive.pause() }
        // 主动能力关着、监听只为小应用的通知数据来源连着时,也一样请系统解绑
        runCatching { NoticeFeedListener.release(app) }
        runCatching { app.mcp.stopServer() }
        runCatching { app.chatGptSignIn.cancel() }
        runCatching { app.stopService(Intent(app, TaskService::class.java)) }
        runCatching { app.stopService(Intent(app, McpService::class.java)) }
        runCatching { app.stopService(Intent(app, SandboxService::class.java)) }
        runCatching { app.stopService(Intent(app, ChatGptSignInService::class.java)) }
    }

    /**
     * 用户又打开了 Mika:撤掉还没执行的退出,清掉退出标记,让胶囊和启动时略过的事(没结束的运行的善后、
     * 运行环境准备)照常。进程已经被结束、系统重新拉起来时走的也是这里。
     */
    fun resume(context: Context) {
        exit?.let(handler::removeCallbacks)
        exit = null
        val app = context.applicationContext as MikaApp
        val flags = FeatureFlags.get(app)
        if (!flags.quitRequested()) return
        flags.setQuitRequested(false)
        app.capsule.resume()
        app.resumeAfterQuit()
    }

    private fun scheduleExit(app: MikaApp, delayMs: Long, clearNotifications: Boolean, shouldExit: () -> Boolean = { true }) {
        exit?.let(handler::removeCallbacks)
        val r = Runnable {
            exit = null
            if (!shouldExit()) return@Runnable
            // 服务停下来时可能又发了一条「任务已中断」;收干净再走
            if (clearNotifications) app.getSystemService(NotificationManager::class.java)?.cancelAll()
            Process.killProcess(Process.myPid())
        }
        exit = r
        handler.postDelayed(r, delayMs)
    }

    /** 给停服务、写对话留一点时间;用户看上去是点了就退,不会有明显停顿。 */
    private const val EXIT_DELAY_MS = 800L

    /** 自动退出没人等着:多留几秒让任务的善后(对话、结果、定时账本)写完。 */
    private const val SCHEDULE_EXIT_DELAY_MS = 5_000L
}

/** 退出时把 Mika 的每一格任务([tasks])都用 [close] 收掉;某一格收不掉(已经没了)也接着收后面的。 */
internal fun <T> closeAllTasks(tasks: List<T>, close: (T) -> Unit) {
    tasks.forEach { runCatching { close(it) } }
}
