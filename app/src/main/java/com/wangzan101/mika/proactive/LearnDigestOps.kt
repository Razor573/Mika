package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.DigestData
import com.wangzan101.mika.core.proactive.DigestPool
import com.wangzan101.mika.core.proactive.LearnTuning
import com.wangzan101.mika.core.proactive.ProactiveCall
import com.wangzan101.mika.core.proactive.NoticeDay
import com.wangzan101.mika.core.proactive.DigestLevel
import com.wangzan101.mika.core.proactive.DigestLine
import com.wangzan101.mika.core.proactive.DigestView
import com.wangzan101.mika.core.proactive.DigestViewLine
import com.wangzan101.mika.core.proactive.DigestsView
import com.wangzan101.mika.core.proactive.NoticeSpan
import com.wangzan101.mika.core.proactive.SpanKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_ALL
import com.wangzan101.mika.proactive.LearnRunner.Companion.AUTO_SPANS_MAX

// 学习:日/周/月摘要的读写与触发
/**
 * 任务读存着的归纳用([NoticeSource.digests]):各天(各周、各月)的归纳,新的在前;每份只给依据的 App 都还选着的句子,
 * 一句都给不出来的那份不列。条件和 [notices] 一样;存着的那份读不出来时为 null。在串行协程上调。
 */
internal fun LearnRunner.digests(which: DigestLevel): DigestsView? {
    if (!on()) return null
    val ok: (String) -> Boolean = { eligible(it) }
    val pool = freshDigest() ?: return null
    var withheld = 0
    fun view(start: Long, end: Long, madeAtMs: Long, partial: Boolean, lines: List<DigestLine>, leftOut: Int): DigestView? {
        val (given, rest) = lines.filter { it.apps.isNotEmpty() }.partition { it.apps.all(ok) }
        withheld += rest.size
        return if (given.isEmpty()) null else DigestView(start, end, madeAtMs, partial, given.map { DigestViewLine(it.text, it.apps) }, leftOut)
    }
    val out = when (which) {
        DigestLevel.Day -> pool.days().mapNotNull { view(it.day, it.day, it.madeAtMs, it.partial, it.lines, it.leftOut) }
        DigestLevel.Week -> pool.spans(SpanKind.Week).mapNotNull { view(it.start, it.start + 6, it.madeAtMs, it.partial, it.lines, it.leftOut) }
        DigestLevel.Month -> pool.spans(SpanKind.Month).mapNotNull {
            val cover = DigestPool.monthCover(it.start)
            view(cover.first, cover.last, it.madeAtMs, it.partial, it.lines, it.leftOut)
        }
    }
    return DigestsView(out, withheld)
}

/**
 * 要拿归纳去用(给任务、挑该做哪一份)之前:过了留存期的先去掉,有去掉的就存。
 * 到期不靠定时器(息屏不干活),谁来读谁先清——不然过期的归纳照样会被带进任务。
 */
internal fun LearnRunner.freshDigest(): DigestPool? = loadedDigest()?.also { if (it.expire(dayOf(clock()))) saveDigest(it) }

/** 没读出来时读一次;读不出来(密钥库一时不可用、IO)为 null,下次再试,绝不拿空的去盖文件。 */
internal fun LearnRunner.loadedDigest(): DigestPool? {
    digestPool?.let { return it }
    return try {
        DigestPool(digestStore.load()).also {
            digestPool = it
            // 记着的还没落盘的删除(当时读不出来的、删了没存上的):现在补做。存上了才从记着的里面划掉(见 saveDigest)
            val pending = purges.digestPurges
            if (pending.isNotEmpty()) {
                applyDigestPurges(it, pending)
                digestPurgesApplied = digestPurgesApplied + pending
                saveDigest(it)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn digest unavailable: ${e.javaClass.simpleName}")
        null
    }
}

/** 存上了返回 true。 */
internal fun LearnRunner.saveDigest(pool: DigestPool): Boolean {
    return try {
        digestStore.save(pool.data())
        digestUnsaved = false
        // 做过的删除存上了:不再记着,免得以后再做一遍、把这之后新攒的也删掉
        if (digestPurgesApplied.isNotEmpty()) {
            purges.digestPurges = purges.digestPurges - digestPurgesApplied
            digestPurgesApplied = emptySet()
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn digest save failed: ${e.javaClass.simpleName}")
        digestUnsaved = true
        false
    }
}

/** 内存里的归纳退回到 [data] 那时的样子。记着的删除不受影响:它们已经做在 [data] 里了,存上之前一直记着。 */
internal fun LearnRunner.restoreDigest(data: DigestData) {
    digestPool = DigestPool(data)
}

/** 整份删掉:内存里的和文件(读不出来时也删)。 */
internal fun LearnRunner.dropDigest() {
    if (notesApp != null || dayInFlight != null || spanInFlight != null) stopRequest()
    digestPool = null
    digestUnsaved = false
    dayTries.clear()
    partialTries.clear()
    spanTries.clear()
    // 同 dropJournal:删掉了就没有还要补做的;删不掉的记一个「全清」,读得出来时照它清空
    digestPurgesApplied = emptySet()
    purges.digestPurges = if (wipe("digest") { digestStore.wipe() }) emptySet() else setOf(MARK_ALL)
}

/** 话题没了:事件上、联系人上都不再指着它。 */
internal fun LearnRunner.topicsGone(ids: Set<String>) {
    if (ids.isEmpty()) return
    buffer.forgetTopics(ids)
    val c = contactPool ?: loadedContacts() ?: return
    if (c.forgetTopics(ids)) saveContacts(c)
}

/**
 * 现在该做哪一天的当日归纳(第 2 级):今天之前、有句子、还没有完整归纳、那天的通知也都做过分段归纳的最早的一天;
 * 没有,再看今天「到现在为止」的要不要自动做一份([DigestPool.todayAutoDue];返回的第二项为 true)。
 * 在这个进程里试过 [LearnTuning.DAY_TRIES_MAX] 次还不成的不再试。没有为 null。
 */
internal fun LearnRunner.dayToDigest(now: Long): Pair<Long, Boolean>? {
    // 每次看有没有归纳要做,都先把到期的去掉:存着的归纳按期删,不靠任务来读
    val pool = freshDigest() ?: return null
    val today = dayOf(now)
    val j = journal
    pool.dueDay(today) { d ->
        (dayTries[d] ?: 0) < LearnTuning.DAY_TRIES_MAX && (j == null || !j.hasPending(startOf(d), startOf(d + 1), eligible))
    }?.let { return it to false }
    // 今天的:句子攒够了、离上一份够久了就自动做一份「到现在为止」的
    if ((partialTries[today] ?: 0) < LearnTuning.DAY_TRIES_MAX && pool.todayAutoDue(today, now)) return today to true
    return null
}

internal fun LearnRunner.startOf(day: Long): Long = java.time.LocalDate.ofEpochDay(day).atStartOfDay(zone()).toInstant().toEpochMilli()

/**
 * 当日消息归纳的第 2 级:把 [day] 这一天各个 App 的分段归纳合成一份。放进请求的只有第 1 级的句子,没有通知原文。
 * 同意、建模型、失败后停一段都和别的批一样。
 */
internal fun LearnRunner.sendDay(scope: CoroutineScope, day: Long, partial: Boolean) {
    val pool = loadedDigest() ?: return publish(LearnStatus.StoreUnavailable)
    if (consent() == null) return publish(LearnStatus.NeedsConsent)
    val input = pool.dayInput(day)
    if (input.isEmpty()) return publish(LearnStatus.Idle)
    sendRollup(
        scope, "day digest", ProactiveCall.Day, pool,
        begin = { dayInFlight = day },
        request = { model, lang, z -> NoticeDay(model, lang).digest(input, z, appLabel) },
        apply = {
            // 途中被清掉的 App 的句子:依据过它的那几句由 setDay 整句丢掉
            pool.setDay(day, input, it.lines, clock(), partial, it.brief)
            "${input.size} notes, ${pool.day(day)?.lines?.size ?: 0} lines, partial=$partial, brief=${pool.day(day)?.brief?.isNotEmpty() == true}"
        },
        tried = { (if (partial) partialTries else dayTries).let { it[day] = (it[day] ?: 0) + 1 } },
    )
}

/**
 * 现在该做哪一周、哪个月的归纳(第 3、4 级):已经过完、下一级都做完了、还没有完整归纳的最早的一周,
 * 没有该做的周再看月。下一级一句话都没有的,不问模型,直接记成做过了。
 * 在这个进程里试过 [LearnTuning.SPAN_TRIES_MAX] 次还不成的不再试。没有为 null。
 */
internal fun LearnRunner.spanToDigest(now: Long): Pair<SpanKind, Long>? {
    val pool = loadedDigest() ?: return null
    val today = dayOf(now)
    val j = journal
    fun given(kind: SpanKind, start: Long) = (spanTries[kind to start] ?: 0) >= LearnTuning.SPAN_TRIES_MAX
    // 自动做的:只拿完整的下一级当输入;那段时间一句都没有的直接记下(上面一级不必等它)
    fun auto(kind: SpanKind, due: () -> Long?): Long? {
        repeat(AUTO_SPANS_MAX) {
            val start = due() ?: return null
            if (pool.spanInput(kind, start, withPartial = false).isNotEmpty()) return start
            pool.setSpan(kind, start, emptyList(), emptyList(), now, partial = false)
            saveDigest(pool)
            log("${kind.name.lowercase()} digest: nothing to merge, recorded empty")
        }
        return null
    }
    auto(SpanKind.Week) {
        pool.dueWeek(
            today,
            // 还欠着当日归纳的日子先等它(试了几次都不成的不等);还有通知没做过分段归纳的也等
            waitForDay = { d, owed ->
                (owed && (dayTries[d] ?: 0) < LearnTuning.DAY_TRIES_MAX) || (j != null && j.hasPending(startOf(d), startOf(d + 1), eligible))
            },
            skip = { given(SpanKind.Week, it) },
        )
    }?.let { return SpanKind.Week to it }
    auto(SpanKind.Month) {
        pool.dueMonth(today, waitForWeek = { w, owed -> owed && !given(SpanKind.Week, w) }, skip = { given(SpanKind.Month, it) })
    }?.let { return SpanKind.Month to it }
    return null
}

/**
 * 当日消息归纳的第 3、4 级:把这一周各天的当日归纳(这个月各周的周归纳)合成一份。放进请求的只有下一级的句子,
 * 而且只拿完整的(这一周、这个月已经过完才做)。
 */
internal fun LearnRunner.sendSpan(scope: CoroutineScope, kind: SpanKind, start: Long) {
    val pool = loadedDigest() ?: return publish(LearnStatus.StoreUnavailable)
    if (consent() == null) return publish(LearnStatus.NeedsConsent)
    val input = pool.spanInput(kind, start, withPartial = false)
    if (input.isEmpty()) return publish(LearnStatus.Idle)
    val name = "${kind.name.lowercase()} digest"
    sendRollup(
        scope, name, ProactiveCall.Span, pool,
        begin = { spanInFlight = kind to start },
        request = { model, lang, _ -> NoticeSpan(model, lang).digest(kind, start, input, appLabel) },
        apply = {
            // 途中被删掉、被清掉 App 的句子:依据过它的那几句由 setSpan 整句丢掉
            pool.setSpan(kind, start, input, it.lines, clock(), partial = false, it.brief)
            "${input.size} lines in, ${pool.span(kind, start)?.lines?.size ?: 0} lines, brief=${pool.span(kind, start)?.brief?.isNotEmpty() == true}"
        },
        tried = { spanTries[kind to start] = (spanTries[kind to start] ?: 0) + 1 },
    )
}
