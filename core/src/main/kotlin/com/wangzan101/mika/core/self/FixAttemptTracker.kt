package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.model.takeWhole
import java.security.MessageDigest
import java.util.Locale

sealed interface AttemptDecision {
    data class Allowed(
        val attempt: Int,
        val maxAttempts: Int,
        val repeatedSameValue: Boolean = false,
    ) : AttemptDecision

    data class LimitReached(
        val target: String,
        val attempts: Int,
        val maxAttempts: Int,
        val message: String,
    ) : AttemptDecision
}

/**
 * Per-run loop guard enforcing Phase 2 fixing rules in code:
 * - Maximum [maxFixAttempts] fix attempts per target within a single agent run,
 *   preventing endless tweak loops.
 * - Maximum [maxProbeAttempts] live connection probes per target within a single run,
 *   preventing retry storms against providers or MCP servers.
 * - Tracks SHA-256 fingerprints (never raw secrets) so repeated identical failed attempts
 *   are flagged cleanly.
 */
class FixAttemptTracker(
    val maxFixAttempts: Int = DEFAULT_MAX_FIX_ATTEMPTS,
    val maxProbeAttempts: Int = DEFAULT_MAX_PROBE_ATTEMPTS,
) {
    private val fixCounts = HashMap<String, Int>()
    private val fixFingerprints = HashMap<String, MutableSet<String>>()
    private val probeCounts = HashMap<String, Int>()

    @Synchronized
    fun recordFixAttempt(targetId: String, value: String): AttemptDecision {
        val key = targetId.trim().lowercase(Locale.ROOT)
        val current = fixCounts[key] ?: 0
        if (current >= maxFixAttempts) {
            return AttemptDecision.LimitReached(
                target = targetId,
                attempts = current,
                maxAttempts = maxFixAttempts,
                message = "Fix attempt limit reached ($current/$maxFixAttempts) for '$targetId' in this run. " +
                    "Stop retrying and report honestly what was tried and what remains broken.",
            )
        }
        val fp = sha256(value)
        val seen = fixFingerprints.getOrPut(key) { LinkedHashSet() }
        val repeated = !seen.add(fp)
        val next = current + 1
        fixCounts[key] = next
        return AttemptDecision.Allowed(attempt = next, maxAttempts = maxFixAttempts, repeatedSameValue = repeated)
    }

    /** 按实际服务 ID 统一计数。批量探测先整体检查，拒绝时不消耗其他服务的次数。 */
    @Synchronized
    fun reserveProbes(targets: List<ConnectionDiagnosis>): AttemptDecision.LimitReached? {
        val keys = targets.filter { it.enabled && it.targetType in setOf("mcp", "provider") }
            .map { "${it.targetType}:${it.targetId}".lowercase(Locale.ROOT) }.distinct()
        for (key in keys) {
            val current = probeCounts[key] ?: 0
            if (current >= maxProbeAttempts) {
                return AttemptDecision.LimitReached(
                    target = key,
                    attempts = current,
                    maxAttempts = maxProbeAttempts,
                    message = "Live probe limit reached ($current/$maxProbeAttempts) for '$key' in this run. " +
                        "Avoid retry storms; use existing evidence or report the current state honestly.",
                )
            }
        }
        for (key in keys) probeCounts[key] = (probeCounts[key] ?: 0) + 1
        return null
    }

    @Synchronized
    fun fixCount(targetId: String): Int = fixCounts[targetId.trim().lowercase(Locale.ROOT)] ?: 0

    @Synchronized
    fun probeCount(targetKey: String): Int = probeCounts[targetKey.trim().lowercase(Locale.ROOT)] ?: 0

    companion object {
        const val DEFAULT_MAX_FIX_ATTEMPTS = 3
        const val DEFAULT_MAX_PROBE_ATTEMPTS = 3

        private fun sha256(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * Minimal proactive broken-subsystem surfacing state:
 * surfaces a single brief notice ONCE per unique broken-subsystem fingerprint on the next
 * owner chat turn. Never repeats once shown for the same broken state, resets automatically
 * once everything returns to healthy, and never auto-modifies any setting.
 */
class ProactiveHealthNotice {
    private var lastFingerprint: String? = null

    /**
     * Given a list of `(subsystemId, briefIssue)` pairs currently in `Broken` state,
     * returns a single-line system hint at most ONCE per unique fingerprint, or `null`
     * when healthy or already surfaced.
     */
    @Synchronized
    fun consumeNotice(broken: List<Pair<String, String>>): String? {
        if (broken.isEmpty()) {
            lastFingerprint = null
            return null
        }
        val sorted = broken.sortedBy { it.first }
        val fingerprint = sorted.joinToString("|") { "${it.first}:${it.second.takeWhole(80)}" }
        if (fingerprint == lastFingerprint) return null
        lastFingerprint = fingerprint
        // 这里只拼入固定类别。连接器名称和服务端返回的报错都不可信，不能作为系统指令。
        val categories = sorted.map { (id, _) ->
            when (id.substringBefore(':')) {
                "mcp" -> "MCP connection"
                "channel" -> "messaging connection"
                "providers" -> "model provider"
                "runtime" -> "runtime"
                else -> "other"
            }
        }.distinct().joinToString(", ")
        return "Health notice (mention briefly once only if appropriate; do NOT modify any setting unless the user asks): " +
            "broken subsystem(s) detected: $categories."
    }

    @Synchronized
    fun reset() {
        lastFingerprint = null
    }
}
