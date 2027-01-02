package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.RoleCall
import com.wangzan101.mika.core.prompt.Prompts

/**
 * 一个工具都没调就收尾的回复,有没有把用户要办的事落下:前台的回话([com.wangzan101.mika.core.frontdesk.LlmBrain])和后台任务的回答
 * ([AgentLoop])共用同一套判断。看整段话的意思,由 [judge](轻量模型就行)判;判不出来当没问题,照常收下。
 */
class FollowThrough(
    private val judge: ChatModel,
    private val timeoutMs: Long? = null,
    private val log: (String) -> Unit = { RoleCall.log(it) },
) {
    enum class Gap {
        /** 说在做、这就去做,其实什么也没开始。 */
        Promised,
        /** 说自己没有能力、权限或工具所以做不了,其实试都没试。 */
        Refused,
    }

    suspend fun gap(request: String, reply: String): Gap? {
        if (reply.isBlank()) return null
        val input = "<request>\n$request\n</request>\n<reply>\n$reply\n</reply>"
        val verdict = RoleCall(judge, timeoutMs = timeoutMs, log = log).ask("follow_through", Prompts.role("follow_through"), input) { it }
            ?.trim()?.removePrefix("`")?.uppercase() ?: return null
        return when {
            verdict.startsWith("STARTED_NOTHING") -> Gap.Promised
            verdict.startsWith("REFUSED") -> Gap.Refused
            else -> null
        }
    }
}
