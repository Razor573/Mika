package com.wangzan101.mika.channel

import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.diag.MikaLog
import com.wangzan101.mika.settings.KeyCipher
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 渠道收件账本,四个渠道同一套口径:[pending] 是记下了、还没交成任务的消息,[acknowledged] 是已处理的消息编号
 * (按确认先后留最近 [MAX_ACKNOWLEDGED] 个,游标回退、重连补收、进程恢复时不会把同一条再登记一次)。
 *
 * 它只是值:各渠道的存档(`state.json`)里照旧是 `pending`、`acknowledgedMessages` 两列,和协议游标在同一个文件里、
 * 同一次原子落盘;存档把这两列交给这里算出下一个状态,再连同自己的游标一起写盘。
 */
data class ChannelLedger(
    val pending: List<PendingChannelMessage> = emptyList(),
    val acknowledged: List<String> = emptyList(),
) {
    /** 这条消息记过了(待处理或已处理)。 */
    fun has(messageId: String): Boolean = messageId in acknowledged || pending.any { it.messageId == messageId }

    /** 记一条待处理;[alsoHandled] 是随它一起算处理过的编号(Telegram 同一个相册的其余几条)。 */
    fun journal(entry: PendingChannelMessage, alsoHandled: List<String> = emptyList()): ChannelLedger =
        copy(pending = pending + entry, acknowledged = acknowledgedWith(alsoHandled))

    /** [ids] 都已确认且不在待处理里:再确认一次什么也不会变,不用写盘。 */
    fun settled(ids: List<String>): Boolean = ids.all { id -> id in acknowledged && pending.none { it.messageId == id } }

    /** 确认 [ids]:从待处理里去掉,挪到已处理的最后。 */
    fun acknowledge(ids: List<String>): ChannelLedger =
        copy(pending = pending.filterNot { it.messageId in ids }, acknowledged = acknowledgedWith(ids))

    private fun acknowledgedWith(ids: List<String>): List<String> =
        if (ids.isEmpty()) acknowledged else (acknowledged.filterNot { it in ids } + ids).takeLast(MAX_ACKNOWLEDGED)

    companion object {
        const val MAX_ACKNOWLEDGED = 512
    }
}

/**
 * 渠道目录里的两份文件,四个渠道同名同格式:`account.enc`(账号凭证,加密)和 `state.json`(账本与协议游标,明文 JSON)。
 * 都是原子落盘并刷到存储。[json] 由各渠道给(各自的默认值写不写不一样,旧文件照常能读)。
 */
class ChannelFiles(private val dir: File, private val cipher: KeyCipher, private val json: Json) {
    private val accountFile get() = File(dir, "account.enc")
    private val stateFile get() = File(dir, "state.json")

    init {
        // 解锁改由「手机操作」统一开关管，旧版单渠道授权文件不再使用
        runCatching { File(dir, "unlock.json").delete() }
    }

    /** 没有文件、解不开或读不懂时为 null(当作没绑定)。 */
    fun <A> readAccount(serializer: DeserializationStrategy<A>): A? = runCatching {
        if (!accountFile.isFile) return@runCatching null
        json.decodeFromString(serializer, cipher.decrypt(accountFile.readBytes()).decodeToString())
    }.onFailure { MikaLog.w(TAG, "Failed to read ${dir.name} account", it) }.getOrNull()

    fun <A> writeAccount(serializer: SerializationStrategy<A>, value: A) {
        dir.mkdirs()
        AtomicFiles.write(accountFile, cipher.encrypt(json.encodeToString(serializer, value).encodeToByteArray()), durable = true)
    }

    fun deleteAccount() { accountFile.delete() }

    /** `state.json` 的原文;没有文件时为 null。 */
    fun stateText(): String? = if (stateFile.isFile) stateFile.readText() else null

    fun <S> writeState(serializer: SerializationStrategy<S>, value: S) {
        dir.mkdirs()
        AtomicFiles.write(stateFile, json.encodeToString(serializer, value).encodeToByteArray(), durable = true)
    }

    fun deleteState() { stateFile.delete() }

    private companion object { const val TAG = "ChannelFiles" }
}
