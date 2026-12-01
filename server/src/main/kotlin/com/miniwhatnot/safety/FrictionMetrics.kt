package com.miniwhatnot.safety

import kotlinx.serialization.Serializable

@Serializable
data class RuleStats(
    val ruleId: String,
    val hits: Int,
    val blocking: Int,
    /** Hits on users with a long, clean history. A high number here means the rule is costing good GMV. */
    val trustedUserHits: Int,
    val trustedHitRate: Double,
    val casesUpheld: Int,
    val casesOverturned: Int,
    /** upheld / (upheld + overturned). null until a reviewer has looked at a case. */
    val reviewPrecision: Double?,
)

@Serializable
data class SafetyMetrics(
    val decisions: Int,
    val byCheckpoint: Map<String, Int>,
    val byAction: Map<String, Int>,
    val interventionRate: Double,
    val trustedInterventionRate: Double,
    val p50LatencyMicros: Long,
    val p99LatencyMicros: Long,
    val openCases: Int,
    val activeEnforcements: Int,
    val rules: List<RuleStats>,
)

/**
 * The question this answers: are we stopping bad actors without making it worse for good ones?
 * Every rule gets a trusted-user hit rate and a review precision, so "this rule is too
 * aggressive" can be argued with numbers.
 */
object FrictionMetrics {
    fun compute(log: DecisionLog, cases: CaseQueue, enforcements: EnforcementStore, nowMs: Long): SafetyMetrics {
        val all = log.all().toList()
        val interventions = all.filter { it.action >= Action.HOLD }
        val trusted = all.filter { it.trustedUser }
        val lat = all.map { it.latencyMicros }.sorted()
        fun pct(p: Double) = if (lat.isEmpty()) 0L else lat[((lat.size - 1) * p).toInt()]

        val allCases = cases.all()
        val reasonHits = all.flatMap { d -> d.reasons.map { r -> r to d } }.groupBy { it.first.ruleId }
        val ruleIds = reasonHits.keys + allCases.map { it.source }

        val rules = ruleIds.distinct().map { ruleId ->
            val hits = reasonHits[ruleId].orEmpty()
            val ruleCases = allCases.filter { it.source == ruleId }
            val upheld = ruleCases.count { it.status == CaseStatus.UPHELD }
            val overturned = ruleCases.count { it.status == CaseStatus.OVERTURNED }
            val trustedHits = hits.count { it.second.trustedUser } + ruleCases.count { it.trustedUser && hits.isEmpty() }
            val total = hits.size.takeIf { it > 0 } ?: ruleCases.size
            RuleStats(
                ruleId = ruleId,
                hits = total,
                blocking = hits.count { it.first.action >= Action.HOLD },
                trustedUserHits = trustedHits,
                trustedHitRate = if (total == 0) 0.0 else trustedHits.toDouble() / total,
                casesUpheld = upheld,
                casesOverturned = overturned,
                reviewPrecision = if (upheld + overturned == 0) null else upheld.toDouble() / (upheld + overturned),
            )
        }.sortedByDescending { it.hits }

        return SafetyMetrics(
            decisions = all.size,
            byCheckpoint = all.groupingBy { it.checkpoint.name }.eachCount(),
            byAction = all.groupingBy { it.action.name }.eachCount(),
            interventionRate = if (all.isEmpty()) 0.0 else interventions.size.toDouble() / all.size,
            trustedInterventionRate = if (trusted.isEmpty()) 0.0 else trusted.count { it.action >= Action.HOLD }.toDouble() / trusted.size,
            p50LatencyMicros = pct(0.50),
            p99LatencyMicros = pct(0.99),
            openCases = allCases.count { it.status == CaseStatus.OPEN },
            activeEnforcements = enforcements.allActive(nowMs).size,
            rules = rules,
        )
    }
}
