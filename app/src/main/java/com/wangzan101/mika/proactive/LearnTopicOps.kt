package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.ContactPool
import com.wangzan101.mika.core.proactive.DigestPool
import com.wangzan101.mika.core.proactive.SpanKind
import com.wangzan101.mika.core.proactive.TopicPool
import kotlinx.coroutines.CancellationException
import com.wangzan101.mika.proactive.LearnRunner.Companion.PURGE_SENSITIVE
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_ALL
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_TOPIC
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_CONTACT
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_MERGE
import com.wangzan101.mika.proactive.LearnRunner.Companion.MERGE_INTO
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_NOTE
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_DAY
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_WEEK
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_MONTH

// 学习:清空全部,和补做记着还没落盘的删除
/** 记着的一次合并:并掉的话题 id、并进去的 id;不是合并的记号、写得不对的为 null。 */
internal fun LearnRunner.mergeIn(mark: String): Pair<String, String>? {
    if (!mark.startsWith(MARK_MERGE)) return null
    val ids = mark.removePrefix(MARK_MERGE).split(MERGE_INTO)
    return if (ids.size == 2 && ids[0].isNotEmpty() && ids[1].isNotEmpty()) ids[0] to ids[1] else null
}

/**
 * 清空全部:话题和联系人(联系人不记进「不再记录」,是重来)。哪一份读不出来,就把它的文件整份删掉:
 * 清空不能因为读不出来就什么都没做(联系人那份这样删时,「不再记录」的名单也没了:读不出来,留不住)。
 * 读得出来的照常清、存,另存的旧文件一并删。
 */
internal fun LearnRunner.clearAll() {
    // 正在发的那一批取消,缓冲里没发的也清掉:不然回复回来又把刚清空的加回去,剩下的通知文字过后还会发给模型
    stopRequest()
    buffer.clear()
    val p = loadedPool()
    val topicsCleared: Boolean
    if (p != null) {
        topicsGone(p.all().map { it.id }.toSet())
        p.clear()
        // 清空了却没存上:文件里还是旧的,下次启动又读回来了。那就把文件删掉
        topicsCleared = save(p) || wipe("topics") { store.wipe() }
    } else {
        topicsCleared = wipe("topics") { store.wipe() }
        pool = TopicPool()
    }
    val c = loadedContacts()
    val contactsCleared: Boolean
    if (c != null) {
        // 内存里本来就是空的也照存:可能是之前删了却没存上,文件里还是旧的——这时跳过不存,
        // 下面又把记着的待删划掉,旧的联系人下次启动就回来了
        c.clear()
        contactsCleared = saveContacts(c) || wipe("contacts") { contactStore.wipe() }
    } else {
        contactsCleared = wipe("contacts") { contactStore.wipe() }
        contactPool = ContactPool()
        contactsFlow.value = emptyList()
    }
    dropBroken()
    // 清空了、落了盘的,没有还要补做的删除。既没存上也没删掉的(文件里还是旧的):记一个「全清」,
    // 内存里已经是空的了,下次存上时划掉;在那之前进程没了的,下次读出来时照它清空(见 purgeTopics、purgeContacts)
    purges.topicPurges = if (topicsCleared) emptySet() else setOf(MARK_ALL)
    topicPurgesApplied = purges.topicPurges
    purges.contactPurges = if (contactsCleared) emptySet() else setOf(MARK_ALL)
    contactPurgesApplied = purges.contactPurges
    // 通知原文和当日消息归纳也清掉(删不掉的,它们各自记着,见 dropJournal、dropDigest)
    dropJournal()
    dropDigest()
    if (host != null) evaluate()
}

/**
 * 在话题池上照 [what] 补做(读出来时、[clearAll] 没落盘之后):现在只有「全清」([MARK_ALL])还会被记下;
 * 别的几种是旧版本记着、还没落盘的(见 [LearnRunner.Companion.PURGE_SENSITIVE] 上面的说明),照着做完、存上就划掉。
 */
internal fun LearnRunner.purgeTopics(p: TopicPool, what: Set<String>) {
    if (what.isEmpty()) return
    val gone = HashSet<String>()
    // 照记下的先后做(见 [LearnPurges]):并完才删的,删的是并好的那个,并进过它的名字要跟着进「不再记录」;
    // 先删了一个名字、后来又把同名的另一个并进别的,这个名字算并掉的。已经存上了的再做一遍什么都不会变:
    // 并掉、删掉的那个 id 不在了,id 也不会再发给别的话题
    for (w in what) when {
        w == MARK_ALL -> { gone += p.all().map { it.id }; p.clear() }
        w == PURGE_SENSITIVE -> gone += p.deleteSensitive()
        w.startsWith(MARK_MERGE) -> mergeIn(w)?.let { (from, into) -> p.merge(from, into) }
        w.startsWith(MARK_TOPIC) -> w.removePrefix(MARK_TOPIC).let { if (p.delete(it)) gone += it }
        // 别的记号不是话题池的事(也不能当包名去清)
        w.startsWith(":") -> {}
        else -> gone += p.clearApp(w)
    }
    topicPurgesApplied = topicPurgesApplied + what
    topicsGone(gone)
    save(p)
}

internal fun LearnRunner.purgeContacts(c: ContactPool, what: Set<String>) {
    if (what.isEmpty()) return
    // 照记下的先后做。记着的合并:连着并掉的那个话题的,改连并进去的那个
    for (w in what) when {
        w == MARK_ALL -> c.clear()
        w == PURGE_SENSITIVE -> c.deleteSensitive()
        w.startsWith(MARK_MERGE) -> mergeIn(w)?.let { (from, into) -> c.remapTopic(from, into) }
        // 不在了也要记进「不再记录」(见 [ContactPool.forget])
        w.startsWith(MARK_CONTACT) -> c.forget(w.removePrefix(MARK_CONTACT))
        w.startsWith(":") -> {}
        else -> c.clearApp(w)
    }
    contactPurgesApplied = contactPurgesApplied + what
    saveContacts(c)
}

/**
 * 在归纳那份上照 [marks] 删一遍(包名:去掉这个 App 的;记号:单删的那一句、那一天、那一周、那个月)。
 * 返回其中真删掉了东西的几项。
 */
internal fun LearnRunner.applyDigestPurges(d: DigestPool, marks: Set<String>): Set<String> = marks.filterTo(HashSet()) { w ->
    when {
        w == MARK_ALL -> d.clear()
        w.startsWith(MARK_NOTE) -> d.delete(w.removePrefix(MARK_NOTE))
        w.startsWith(MARK_DAY) -> w.removePrefix(MARK_DAY).toLongOrNull()?.let(d::deleteDay) ?: false
        w.startsWith(MARK_WEEK) -> w.removePrefix(MARK_WEEK).toLongOrNull()?.let { d.deleteSpan(SpanKind.Week, it) } ?: false
        w.startsWith(MARK_MONTH) -> w.removePrefix(MARK_MONTH).toLongOrNull()?.let { d.deleteSpan(SpanKind.Month, it) } ?: false
        w.startsWith(":") -> false
        else -> d.removePackages { it != w }
    }
}

/**
 * 从归纳那份里删东西([marks] 的写法见 [applyDigestPurges])。删掉了什么就先记进 [purges] 再存,存上了才划掉(见 [saveDigest]):
 * 没存上、进程又没了的,下次读出来时补做([loadedDigest])。这时读不出来的整个记下来,读得出来时补做。
 * 什么都没删掉、但其中有上回没存上的:再存一次。[stopRequests]:删掉了东西就取消在做的当日(周、月)归纳。
 */
internal fun LearnRunner.digestRemove(marks: Set<String>, stopRequests: Boolean = false) {
    if (marks.isEmpty()) return
    val pending = purges.digestPurges
    val d = loadedDigest()
    if (d == null) {
        if (!pending.containsAll(marks)) purges.digestPurges = pending + marks
        return
    }
    val done = applyDigestPurges(d, marks)
    if (done.isNotEmpty()) {
        if (stopRequests && (dayInFlight != null || spanInFlight != null)) stopRequest()
        if (!purges.digestPurges.containsAll(done)) purges.digestPurges = purges.digestPurges + done
        digestPurgesApplied = digestPurgesApplied + done
        saveDigest(d)
    } else if (marks.any { it in purges.digestPurges }) {
        saveDigest(d)
    }
}

/** 清空之后:两份另存的旧文件都删掉(读不出来的副本里可能还有刚清掉的)。删不掉只记一笔。 */
internal fun LearnRunner.dropBroken() {
    wipe("topics copies") { store.dropBroken() }
    wipe("contacts copies") { contactStore.dropBroken() }
}

/** 删掉了返回 true;删不掉只记一笔,返回 false。 */
internal inline fun LearnRunner.wipe(what: String, block: () -> Unit): Boolean =
    try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn could not delete $what: ${e.javaClass.simpleName}")
        false
    }
