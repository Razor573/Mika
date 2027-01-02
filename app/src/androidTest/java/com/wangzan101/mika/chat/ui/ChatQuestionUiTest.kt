package com.wangzan101.mika.chat.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.frontdesk.DeskNeed
import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import com.wangzan101.mika.core.frontdesk.DeskTaskView
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.RecommendedTaskStore
import com.wangzan101.mika.takeover.Takeover
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 多任务回答的草稿与普通消息隔离，过期问题不可继续发送。 */
@RunWith(AndroidJUnit4::class)
class ChatQuestionUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) {}
        override fun cancelIn(conversationId: String) {}
        override fun resumeIn(conversationId: String) {}
        override fun takeOverIn(conversationId: String) {}
        override fun handBackIn(conversationId: String) {}
        override fun finishedMyselfIn(conversationId: String) {}
        override fun skipIn(conversationId: String) {}
        override fun answerIn(conversationId: String, text: String) {}
        override fun approveIn(conversationId: String, key: Int) {}
        override fun declineIn(conversationId: String, key: Int) {}
    }

    private fun show(): ChatViewModel {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConversationStore(File(context.cacheDir, "chat-question-test-" + UUID.randomUUID()))
        val recommendations = RecommendedTaskStore(File(context.cacheDir, "recommendations-" + UUID.randomUUID()))
        recommendations.ensureLoaded { ChatCopy.recommendationSeeds() }
        val vm = ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
            sandboxReady = MutableStateFlow(true),
        )
        compose.setContent {
            ChatScreen(
                vm, Prerequisites.Check(emptyList()), MutableStateFlow<Bitmap?>(null), MutableStateFlow(false),
                reduceMotion = true, onOpenDrawer = {}, openSettings = {}, recommendations = recommendations,
            )
        }
        compose.waitForIdle()
        return vm
    }

    @Test fun switchQuestionsWithoutLosingOrSendingTheChatDraft() {
        val vm = show()
        val rail = DeskTaskView("rail", "车次", DeskTaskPhase.NeedsYou, "几点出发？", null, need = DeskNeed("几点出发？"))
        val hotel = DeskTaskView("hotel", "酒店", DeskTaskPhase.NeedsYou, "每晚预算？", null, need = DeskNeed("每晚预算？"))
        val dispatch = Exchange("出差安排", emptyList(), ExchangeStatus.Done("", null), true,
            deskReply = "收到", deskTasks = listOf("rail", "hotel"))
        compose.runOnIdle {
            vm.session._ui.value = ChatUi(conversationId = "trip", exchanges = listOf(dispatch),
                deskTasks = listOf(rail, hotel), input = "普通草稿")
        }
        compose.onNodeWithTag("desk-stop-all").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithTag("desk-pill").performClick()
        compose.onNodeWithText("车次\n几点出发？").performClick()
        val field = compose.onNodeWithTag("composer-field")
        compose.onNodeWithText("正在回答 · 车次\n几点出发？").assertExists()
        field.performTextReplacement("十点前")
        compose.onNodeWithText("切换问题").performClick()
        compose.onNodeWithText("酒店\n每晚预算？").performClick()
        field.assertTextEquals("")
        field.performTextReplacement("500")
        compose.onNodeWithText("切换问题").performClick()
        compose.onNodeWithText("车次\n几点出发？").performClick()
        field.assertTextEquals("十点前")
        compose.runOnIdle {
            vm.session._ui.value = vm.ui.value.copy(deskTasks = listOf(rail.copy(need = DeskNeed("坐几等座？")), hotel))
        }
        compose.onNodeWithText("问题已更新或结束，回答未发送。").assertExists()
        compose.onNodeWithContentDescription("发送").assertIsNotEnabled()
        field.assertTextEquals("十点前")
        compose.onNodeWithTag("answer-close").performClick()
        field.assertTextEquals("普通草稿")
    }
}
