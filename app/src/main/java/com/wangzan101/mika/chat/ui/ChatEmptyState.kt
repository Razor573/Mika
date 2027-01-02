package com.wangzan101.mika.chat.ui

import androidx.compose.foundation.layout.fillMaxWidth
import com.wangzan101.mika.ui.components.MikaLogo
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaType
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalTime

/**
 * 空对话:顶栏和输入框之间上下左右居中,两行问候(按时段的「早上好」和「想让 Mika 做什么？」),下面三条示例。
 * 示例是整行按钮、灰色线条小图标,整页没有彩色;推广排前面,点过的以后让给案例库。
 * 键盘弹起时示例收起,输入框上方只剩问候。点示例把提示词填进输入框。
 * 项目内优先呈现项目名称与共享说明。推荐和 Skydive 入口都不抢输入栏的主操作。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmptyState(
    conversation: String?,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
    /** 输入框此刻有焦点:失焦的那一刻示例就回来,不等收键盘的动画放完。 */
    fieldFocused: Boolean = false,
    onSkydive: (() -> Unit)? = null,
    projectName: String? = null,
    onPick: (RecommendedTask) -> Unit,
) {
    val c = MikaTheme.colors
    val context = LocalContext.current
    val hour = remember(conversation) { LocalTime.now().hour }
    // 每次打开一个空对话换一组
    val seed = remember(conversation) { System.nanoTime() }
    val ideas by produceState(emptyList<Idea>(), seed) {
        value = withContext(Dispatchers.IO) { loadEmptyIdeas(context, kotlin.random.Random(seed)) }
    }
    // 键盘动画的目标高度:开始收起时它先变 0(焦点还在),示例跟着这一刻回来,和收键盘的动画一起放
    val keyboardStaying = WindowInsets.imeAnimationTarget.getBottom(LocalDensity.current) > 0
    val typing = fieldFocused && keyboardStaying
    Column(
        modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!typing) MikaLogo(54.dp, Modifier.padding(bottom = 16.dp))
        Text(projectName ?: ChatCopy.greeting(hour), style = EmptyGreeting, color = c.ink,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(if (projectName == null) ChatCopy.EMPTY_PROMPT else stringResource(R.string.drawer_project_new_desc),
            Modifier.padding(top = 8.dp), style = MikaType.Body, color = c.ink2, textAlign = TextAlign.Center)
        AnimatedVisibility(
            visible = !typing && ideas.isNotEmpty(),
            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(240, easing = MikaMotion.Decelerate)) + expandVertically(tween(320, easing = MikaMotion.Decelerate)),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(160)) + shrinkVertically(tween(320, easing = MikaMotion.Decelerate)),
        ) {
            Column(
                Modifier.padding(top = 26.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ideas.forEach { idea ->
                    IdeaChip(idea) {
                        idea.promoId?.let { PromoSeen.mark(context, it) }
                        onPick(idea.task)
                    }
                }
                if (onSkydive != null) {
                    val fresh = remember(conversation) { SKYDIVE_PROMO !in PromoSeen.all(context) }
                    Spacer(Modifier.height(8.dp))
                    SkydiveChip(fresh) {
                        PromoSeen.mark(context, SKYDIVE_PROMO)
                        onSkydive()
                    }
                }
            }
        }
    }
}

/** 一条示例:整行按钮,左边灰色线条小图标,两行放不下就省略。 */
@Composable
private fun IdeaChip(idea: Idea, onClick: () -> Unit) {
    val c = MikaTheme.colors
    val shape = RoundedCornerShape(15.dp)
    Row(
        Modifier.widthIn(max = 340.dp).fillMaxWidth().heightIn(min = 50.dp).clip(shape)
            .border(1.dp, c.hair, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 12.dp, end = 15.dp, top = 8.dp, bottom = 8.dp)
            .testTag("empty-idea"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(idea.icon, null, Modifier.size(20.dp), tint = c.ink2)
        Spacer(Modifier.width(8.dp))
        Text(idea.task.title, Modifier.weight(1f), style = MikaType.Body, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(MikaIcons.Chevron, null, Modifier.size(15.dp), tint = c.ink3)
    }
}

private const val SKYDIVE_PROMO = "skydive-entry"

/** Skydive 入口:浅色胶囊,左边手指图标,没点过时末尾一个小「新」字。 */
@Composable
private fun SkydiveChip(fresh: Boolean, onClick: () -> Unit) {
    val c = MikaTheme.colors
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.widthIn(max = 340.dp).heightIn(min = 40.dp)
            .clip(shape).background(c.fill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 13.dp, end = 16.dp, top = 9.dp, bottom = 9.dp)
            .testTag("empty-skydive"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MikaIcons.TouchControl, null, Modifier.size(17.dp), tint = c.ink2)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.skydive_entry), style = EmptyIdeaText.copy(fontWeight = FontWeight.Medium), color = c.ink2,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (fresh) {
            Spacer(Modifier.width(7.dp))
            Text(stringResource(R.string.skydive_entry_new), style = MikaType.Hint.copy(fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold),
                color = c.ink, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(c.bg).padding(horizontal = 5.dp, vertical = 1.dp))
        }
    }
}

// ---------- 一问一答 ----------
