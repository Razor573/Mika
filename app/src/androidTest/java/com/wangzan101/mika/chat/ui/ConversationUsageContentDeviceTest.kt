package com.wangzan101.mika.chat.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.model.usage.RequestComposition
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.settings.ensureConfig
import com.wangzan101.mika.ui.theme.MikaTheme
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * 用量面板正文:选了主模型时显示当前模型和它服务商的余额,「查看 Token 用量」点掉既关面板又发跳转;
 * 本对话单独指定了主模型时显示的是这个对话自己的模型。
 */
@RunWith(AndroidJUnit4::class)
class ConversationUsageContentDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
    private val dismissed = AtomicBoolean(false)
    private val opened = AtomicBoolean(false)

    private fun store(): ProviderStore {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return ProviderStore(tmp.root, AesGcmKeyCipher { key })
    }

    /** 连上一家只挂一个模型的服务商;返回 (服务商, 模型配置 id)。 */
    private fun ProviderStore.oneModel(name: String, host: String, model: String): Pair<Provider, String> {
        val p = connect(name, ProviderConfig.Kind.OpenAiCompat, "https://$host.test/v1", "key", listOf(ListedModel(model)))
        return p to ensureConfig(p.id, model, caps)!!
    }

    @Test fun chatWindowAndManualFoldFollowOnlyTheSelectedConversation() {
        val conversations = ConversationStore.shared(InstrumentationRegistry.getInstrumentation().targetContext)
        val first = conversations.newConversation()
        val second = conversations.newConversation()
        val id = mutableStateOf<String?>(first)
        val snapshot = RequestComposition("chat", 1, 8000, 100, 1900, 0, 0, 0)
        val providers = store()
        try {
            repeat(4) { i ->
                conversations.append(first, Turn("question $i", "字".repeat(800), "desk", runId = "r$i"))
            }
            val original = conversations.turns(first)
            conversations.meter(first).request(snapshot, desk = true)
            conversations.meter(first).request(snapshot.copy(dialogue = 7100))
            conversations.meter(second).request(snapshot.copy(window = 0), desk = true)
            // 磁盘流和按钮异步回写都会换布局。由测试逐帧推进,避免测试时钟在测量期间再推进一帧。
            compose.mainClock.autoAdvance = false
            compose.setContent {
                MikaTheme(dark = false) {
                    id.value?.let { current ->
                        Column {
                            ChatContextPercent(current, conversations, desk = true)
                            key(current) { ConversationUsageContent(current, {}, {}, providers, desk = true) }
                        }
                    }
                }
            }
            fun waitFor(text: String) = compose.waitUntil(10_000) {
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
            waitFor("25%")
            waitFor("压缩聊天上下文")
            compose.onNodeWithTag("chat-context-percent").assertTextEquals("25%")
            compose.onNodeWithTag("chat-fold").assertIsDisplayed().performClick()
            waitFor("已保存，下次聊天请求生效。")
            assertTrue(conversations.deskHistory(first).second == 2)
            assertTrue(conversations.turns(first) == original)
            compose.runOnIdle { id.value = second }
            waitFor("压缩聊天上下文")
            compose.onNodeWithTag("chat-context-percent").assertDoesNotExist()
            compose.onNodeWithTag("chat-fold-result").assertDoesNotExist()
            compose.onNodeWithTag("chat-fold").performClick()
            waitFor("暂时没有可继续压缩的历史。")
            assertTrue(conversations.deskHistory(second).second == 0)
        } finally {
            // 先退出页面并停掉用量订阅,避免删测试记录时触发下一帧布局。
            compose.runOnIdle { id.value = null }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.mainClock.autoAdvance = true
            conversations.delete(first)
            conversations.delete(second)
        }
    }

    private fun show(store: ProviderStore?) {
        compose.setContent {
            MikaTheme(dark = false) {
                ConversationUsageContent(null, onDismiss = { dismissed.set(true) }, onOpenUsage = { opened.set(true) }, store = store)
            }
        }
    }

    @Test
    fun selectedMainModelShowsItsProviderAllowanceAndTheLinkJumpsToUsage() {
        val s = store()
        val provider = s.connect("测试服务商", ProviderConfig.Kind.OpenAiCompat, "https://example.test/v1", "key-1",
            listOf(ListedModel("m-x")))
        assertTrue(s.use(ModelRole.Main, provider.id, "m-x", caps))
        show(s)
        compose.onNodeWithText("当前模型").assertIsDisplayed()
        compose.onNodeWithText("测试服务商").assertIsDisplayed()
        // 临时目录里的服务商地址接不上余额查询:如实标「未接入额度查询」,不猜一个数
        compose.onNodeWithText("未接入额度查询").assertIsDisplayed()
        compose.onNodeWithTag("conversation-usage-open-detail").assertIsDisplayed().performClick()
        assertTrue(dismissed.get())
        assertTrue(opened.get())
    }

    @Test
    fun conversationOverrideShowsTheConversationsOwnModelNotTheGlobalOne() {
        val s = store()
        val global = s.oneModel("全局服务商", "global", "m-x").first
        assertTrue(s.use(ModelRole.Main, global.id, "m-x", caps))
        val ownConfig = s.oneModel("本对话服务商", "own", "m-y").second
        val override = mutableStateOf<ModelChoice?>(null)
        compose.setContent {
            MikaTheme(dark = false) {
                ConversationUsageContent(null, onDismiss = {}, onOpenUsage = {}, store = s, mainOverride = override.value)
            }
        }

        // 跟随全局:显示全局主模型和它的服务商
        compose.onNodeWithText("m-x").assertIsDisplayed()
        compose.onNodeWithText("全局服务商").assertIsDisplayed()
        // 本对话在主模型入口里单独指定了 m-y:面板跟着换成它和它的服务商,全局那家不再出现
        compose.runOnIdle { override.value = ModelChoice.Model(ownConfig) }
        compose.onNodeWithText("m-y").assertIsDisplayed()
        compose.onNodeWithText("本对话服务商").assertIsDisplayed()
        compose.onNodeWithText("m-x").assertDoesNotExist()
        compose.onNodeWithText("全局服务商").assertDoesNotExist()
    }

    @Test
    fun withoutAMainModelTheSectionHidesButTheUsageLinkStays() {
        show(store())
        compose.onNodeWithText("当前模型").assertDoesNotExist()
        compose.onNodeWithTag("conversation-usage-open-detail").assertIsDisplayed()
    }
}
