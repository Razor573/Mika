package com.wangzan101.mika.chat.ui

import androidx.compose.foundation.border
import androidx.compose.ui.platform.testTag
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.ui.components.DirectionalIcon
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.sandbox.SharedFile
import com.wangzan101.mika.task.ConfirmationCopy
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaCard
import com.wangzan101.mika.ui.components.cardSurface
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaSize
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.viewer.FileViewer
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voice.VoicePlayback
import kotlinx.coroutines.launch
import com.wangzan101.mika.settings.ui.StatusCopy
import com.wangzan101.mika.ui.MarkdownText

/**
 * 要你动手的几张卡片(接管、同意一次、暂停)上按钮落到哪件任务:聊天页自己的一问一答用 [of],
 * 正在办的一件事(按它的编号)由主聊天的问题卡给,点了只作用于那一件。
 */
internal class NeedOps(
    val cancel: () -> Unit, val resume: () -> Unit, val takeOver: () -> Unit, val handBack: () -> Unit,
    val finishedMyself: () -> Unit, val skip: () -> Unit, val approve: (Int) -> Unit, val decline: (Int) -> Unit,
    val approveForTask: (Int) -> Unit = approve,
) {
    companion object {
        fun of(vm: ChatViewModel) = NeedOps(vm::cancel, vm::resume, vm::takeOver, vm::handBack, vm::finishedMyself, vm::skip, vm::approve, vm::decline,
            vm::approveForTask)
    }
}

/** 接管、同意一次、暂停这三张卡片;[title] 给了就盖过默认标题(主聊天的问题卡带上这件事的名字)。其余状态不画。 */
@Composable
internal fun NeedStatusCard(status: ExchangeStatus, stage: Takeover.Stage, ops: NeedOps, title: String? = null) {
    when (status) {
        is ExchangeStatus.NeedsTakeover -> {
            val label = takeoverReasonLabel(status.reason)
            val heading = title ?: if (label != null) stringResource(R.string.takeover_title_reason, stringResource(label)) else stringResource(R.string.takeover_title)
            val handedOver = stage == Takeover.Stage.HandedOver
            val text = if (handedOver) stringResource(R.string.takeover_handed_over_hint) else status.message
            // 付款的商品、金额、地址单独成行:这张卡片就是付款前的确认
            val body = listOfNotNull(text, StatusCopy.paymentLines(status.item, status.amount, status.address)).joinToString("\n")
            NeedCard(heading, body, footer = if (LocalNeedInline.current) null else ({ TextLink(stringResource(R.string.action_cancel_task), ops.cancel) })) {
                if (handedOver) {
                    CardButton(stringResource(R.string.action_hand_back), primary = true, onClick = ops.handBack)
                    CardButton(stringResource(R.string.action_finished_myself), onClick = ops.finishedMyself)
                } else {
                    CardButton(stringResource(R.string.action_take_over), primary = true, onClick = ops.takeOver)
                    CardButton(stringResource(R.string.action_skip), onClick = ops.skip)
                }
            }
        }
        // 花钱的操作每次只同意这一次;其余([ExchangeStatus.NeedsConfirmation.taskWide])还能这次任务内同类都同意
        is ExchangeStatus.NeedsConfirmation -> {
            val scope = if (status.taskWide) stringResource(R.string.confirm_task_scope) else ConfirmationCopy.NOTE
            NeedCard(status.title, status.body, options = {
                Text(scope, style = MikaType.Caption, color = MikaTheme.colors.ink2)
            }) {
                CardButton(stringResource(R.string.chat_allow_once), primary = true, onClick = { ops.approve(status.key) })
                if (status.taskWide) CardButton(stringResource(R.string.confirm_allow_task), onClick = { ops.approveForTask(status.key) })
                CardButton(stringResource(R.string.chat_refuse), onClick = { ops.decline(status.key) })
            }
        }
        is ExchangeStatus.Paused -> NeedCard(if (LocalNeedInline.current) "" else title ?: stringResource(if (status.resumable || !status.needsYou) R.string.chat_paused else R.string.chat_waiting_for_you), status.why) {
            if (status.resumable) CardButton(stringResource(R.string.chat_continue), primary = true, onClick = ops.resume)
            if (!LocalNeedInline.current) CardButton(stringResource(R.string.action_cancel_task), onClick = ops.cancel)
        }
        else -> Unit
    }
}

@StringRes
fun takeoverReasonLabel(reason: String): Int? = when (reason) {
    "captcha" -> R.string.takeover_reason_captcha
    "login" -> R.string.takeover_reason_login
    "access_blocked" -> R.string.takeover_reason_access_blocked
    "payment" -> R.string.takeover_reason_payment
    "decision" -> R.string.takeover_reason_decision
    else -> null
}

/**
 * 一轮直接开跑的任务办完后的回话(和前台的回话同一种灰块,没有头、没有尾部按钮,短的贴字宽):办好了是回答,
 * 没办成是原因,停下是补上的交代(还在写时一行小字)。在办时不画:进度和要你处理的事都在任务卡片里([TaskCard])。
 * 长按整块回答弹菜单;复制、引用的只是回答的字。
 */
@Composable
internal fun TurnReply(
    status: ExchangeStatus,
    /** 回答的长按菜单认这一条用的(见 [MessageArea])。 */
    key: String,
    /** 回答里的 /workspace 引用卡片点开要走这个对话的工作区。 */
    conversationId: String?,
) {
    val text = when (status) {
        is ExchangeStatus.Done -> status.answer
        is ExchangeStatus.Failed -> status.reason
        is ExchangeStatus.Cancelled -> status.summary
        else -> null
    }
    if (status is ExchangeStatus.Cancelled && status.summarizing && text == null) {
        Text(
            StatusCopy.STOP_SUMMARIZING, Modifier.padding(start = 2.dp, bottom = ReplyGap),
            style = MikaType.Caption, color = MikaTheme.colors.ink3,
        )
        return
    }
    if (text.isNullOrBlank()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Box(Modifier.padding(bottom = ReplyGap)) {
        AnswerArea(key, text, Modifier.answerSurface()) {
            Column {
                VerificationNotice(status)
                MarkdownText(text, AnswerText.copy(color = MikaTheme.colors.ink))
                OutputRefs(text, conversationId) { item ->
                    val id = conversationId ?: return@OutputRefs
                    scope.launch { if (!AttachFiles.openSent(context, id, item.path)) Toast.makeText(context, AttachCopy.GONE, Toast.LENGTH_SHORT).show() }
                }
            }
        }
    }
}

/** 直接执行和前台汇报共用同一条核验提示，和正文分开，避免随正文一起复制。 */
@Composable
internal fun VerificationNotice(status: ExchangeStatus) {
    val line = (status as? ExchangeStatus.Done)?.unverifiedLine ?: return
    val c = MikaTheme.colors
    Row(
        Modifier.padding(bottom = 8.dp).background(c.warnSoft, MikaShapes.Chip).padding(10.dp).testTag("verification-notice"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MikaIcons.Exclaim, null, Modifier.size(16.dp), tint = c.warn)
        Text(line, style = MikaType.Caption, fontWeight = FontWeight.SemiBold, color = c.warn)
    }
}

/** 这一轮生成的音频:名字/稿子开头、时长、播放/停止;点整张卡播放,再点停止。 */
@Composable
internal fun GeneratedAudioCards(audios: List<com.wangzan101.mika.core.agent.GeneratedAudio>, vm: ChatViewModel, owner: String? = null) {
    val playback by vm.voice.collectAsState()
    val active by vm.playingFile.collectAsState()
    val c = MikaTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        audios.forEach { a ->
            val playing = active == ((owner ?: vm.ui.value.conversationId) to a.path) &&
                (playback is VoicePlayback.Playing || playback is VoicePlayback.Loading)
            Row(
                Modifier.fillMaxWidth().background(c.surface, MikaShapes.Card).border(1.dp, c.hair, MikaShapes.Card).clip(MikaShapes.Card)
                    .clickable(role = Role.Button) { if (playing) vm.stopSpeaking() else vm.playAudio(a.path, owner) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(36.dp).background(c.neutralSoft, FileTileShape), contentAlignment = Alignment.Center) {
                    Icon(if (playing) MikaIcons.Stop else MikaIcons.Sound, null, Modifier.size(20.dp), tint = c.ink)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        a.text?.lineSequence()?.firstOrNull()?.takeWhole(80)?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_audio),
                        style = FileName, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(
                            a.durationMs?.let { secondsLabel(it) },
                            stringResource(if (playing) R.string.chat_audio_stop else R.string.chat_audio_play),
                        ).joinToString(" · "),
                        style = FileMeta, color = if (playing) c.accent else c.ink3, maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 这一轮生成的视频:首帧封面、时长、点开用系统播放器。文件在 [owner] 那条对话的工作区里(null 为当前对话)。 */
@Composable
internal fun GeneratedVideoCards(videos: List<com.wangzan101.mika.core.agent.GeneratedVideo>, vm: ChatViewModel, owner: String? = null) {
    val c = MikaTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        videos.forEach { v ->
            val poster by produceState<android.graphics.Bitmap?>(null, v.path, owner) { value = vm.loadVideoPoster(v.path, owner) }
            Row(
                Modifier.fillMaxWidth().background(c.surface, MikaShapes.Card).border(1.dp, c.hair, MikaShapes.Card).clip(MikaShapes.Card)
                    .clickable(role = Role.Button) { vm.playVideo(v.path, owner) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(64.dp, 40.dp).background(c.neutralSoft, FileTileShape).clip(FileTileShape),
                    contentAlignment = Alignment.Center,
                ) {
                    val frame = poster
                    if (frame != null) Image(frame.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Icon(MikaIcons.Camera, null, Modifier.size(20.dp), tint = c.ink)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        v.prompt?.lineSequence()?.firstOrNull()?.takeWhole(80)?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.chat_video),
                        style = FileName, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(
                            v.durationMs?.let { secondsLabel(it) },
                            v.width.takeIf { it > 0 }?.let { w -> "$w×${v.height}" },
                            stringResource(R.string.chat_video_play),
                        ).joinToString(" · "),
                        style = FileMeta, color = c.ink3, maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun secondsLabel(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** 嵌入任务时复用任务卡的边框和内边距。 */
internal val LocalNeedInline = androidx.compose.runtime.staticCompositionLocalOf { false }

/** 主操作优先，长选项和授权范围按整行排版，文字允许换行。 */
@Composable
internal fun NeedCard(
    title: String,
    body: String,
    footer: (@Composable () -> Unit)? = null,
    options: (@Composable () -> Unit)? = null,
    buttons: (@Composable () -> Unit)? = null,
) {
    val c = MikaTheme.colors
    val inline = LocalNeedInline.current
    val container: @Composable (@Composable () -> Unit) -> Unit = { body ->
        if (inline) body() else MikaCard(Modifier.padding(top = 8.dp, bottom = 12.dp)) { body() }
    }
    container {
        Column(
            if (inline) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (title.isNotBlank()) Text(title, style = if (inline) MikaType.Caption else NeedTitle, color = c.warn, fontWeight = FontWeight.SemiBold)
            if (body.isNotBlank() && body != title) Text(body, style = CardBody, color = c.ink)
            options?.invoke()
            buttons?.invoke()
            footer?.let { Box(Modifier.padding(top = 10.dp).fillMaxWidth(), contentAlignment = Alignment.Center) { it() } }
        }
    }
}

@Composable
internal fun CardButton(text: String, primary: Boolean = false, onClick: () -> Unit) {
    MikaButton(
        text, onClick, Modifier.fillMaxWidth(),
        kind = if (primary) ButtonKind.Primary else ButtonKind.Tonal, size = ButtonSize.Medium, maxLines = Int.MAX_VALUE,
    )
}

@Composable
internal fun TextLink(text: String, onClick: () -> Unit) {
    Text(text, Modifier.clip(MikaShapes.Pill).clickable(onClick = onClick).padding(4.dp), style = MikaType.Caption, color = MikaTheme.colors.ink3)
}

/** 任务交给用户的文件:小卡片,名字、大小,存到了手机的再写存放处;点了能看的在 App 里打开([FileViewer]),其余交给系统里能打开它的 App。 */
@Composable
internal fun FileCards(files: List<SharedFile>) {
    val context = LocalContext.current
    val c = MikaTheme.colors
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (f in files) {
            Row(
                Modifier.fillMaxWidth().background(c.surface, MikaShapes.Card).border(1.dp, c.hair, MikaShapes.Card).clip(MikaShapes.Card)
                    .clickable(onClickLabel = stringResource(R.string.chat_open), role = Role.Button) { openShared(context, f) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(36.dp).background(c.neutralSoft, FileTileShape), contentAlignment = Alignment.Center) {
                    Icon(MikaIcons.Doc, null, Modifier.size(20.dp), tint = c.ink)
                }
                Column(Modifier.weight(1f)) {
                    val ext = f.name.substringAfterLast('.', "").takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }
                    Row {
                        Text(if (ext == null) f.name else f.name.dropLast(ext.length + 1), Modifier.weight(1f, fill = false),
                            style = FileName, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (ext != null) Text(".$ext", style = FileName, color = c.ink, maxLines = 1)
                    }
                    Text(
                        // 放在对话里的(没存到手机)只写大小
                        listOf(ChatViewModel.sizeLabel(f.size), f.savedAs.substringBeforeLast('/', "")).filter { it.isNotEmpty() }.joinToString(" · "),
                        style = FileMeta, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                DirectionalIcon(MikaIcons.Chevron, null, Modifier.size(MikaSize.SmallIcon), tint = c.ink3)
            }
        }
    }
}

private fun openShared(context: Context, f: SharedFile) = FileViewer.open(context, Uri.parse(f.uri), f.name)

// ---------- 输入栏 ----------
