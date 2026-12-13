package com.wangzan101.mika.channel

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.enterForeground
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.task.TaskService

/**
 * 远程渠道的保活前台服务:只把渠道的长连接留在前台,任务照旧在 [TaskService] 里跑。
 * 每个渠道只给出登记 id、通知编号、关闭动作和三句通知文字;启停规则全在这里:
 * - 完全退出期间(quitRequested)既不响应通知上的「关闭」,也不留在前台,返回 START_NOT_STICKY,
 *   系统不会再把它拉起、通知不会挂着;
 * - 进不了前台、渠道没绑定或没打开([ChannelRuntime.sync] 为 false)时同样停下;
 * - 通知用应用统一的小图标和任务进度通知频道,点通知回到应用。
 */
abstract class ChannelKeepAliveService : Service() {
    /** [RemoteChannels] 里的渠道 id。 */
    protected abstract val channelId: String
    /** 和其它可能同时开着的前台服务错开的通知编号。 */
    protected abstract val notificationId: Int
    protected abstract val turnOffAction: String
    protected abstract val titleRes: Int
    protected abstract val bodyRes: Int
    protected abstract val turnOffRes: Int

    private val runtime: ChannelRuntime
        get() = checkNotNull((application as MikaApp).channels.runtimeFor(channelId)) { "Unregistered channel $channelId" }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TaskService.ensureChannels(this)
        val quitting = FeatureFlags.get(this).quitRequested()
        if (intent?.action == turnOffAction && !quitting) runtime.setEnabled(false)
        val foreground = enterForeground(
            notificationId,
            onFailure = { Log.w(TAG, "$channelId service could not enter the foreground", it) },
        ) { notification() }
        if (!foreground || FeatureFlags.get(this).quitRequested() || !runtime.sync()) {
            runtime.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runtime.stop()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val off = PendingIntent.getService(
            this,
            1,
            Intent(this, javaClass).setAction(turnOffAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, TaskService.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(titleRes))
            .setContentText(tr(bodyRes))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(TaskService.openApp(this))
            .addAction(Notification.Action.Builder(null, tr(turnOffRes), off).build())
            .build()
    }

    private companion object {
        const val TAG = "MikaChannelService"
    }
}
