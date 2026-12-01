package com.miniwhatnot.safety

import com.miniwhatnot.domain.Auction
import com.miniwhatnot.domain.Category
import com.miniwhatnot.domain.Cents
import com.miniwhatnot.domain.Show
import com.miniwhatnot.domain.User
import kotlinx.serialization.Serializable

/** Places in the product where the safety engine sits in the request path. */
@Serializable
enum class Checkpoint { LISTING_CREATE, BID, CHAT }

/** Ordered by severity. When several rules hit, the most severe one wins. */
@Serializable
enum class Action {
    /** Proceed. */
    ALLOW,

    /** Proceed, but a human should look at this. */
    FLAG,

    /** Don't proceed yet. The user can usually fix it (verify ID) or a reviewer can release it. */
    HOLD,

    /** Don't proceed. */
    BLOCK,
}

/** What the user can do about it. A block with a way out costs the user much less than a dead end. */
@Serializable
data class Remediation(val kind: RemediationKind, val label: String)

@Serializable
enum class RemediationKind { VERIFY_ID, OPEN_ACCOUNT_CONTROLS, WAIT, CONTACT_SUPPORT }

/**
 * One rule's contribution to a decision. Every rule has to explain itself twice: once for the
 * user ([userMessage]) and once for the reviewer ([internalDetail] plus [evidence]). They're
 * kept separate on purpose. We never tell a bad actor which signal caught them.
 */
@Serializable
data class Reason(
    val ruleId: String,
    val action: Action,
    val userMessage: String,
    val internalDetail: String,
    val evidence: Map<String, String> = emptyMap(),
    val remediation: Remediation? = null,
    /** If true, the decision opens a review case. Deterministic legal blocks don't need one. */
    val reviewable: Boolean = false,
)

@Serializable
data class Decision(
    val id: String,
    val checkpoint: Checkpoint,
    val subjectUserId: String,
    /** The thing being decided on: a listing, an auction or a chat message. */
    val subjectRef: String,
    val action: Action,
    val reasons: List<Reason>,
    val policyVersion: String,
    val rulesEvaluated: Int,
    val latencyMicros: Long,
    /** Snapshot of whether the user counted as trusted. Used to measure friction. */
    val trustedUser: Boolean,
    val atMs: Long,
) {
    fun userView() = UserDecision(
        id = id,
        action = action,
        messages = reasons.filter { it.action != Action.ALLOW }.map { it.userMessage }.distinct(),
        remediations = reasons.mapNotNull { it.remediation }.distinct(),
    )
}

/** The only shape of a decision that ever leaves the server toward a buyer or seller. */
@Serializable
data class UserDecision(
    val id: String,
    val action: Action,
    val messages: List<String>,
    val remediations: List<Remediation>,
)

/** Everything a rule may look at. Rules are pure functions of this plus read-only stores. */
data class EvalContext(
    val checkpoint: Checkpoint,
    val actor: User,
    val nowMs: Long,
    val subjectRef: String,
    val category: Category? = null,
    val seller: User? = null,
    val show: Show? = null,
    val auction: Auction? = null,
    val bidAmountCents: Cents? = null,
    val text: String? = null,
)

/**
 * If a rule throws, does the action go through? Regulatory rules fail closed, since selling
 * something illegal is worse than a blocked bid. Heuristics fail open, since one broken detector
 * shouldn't freeze every auction on the platform.
 */
enum class FailMode { OPEN, CLOSED }

interface Rule {
    val id: String
    val checkpoints: Set<Checkpoint>
    val failMode: FailMode get() = FailMode.OPEN

    /** Returns null when the rule has nothing to say. */
    fun evaluate(ctx: EvalContext): Reason?
}
