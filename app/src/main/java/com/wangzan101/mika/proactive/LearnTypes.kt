package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.ContactDrop
import com.wangzan101.mika.core.proactive.ContactPoolData
import com.wangzan101.mika.core.proactive.DigestData
import com.wangzan101.mika.core.proactive.LearnDrop
import com.wangzan101.mika.core.proactive.LearnTuning
import com.wangzan101.mika.core.proactive.NoticeJournal
import com.wangzan101.mika.core.proactive.NoticeJournalData
import com.wangzan101.mika.core.proactive.TopicPoolData

enum class LearnStatus {
    Off,
    /** 归纳开着,但主动能力没在看守。 */
    Paused,
    NoModel,
    NeedsConsent,
    Locked,
    /** 有任务在跑,等它结束。 */
    Busy,
    BudgetUsedUp,
    /** 话题池读不出来(密钥库一时不可用之类):不发,等下次有事时再试。 */
    StoreUnavailable,
    /** 有待归纳的,但还没有哪个 App 到期;或者上一批没归纳成,正停着(见 [LearnTuning.FAILURE_HOLD_MS])。 */
    Waiting,
    Sending,
    Idle,
}

/**
 * 一个 App 的计数(只在内存里,不含任何内容):收下几条、归纳了几条、发了几批、失败几批、认了几条、按原因丢了几条;
 * 联系人归类认了几条、按原因丢了几条(和话题分开算)。
 */
data class LearnFeed(
    val captured: Int = 0,
    val distilled: Int = 0,
    val batches: Int = 0,
    val failed: Int = 0,
    val accepted: Int = 0,
    val dropped: Map<LearnDrop, Int> = emptyMap(),
    val contactsAccepted: Int = 0,
    val contactDropped: Map<ContactDrop, Int> = emptyMap(),
) {
    val droppedTotal: Int get() = dropped.values.sum()
    val contactDroppedTotal: Int get() = contactDropped.values.sum()
}

data class LearnState(
    val status: LearnStatus = LearnStatus.Off,
    val buffered: Int = 0,
    val pending: Int = 0,
    val lastDistilledAtMs: Long? = null,
    val feed: Map<String, LearnFeed> = emptyMap(),
    /** 通知日志里现在留着几段通知原文。 */
    val journal: Int = 0,
)

/**
 * 话题池放在哪、怎么读写:正式用 [TopicPoolFile],测试给内存里的。读、写、删出错都抛出,由 [LearnRunner] 接住。
 */
interface TopicPoolStore {
    fun load(): TopicPoolData
    fun save(data: TopicPoolData)
    /** 删掉读不出来时另存下来的旧文件:清空之后,那些看不到的副本里可能还有。 */
    fun dropBroken()
    /** 整份删掉(文件、临时文件、另存的旧文件):「清空全部」时读不出来也能清。 */
    fun wipe()
}

/**
 * 联系人放在哪、怎么读写:正式用 [ContactPoolFile]。和话题池分开放:联系人读不出来不耽误归纳话题。
 * 反过来不成立:话题池读不出来时这一批不发(联系人是搭在同一个请求上的)。
 */
interface ContactPoolStore {
    fun load(): ContactPoolData
    fun save(data: ContactPoolData)
    /** 同 [TopicPoolStore.dropBroken]。 */
    fun dropBroken()
    /** 同 [TopicPoolStore.wipe]。 */
    fun wipe()
}

/**
 * 通知日志(通知原文,见 [NoticeJournal])放在哪:正式用 [NoticeJournalFile]。读出来没有为 null;读、写、删出错都抛出,由 [LearnRunner] 接住。
 */
interface NoticeJournalStore {
    fun load(): NoticeJournalData?
    fun save(data: NoticeJournalData)
    /** 整份删掉;读不出来时也能删。 */
    fun wipe()
}

/** 当日消息归纳攒下的句子放在哪:正式用 [DigestFile]。读出来没有为空的;读、写、删出错都抛出,由 [LearnRunner] 接住。 */
interface DigestStore {
    fun load(): DigestData
    fun save(data: DigestData)
    /** 整份删掉;读不出来时也能删。 */
    fun wipe()
}

/**
 * 还没落盘的删除:该删的时候(关掉主动能力时清空、取消勾选一个 App、认出一条状态显示)那一份却读不出来,或者删了却没存上。
 * 记下来:读得出来时、下次启动时先补做,存上了才划掉。不记的话,删了没存上、进程又没了,文件里还是旧的,
 * 删掉的东西下次启动又回来了。
 *
 * 正式用 [ProactivePrefs](进程没了也还记着)。里面是包名(去掉这个 App 的),和以冒号开头的记号(包名里不会有冒号,
 * 见 [LearnRunner.Companion]);记号里只有编号、日子、哈希,没有内容。记这一笔是尽力而为:
 * 存盘写不下去多半是存储满了,那时偏好多半也写不下去。
 *
 * 话题、联系人这两份是按记下的先后排着的(集合的遍历顺序就是先后),补做时照这个先后做:旧版本记下的「删掉」和「并进别的」
 * 在同一个话题名上是后做的算数。实现要把先后一起存下来。
 */
interface LearnPurges {
    /** 话题池上还没落盘的,按记下的先后。 */
    var topicPurges: Set<String>
    /** 联系人上还没落盘的,按记下的先后。 */
    var contactPurges: Set<String>
    /** 分段归纳的句子和各级归纳上还没落盘的。 */
    var digestPurges: Set<String>
    /** 通知原文上还没落盘的:要去掉其全部原文的 App 包名,和「某个通知键某一阵的那几段」的记号(只有键的哈希和时间)。 */
    var journalPurges: Set<String>
}
