package com.wangzan101.mika.channel

import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.core.run.sendOutcomeOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * `Channel.send` 的共用骨架,四个渠道都走它,各渠道只写「文字怎么发」「图片怎么发」:
 * - 现在发不了(没绑定、关了接收、这一方不收)直接记失败;
 * - 排队到真正调接口之间可能暂停或换绑,发之前在 IO 线程上再查一次([stillBound]),旧投递不发出去;
 * - 空白正文不发,算已送达;[afterText] 照常调(结果发出后删「正在思考」占位这类收尾),拿到的消息编号为 null;
 * - 抛出的异常按 [sendOutcomeOf] 定结局(服务端明确拒了算失败,别的 IO 异常算不确定);
 * - 每次发送记一行结局和耗时。
 *
 * [account]:现在能发给这一方的账号,发不了为 null。[sendImage] 自己返回结局:本地读图出错是肯定没发出去,记失败。
 */
suspend fun <A : Any, M> sendDelivery(
    delivery: Delivery,
    account: () -> A?,
    stillBound: (A) -> Boolean,
    log: (message: String, error: Exception?) -> Unit,
    sendImage: suspend (A, Delivery.Image) -> SendOutcome,
    /** 发一段文字,返回渠道给的消息编号(分成几条时是第一条的)。 */
    sendText: suspend (A, String) -> M?,
    afterText: suspend (A, M?) -> Unit = { _, _ -> },
): SendOutcome {
    val bound = account() ?: return SendOutcome.Failed
    return withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        var error: Exception? = null
        val outcome = try {
            if (!stillBound(bound)) SendOutcome.Failed
            else when (delivery) {
                is Delivery.Image -> sendImage(bound, delivery)
                is Delivery.Ask -> text(bound, delivery.text, sendText, afterText)
                is Delivery.Result -> text(bound, delivery.text, sendText, afterText)
                is Delivery.Notice -> text(bound, delivery.text, sendText, afterText)
                is Delivery.Progress -> text(bound, delivery.text, sendText, afterText)
            }
        } catch (e: Exception) {
            error = e
            sendOutcomeOf(e)
        }
        log("${delivery::class.simpleName} send $outcome in ${(System.nanoTime() - started) / 1_000_000} ms", error)
        outcome
    }
}

private suspend fun <A, M> text(
    account: A, text: String, send: suspend (A, String) -> M?, after: suspend (A, M?) -> Unit,
): SendOutcome {
    after(account, if (text.isNotBlank()) send(account, text) else null)
    return SendOutcome.Delivered
}

/** 发出去的图用的文件名:投递里的名字,没有就取地址最后一段,再没有按 [fallback]。 */
fun outboundImageName(image: Delivery.Image, fallback: String = "image.jpg"): String =
    image.name.ifBlank { image.uri.substringAfterLast('/') }.ifBlank { fallback }
