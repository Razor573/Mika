package com.wangzan101.mika.settings.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置子页的上一层:顶栏返回按钮和系统返回键共用 [parent] 这一张表。
 * 以前两处各写一套,插件、清单和工作流在返回时跳过了上一层,直接回到设置首页。
 */
class SettingsNavigationTest {
    /** 从别处直接打开的页(侧栏的常用任务、修复里的手机操作、暂停提示的暂停页):返回回到原处,不先退到设置首页;往里点的下一层照常一层层回。 */
    @Test
    fun aPageOpenedDirectlyReturnsToWhereItWasOpenedFrom() {
        for (page in listOf(SettingsPage.Recommendations, SettingsPage.PhoneOps, SettingsPage.Pause)) {
            assertEquals("$page 直接打开时返回离开设置", null, page.backTo(page))
            assertEquals("$page 从设置首页进来时回首页", SettingsPage.Home, page.backTo(null))
        }
        assertEquals(SettingsPage.Recommendations, SettingsPage.Workflows.backTo(SettingsPage.Recommendations))
    }

    /** 设置里跨分支跳过去的页(内置助手 › root → 高级 › root),返回回到跳出的那页,不退到 parent 那一支。 */
    @Test
    fun aPageJumpedToReturnsToWhereTheJumpStarted() {
        val jump = SettingsJump(SettingsPage.Helper, SettingsPage.Root)
        assertEquals(SettingsPage.Helper, SettingsPage.Root.backTo(null, jump))
        assertEquals(SettingsPage.Advanced, SettingsPage.Root.backTo(null))
        assertEquals(SettingsPage.PhoneOps, SettingsPage.Helper.backTo(null, jump))
    }

    @Test
    fun subPagesReturnToThePageTheyCameFrom() {
        assertEquals(SettingsPage.Home, SettingsPage.Home.parent())

        for (page in listOf(
            SettingsPage.Advanced, SettingsPage.AppAccess, SettingsPage.PhoneOps,
            SettingsPage.Calls, SettingsPage.MessagingChannels, SettingsPage.DuringWork, SettingsPage.Capsule,
            SettingsPage.Language, SettingsPage.Notifications, SettingsPage.Recommendations,
            SettingsPage.Proactive, SettingsPage.Backup, SettingsPage.Pause,
        )) assertEquals("$page 应返回设置首页", SettingsPage.Home, page.parent())

        for (page in listOf(
            SettingsPage.Wechat, SettingsPage.Telegram, SettingsPage.Discord, SettingsPage.Slack,
        )) assertEquals("$page 应返回消息渠道", SettingsPage.MessagingChannels, page.parent())

        assertEquals(SettingsPage.DuringWork, SettingsPage.DuringWorkAdvanced.parent())
        assertEquals(SettingsPage.DuringWorkAdvanced, SettingsPage.AppPace.parent())
        assertEquals(SettingsPage.DuringWork, SettingsPage.UsageLimits.parent())
        assertEquals(SettingsPage.Capsule, SettingsPage.CapsuleEntries.parent())
        assertEquals(SettingsPage.Recommendations, SettingsPage.Checklists.parent())
        assertEquals(SettingsPage.Recommendations, SettingsPage.Workflows.parent())

        for (page in listOf(
            SettingsPage.Sandbox, SettingsPage.Plugins, SettingsPage.SelfCheck,
            SettingsPage.Root, SettingsPage.Developer,
        )) assertEquals("$page 应返回高级", SettingsPage.Advanced, page.parent())
        // 连接电脑(远程)、MCP 服务器(能力)都在设置首页上,返回设置首页
        assertEquals(SettingsPage.Home, SettingsPage.ComputerAccess.parent())
        assertEquals(SettingsPage.Home, SettingsPage.McpServers.parent())

        // 用户平时会找的放回各自的页:网页搜索在首页,文件夹在手机操作,环境变量在插件
        assertEquals(SettingsPage.Home, SettingsPage.WebSearch.parent())
        assertEquals(SettingsPage.PhoneOps, SettingsPage.DeviceDirectories.parent())
        assertEquals(SettingsPage.PhoneOps, SettingsPage.Helper.parent())
        assertEquals(SettingsPage.Plugins, SettingsPage.EnvVars.parent())
        assertEquals(SettingsPage.Developer, SettingsPage.RunStats.parent())
    }

    /** 每一页都能顺着上一层回到设置首页,没有环,也不会卡在中间。 */
    @Test
    fun everyPageReachesHomeWithoutCycles() {
        for (page in SettingsPage.entries) {
            var current = page
            val seen = mutableSetOf<SettingsPage>()
            while (current != SettingsPage.Home) {
                assertTrue("$page 的返回链有环:$seen", seen.add(current))
                current = current.parent()
            }
        }
    }
}
