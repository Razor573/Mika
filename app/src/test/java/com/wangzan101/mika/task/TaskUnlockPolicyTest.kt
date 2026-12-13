package com.wangzan101.mika.task

import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.telegram.TelegramChannel
import com.wangzan101.mika.wechat.WechatChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskUnlockPolicyTest {
    private val peer = ChannelPeer(WechatChannel.ID, "owner", "thread")

    /** 只有 [unlocking] 里的渠道声明能解锁,判定交给 [check];别的渠道一律 null。 */
    private fun channels(vararg unlocking: String, check: (ChannelPeer) -> Boolean): (String) -> ((ChannelPeer) -> Boolean)? =
        { id -> check.takeIf { id in unlocking } }

    private val noChannel: (String) -> ((ChannelPeer) -> Boolean)? = { error("must not ask any channel") }

    @Test fun scheduledTasksKeepUnlockWithoutResolvingAnyChannel() {
        val authorized = taskUnlockAuthorization(RunOrigin.Trigger, null, channelUnlock = noChannel)
        assertTrue(requireNotNull(authorized).invoke())
    }

    @Test fun otherTaskOriginsCannotUseChannelPermission() {
        for (origin in listOf(RunOrigin.Ui, RunOrigin.Mcp, RunOrigin.Child)) {
            assertNull(taskUnlockAuthorization(origin, peer, channelUnlock = noChannel))
        }
    }

    @Test fun channelsThatDoNotDeclareUnlockNeverReadPermission() {
        val canUnlock = channels(WechatChannel.ID) { error("only the declaring channel may be asked") }
        for (candidate in listOf(null, peer.copy(channelId = "local"), peer.copy(channelId = "mcp"), peer.copy(channelId = "other"))) {
            assertNull(taskUnlockAuthorization(RunOrigin.Channel, candidate, channelUnlock = canUnlock))
        }
    }

    /** 能否解锁看渠道自己的声明,不看渠道 id 是不是某几个写死的值:任何声明了的渠道都按自己的授权走。 */
    @Test fun anyDeclaringChannelAuthorizesByItsOwnPermission() {
        for (id in listOf(WechatChannel.ID, TelegramChannel.ID, "future-channel")) {
            val channelPeer = ChannelPeer(id, "owner", "thread")
            val checked = mutableListOf<ChannelPeer>()
            val authorized = taskUnlockAuthorization(RunOrigin.Channel, channelPeer,
                channelUnlock = channels(id) { checked += it; true })
            assertTrue(requireNotNull(authorized).invoke())
            assertEquals(listOf(channelPeer, channelPeer), checked)
        }
    }

    @Test fun grantingPermissionLaterDoesNotChangeAManualWaitIntoAnUnlockAttempt() {
        var allowed = false
        var checks = 0
        val canUnlock = channels(WechatChannel.ID) { checks++; allowed }
        val waitingTask = taskUnlockAuthorization(RunOrigin.Channel, peer, channelUnlock = canUnlock)
        assertNull(waitingTask)
        assertEquals(1, checks)

        allowed = true
        assertNull(waitingTask)
        assertEquals(1, checks)
        val nextTask = taskUnlockAuthorization(RunOrigin.Channel, peer, channelUnlock = canUnlock)
        assertTrue(requireNotNull(nextTask).invoke())
    }

    /** Ui 任务跟着本机开关走:判定 lambda 每次调用都重查,不缓存开跑那一刻的值。 */
    @Test fun uiTasksFollowTheLocalUnlockSwitchInRealTime() {
        var on = true
        var checks = 0
        val authorized = requireNotNull(taskUnlockAuthorization(RunOrigin.Ui, null, localUnlockEnabled = {
            checks++
            on
        }, channelUnlock = noChannel))
        assertTrue(authorized())
        on = false
        assertFalse(authorized())
        on = true
        assertTrue(authorized())
        assertEquals(4, checks)
    }

    /** Mcp 任务只跟远程开关走:本机开关开着也不算;远程开关开着时判定每次重查。 */
    @Test fun mcpTasksFollowTheRemoteUnlockSwitch() {
        assertNull(taskUnlockAuthorization(RunOrigin.Mcp, null, localUnlockEnabled = { true },
            remoteUnlockEnabled = { false }, channelUnlock = noChannel))
        var on = true
        val authorized = requireNotNull(taskUnlockAuthorization(RunOrigin.Mcp, null,
            remoteUnlockEnabled = { on }, channelUnlock = noChannel))
        assertTrue(authorized())
        on = false
        assertFalse(authorized())
    }

    @Test fun childTasksStayUnauthorizedWhateverTheSwitchesSay() {
        assertNull(taskUnlockAuthorization(RunOrigin.Child, null, localUnlockEnabled = { true },
            remoteUnlockEnabled = { true }, channelUnlock = noChannel))
    }

    @Test fun authorizedChannelTaskRechecksItsPeerAfterPermissionIsRevoked() {
        for (channelPeer in listOf(peer, ChannelPeer(TelegramChannel.ID, "12345", "12345"))) {
            var allowed = true
            val checkedPeers = mutableListOf<ChannelPeer?>()
            val authorized = requireNotNull(taskUnlockAuthorization(RunOrigin.Channel, channelPeer,
                channelUnlock = channels(channelPeer.channelId) { checkedPeers += it; allowed }))
            assertEquals(listOf(channelPeer), checkedPeers)
            assertTrue(authorized())

            allowed = false
            assertFalse(authorized())
            assertEquals(listOf(channelPeer, channelPeer, channelPeer), checkedPeers)
        }
    }
}
