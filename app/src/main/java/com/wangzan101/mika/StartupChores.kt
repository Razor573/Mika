package com.wangzan101.mika

import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.web.WebFiles
import com.wangzan101.mika.diag.MikaLog
import com.wangzan101.mika.media.ChatMedia
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 启动时的一件后台杂务:清上次进程留下的东西、做一次性的整理。在 [dispatcher] 上跑。 */
internal class StartupChore(val dispatcher: CoroutineDispatcher, val run: suspend () -> Unit)

/** 在 [scope] 里各自起一个协程跑 [chores]:每件在自己的调度器上、互不等待,一件失败不影响别的。 */
internal fun runStartupChores(scope: CoroutineScope, chores: List<StartupChore>) {
    for (chore in chores) scope.launch(chore.dispatcher) { runCatching { chore.run() } }
}

/** 启动时要跑的杂务;每件各自起一个协程。 */
internal fun MikaApp.startupChores(): List<StartupChore> {
    val io = Dispatchers.IO
    val default = Dispatchers.Default
    return listOf(
        // 这几件原来就在同一个协程里先后做,保持在一起
        StartupChore(io) {
            // 上次进程在复制或绑定分享草稿途中退出时留下的临时文件;目录至多保留一份有效草稿。正在导入的附件它会留着。
            runCatching { sharedDrafts.cleanup() }
            // 放在后台做的一次性迁移(登记表见 Migrations)。现在只有一件:个人助手已退役,它的长期主对话搬成侧栏里一条普通对话
            for (m in Migrations.at(Migrations.Stage.Chore)) runCatching { m.run!!(this) }
                .onFailure { MikaLog.w("MikaImport", "Could not run ${m.name}", it) }
            runCatching { updateMirrors.ensureLoaded() }
            runCatching { com.wangzan101.mika.task.AndroidDeviceFiles.cleanupStaging(SandboxDirs(this)) }
                .onFailure { MikaLog.w("MikaImport", "Could not clean device import staging", it) }
            // 离线语音包:上次没下完的 staging、旧版本、清单里已没有的包
            runCatching {
                // 和语音目录用同一份存放和清单(见 VoiceModelEnvironment)
                val voice = com.wangzan101.mika.voice.model.VoiceModelEnvironment.get(this)
                val packs = voice.voicePacks
                if (packs != null) {
                    val catalog = voice.voicePackCatalog!!()
                    packs.cleanup(catalog)
                    // 上次在提交和写进语音目录之间被杀:文件装着、目录里没有模型,补上
                    com.wangzan101.mika.voice.ondevice.VoicePackInstaller.restoreInstalled(catalog, packs, voice.catalog)
                }
            }.onFailure { MikaLog.w("MikaVoice", "Could not clean voice packs", it) }
        },
        // 上次存下载、相册、音乐库、影片库、分享副本写到一半被杀留下的空壳条目
        StartupChore(default) { com.wangzan101.mika.media.MediaStoreWriter.cleanAllPending(this) },
        // 上次进程留下的网页上传副本
        StartupChore(default) { WebFiles.clearStale(this, SandboxDirs(this).gate) },
        // 上次进程留下的视频播放副本
        StartupChore(io) { File(cacheDir, ChatMedia.VIDEO_PLAY_DIR).deleteRecursively() },
        // 上次进程下载到一半的生成视频
        StartupChore(io) { File(cacheDir, com.wangzan101.mika.media.AndroidVideoGenerationPort.CACHE_DIR).deleteRecursively() },
        // 上次通话中进程被杀留下的录音临时文件(两路原始音频未加密)
        StartupChore(io) { com.wangzan101.mika.calls.CallRecordings.cleanupTemp(File(filesDir, "call-recordings")) },
        // 上次导出或导入备份做到一半进程被杀留下的暂存目录(里面是解开的明文:服务商 Key、偏好)
        StartupChore(io) { com.wangzan101.mika.backup.BackupEngine.cleanStaleSpool(cacheDir) },
        // 更新已经装上后,关于页下好的安装包
        StartupChore(io) { apkUpdater.dropInstalled() },
    )
}
