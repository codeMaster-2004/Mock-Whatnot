package com.miniwhatnot.safety

import com.miniwhatnot.domain.Clock
import com.miniwhatnot.domain.Ids
import com.miniwhatnot.events.CaseUpdated
import com.miniwhatnot.events.EnforcementApplied
import com.miniwhatnot.events.EventBus
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class EnforcementKind { BID_SUSPENSION, CHAT_MUTE }

/**
 * A restriction the platform put on an account, usually because an async detector fired.
 * Rules check these synchronously, so a detector's verdict applies to the very next request.
 */
@Serializable
data class Enforcement(
    val id: String,
    val userId: String,
    val kind: EnforcementKind,
    /** null = platform-wide; otherwise only inside this show. */
    val showId: String?,
    val source: String,
    val userMessage: String,
    val createdAtMs: Long,
    val expiresAtMs: Long?,
    val caseId: String? = null,
    val lifted: Boolean = false,
) {
    fun activeAt(now: Long) = !lifted && (expiresAtMs == null || now < expiresAtMs)
}

class EnforcementStore(private val bus: EventBus, private val clock: Clock) {
    private val byId = ConcurrentHashMap<String, Enforcement>()

    fun apply(e: Enforcement): Enforcement {
        byId[e.id] = e
        bus.publish(EnforcementApplied(e, clock.nowMs()))
        return e
    }

    fun active(userId: String, kind: EnforcementKind, showId: String?, now: Long): Enforcement? =
        byId.values.firstOrNull {
            it.userId == userId && it.kind == kind && it.activeAt(now) && (it.showId == null || it.showId == showId)
        }

    fun allActive(now: Long) = byId.values.filter { it.activeAt(now) }.sortedByDescending { it.createdAtMs }

    fun lift(id: String) {
        byId.computeIfPresent(id) { _, e -> e.copy(lifted = true) }?.let { bus.publish(EnforcementApplied(it, clock.nowMs())) }
    }
}

@Serializable
enum class CaseStatus { OPEN, UPHELD, OVERTURNED }

/** One review-queue item: a user plus everything that's been said about them by one source. */
@Serializable
data class Case(
    val id: String,
    val userId: String,
    val source: String,
    val title: String,
    val status: CaseStatus,
    val decisionIds: List<String>,
    val enforcementIds: List<String>,
    val evidence: Map<String, String>,
    val createdAtMs: Long,
    val resolvedAtMs: Long? = null,
    val trustedUser: Boolean = false,
)

class CaseQueue(private val bus: EventBus, private val clock: Clock, private val enforcements: EnforcementStore) {
    private val byId = ConcurrentHashMap<String, Case>()

    /** Opens a case, or appends to the existing open one for this (user, source), so the queue doesn't fill with duplicates. */
    @Synchronized
    fun openOrAppend(
        userId: String, source: String, title: String, trustedUser: Boolean,
        decisionId: String? = null, enforcementId: String? = null, evidence: Map<String, String> = emptyMap(),
    ): Case {
        val existing = byId.values.firstOrNull { it.userId == userId && it.source == source && it.status == CaseStatus.OPEN }
        val case = if (existing != null) {
            existing.copy(
                decisionIds = (existing.decisionIds + listOfNotNull(decisionId)).distinct(),
                enforcementIds = (existing.enforcementIds + listOfNotNull(enforcementId)).distinct(),
                evidence = existing.evidence + evidence,
            )
        } else {
            Case(
                id = Ids.next("case"), userId = userId, source = source, title = title, status = CaseStatus.OPEN,
                decisionIds = listOfNotNull(decisionId), enforcementIds = listOfNotNull(enforcementId),
                evidence = evidence, createdAtMs = clock.nowMs(), trustedUser = trustedUser,
            )
        }
        byId[case.id] = case
        bus.publish(CaseUpdated(case, clock.nowMs()))
        return case
    }

    /** Overturning a case lifts its enforcements and counts as a false positive for that rule. */
    @Synchronized
    fun resolve(id: String, uphold: Boolean): Case? {
        val c = byId[id] ?: return null
        if (c.status != CaseStatus.OPEN) return c
        val resolved = c.copy(status = if (uphold) CaseStatus.UPHELD else CaseStatus.OVERTURNED, resolvedAtMs = clock.nowMs())
        byId[id] = resolved
        if (!uphold) c.enforcementIds.forEach(enforcements::lift)
        bus.publish(CaseUpdated(resolved, clock.nowMs()))
        return resolved
    }

    fun get(id: String) = byId[id]
    fun all(): List<Case> = byId.values.sortedWith(compareBy<Case> { it.status != CaseStatus.OPEN }.thenByDescending { it.createdAtMs })
}
