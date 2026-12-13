package com.wangzan101.mika.task

import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.RunOrigin

/**
 * 开跑时为定时任务、已授权的远程渠道任务、本机开关开着的界面任务、或「允许远程亮屏与解锁」开着的电脑任务(MCP)提供解锁；
 * 实际解锁时仍重新读取对应授权。子任务永远拿不到解锁授权。
 *
 * 渠道任务问的是「这个渠道能不能解锁」:[channelUnlock] 按渠道 id 返回该渠道复核 peer 授权的判定,
 * 渠道不支持解锁(或不认识)时返回 null。不按渠道 id 逐个写死。
 */
internal fun taskUnlockAuthorization(
    origin: RunOrigin,
    peer: ChannelPeer?,
    localUnlockEnabled: () -> Boolean = { false },
    remoteUnlockEnabled: () -> Boolean = { false },
    channelUnlock: (channelId: String) -> ((ChannelPeer) -> Boolean)?,
): (() -> Boolean)? = when {
    origin == RunOrigin.Trigger -> ({ true })
    origin == RunOrigin.Channel -> peer?.let { p ->
        channelUnlock(p.channelId)?.takeIf { it(p) }?.let { canUnlock -> { canUnlock(p) } }
    }
    origin == RunOrigin.Ui && localUnlockEnabled() -> ({ localUnlockEnabled() })
    // 电脑本来就能用 mika_unlock_device 按同一个开关解锁;交来的任务锁屏时照此自己解锁,不再停在「等待解锁」
    origin == RunOrigin.Mcp && remoteUnlockEnabled() -> ({ remoteUnlockEnabled() })
    else -> null
}
