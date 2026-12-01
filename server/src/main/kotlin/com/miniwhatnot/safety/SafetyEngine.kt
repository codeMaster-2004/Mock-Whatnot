package com.miniwhatnot.safety

import com.miniwhatnot.domain.Ids
import com.miniwhatnot.domain.User
import com.miniwhatnot.events.DecisionMade
import com.miniwhatnot.events.EventBus
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque

object Trust {
    private const val DAY = 24 * 60 * 60 * 1000L

    /**
     * A deliberately simple stand-in for a trust score. Its main job here is to split the
     * friction metrics: when a rule fires on trusted users a lot, that rule is costing GMV.
     */
    fun isTrusted(u: User, nowMs: Long) = (nowMs - u.createdAtMs) >= 30 * DAY && u.completedOrders >= 5

    fun accountAgeHours(u: User, nowMs: Long) = (nowMs - u.createdAtMs) / (60 * 60 * 1000L)
}

/**
 * Every place in the product that needs a yes or no from safety calls [evaluate]. It returns one
 * [Decision] with all the reasons, logs it, and publishes it. The "why was this flagged" UI,
 * the "why was this blocked" UI, the review queue and the friction metrics all read those
 * decisions. Nothing else writes them.
 */
class SafetyEngine(
    private val rules: () -> List<Rule>,
    private val policyVersion: () -> String,
    private val log: DecisionLog,
    private val bus: EventBus,
    private val cases: CaseQueue,
) {
    private val logger = LoggerFactory.getLogger(SafetyEngine::class.java)

    /**
     * @param record false for a dry run (e.g. "can I bid on this?" before the user taps).
     *   Dry runs aren't logged, so they don't skew the metrics or open cases.
     */
    fun evaluate(ctx: EvalContext, record: Boolean = true): Decision {
        val t0 = System.nanoTime()
        val applicable = rules().filter { ctx.checkpoint in it.checkpoints }
        val reasons = applicable.mapNotNull { rule ->
            try {
                rule.evaluate(ctx)
            } catch (e: Exception) {
                logger.error("rule ${rule.id} threw; failing ${rule.failMode}", e)
                if (rule.failMode == FailMode.CLOSED) {
                    Reason(
                        ruleId = rule.id, action = Action.BLOCK,
                        userMessage = "We couldn't confirm this is allowed right now. Please try again in a moment.",
                        internalDetail = "Rule failed closed: ${e::class.simpleName}: ${e.message}",
                    )
                } else null
            }
        }
        val action = reasons.maxOfOrNull { it.action } ?: Action.ALLOW
        val decision = Decision(
            id = Ids.next("dec"),
            checkpoint = ctx.checkpoint,
            subjectUserId = ctx.actor.id,
            subjectRef = ctx.subjectRef,
            action = action,
            reasons = reasons.sortedByDescending { it.action },
            policyVersion = policyVersion(),
            rulesEvaluated = applicable.size,
            latencyMicros = (System.nanoTime() - t0) / 1000,
            trustedUser = Trust.isTrusted(ctx.actor, ctx.nowMs),
            atMs = ctx.nowMs,
        )
        if (record) {
            log.record(decision)
            bus.publish(DecisionMade(decision, ctx.nowMs))
            decision.reasons.filter { it.reviewable }.forEach { r ->
                cases.openOrAppend(
                    userId = ctx.actor.id, source = r.ruleId, title = r.internalDetail,
                    trustedUser = decision.trustedUser, decisionId = decision.id, evidence = r.evidence,
                )
            }
        }
        return decision
    }
}

/** Keeps recent decisions for lookup ("why?") and the stats the metrics endpoint needs. */
class DecisionLog(private val capacity: Int = 20_000) {
    private val byId = ConcurrentHashMap<String, Decision>()
    private val order = ConcurrentLinkedDeque<String>()

    fun record(d: Decision) {
        byId[d.id] = d
        order.addLast(d.id)
        while (order.size > capacity) order.pollFirst()?.let(byId::remove)
    }

    fun get(id: String): Decision? = byId[id]

    fun recent(limit: Int, nonAllowOnly: Boolean): List<Decision> =
        order.descendingIterator().asSequence()
            .mapNotNull(byId::get)
            .filter { !nonAllowOnly || it.action != Action.ALLOW }
            .take(limit).toList()

    fun all(): Collection<Decision> = byId.values
}
