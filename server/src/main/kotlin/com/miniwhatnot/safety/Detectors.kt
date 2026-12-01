package com.miniwhatnot.safety

import com.miniwhatnot.domain.AuctionStatus
import com.miniwhatnot.domain.Clock
import com.miniwhatnot.domain.Ids
import com.miniwhatnot.domain.Store
import com.miniwhatnot.events.BidAccepted
import com.miniwhatnot.events.BidRejected
import com.miniwhatnot.events.DecisionMade
import com.miniwhatnot.events.DomainEvent
import com.miniwhatnot.events.EventBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.ArrayDeque

/**
 * Near-real-time detectors. They read the event stream after the fact and look for patterns no
 * single request shows. When one fires it writes an [Enforcement], which [ActiveEnforcementRule]
 * applies synchronously on the user's next request. Detection is async, enforcement is
 * immediate.
 */
abstract class Detector(val id: String) {
    abstract fun onEvent(e: DomainEvent)

    fun start(scope: CoroutineScope, bus: EventBus) {
        scope.launch { bus.events.collect { runCatching { onEvent(it) } } }
    }
}

/** Sliding-window counter keyed by an arbitrary string. Single-collector, so no locking. */
class SlidingWindow(private val windowMs: Long) {
    private val hits = HashMap<String, ArrayDeque<Long>>()
    fun add(key: String, at: Long): Int {
        val q = hits.getOrPut(key) { ArrayDeque() }
        q.addLast(at)
        while (q.isNotEmpty() && q.peekFirst() < at - windowMs) q.pollFirst()
        return q.size
    }
    fun reset(key: String) = hits.remove(key)
}

/** Scripted bidding: lots of bid attempts in a few seconds. Suspends bidding briefly and queues a review. */
class BidVelocityDetector(
    private val store: Store, private val enforcements: EnforcementStore, private val cases: CaseQueue, private val clock: Clock,
    private val maxAttempts: Int = 8, windowMs: Long = 10_000, private val suspendMs: Long = 5 * 60_000,
) : Detector("detector.bid-velocity") {
    private val window = SlidingWindow(windowMs)

    override fun onEvent(e: DomainEvent) {
        val (userId, at) = when (e) {
            is BidAccepted -> e.bid.bidderId to e.atMs
            is BidRejected -> e.bidderId to e.atMs
            else -> return
        }
        val n = window.add(userId, at)
        if (n <= maxAttempts) return
        if (enforcements.active(userId, EnforcementKind.BID_SUSPENSION, null, clock.nowMs()) != null) return
        window.reset(userId)
        val user = store.user(userId) ?: return
        val enf = enforcements.apply(
            Enforcement(
                id = Ids.next("enf"), userId = userId, kind = EnforcementKind.BID_SUSPENSION, showId = null, source = id,
                userMessage = "You're bidding really fast, so bidding is paused for a few minutes. This happens automatically.",
                createdAtMs = clock.nowMs(), expiresAtMs = clock.nowMs() + suspendMs,
            ),
        )
        cases.openOrAppend(
            userId, id, "Bid velocity: $n attempts in window", Trust.isTrusted(user, clock.nowMs()),
            enforcementId = enf.id, evidence = mapOf("attempts" to "$n"),
        )
    }
}

/** A user who keeps tripping the chat scam rules gets muted in that show for a while. */
class ChatAbuseDetector(
    private val store: Store, private val enforcements: EnforcementStore, private val cases: CaseQueue, private val clock: Clock,
    private val threshold: Int = 2, windowMs: Long = 5 * 60_000, private val muteMs: Long = 15 * 60_000,
) : Detector("detector.chat-abuse") {
    private val window = SlidingWindow(windowMs)

    override fun onEvent(e: DomainEvent) {
        if (e !is DecisionMade) return
        val d = e.decision
        if (d.checkpoint != Checkpoint.CHAT || d.action < Action.HOLD) return
        if (d.reasons.none { it.ruleId == "chat.off-platform-payment" || it.ruleId == "chat.contact-info" }) return
        val showId = d.subjectRef.substringBefore(':')
        val n = window.add("${d.subjectUserId}|$showId", e.atMs)
        if (n < threshold) return
        if (enforcements.active(d.subjectUserId, EnforcementKind.CHAT_MUTE, showId, clock.nowMs()) != null) return
        val user = store.user(d.subjectUserId) ?: return
        val enf = enforcements.apply(
            Enforcement(
                id = Ids.next("enf"), userId = d.subjectUserId, kind = EnforcementKind.CHAT_MUTE, showId = showId, source = id,
                userMessage = "You've been muted in this show for 15 minutes for repeatedly asking for off-platform contact or payment.",
                createdAtMs = clock.nowMs(), expiresAtMs = clock.nowMs() + muteMs,
            ),
        )
        cases.openOrAppend(
            d.subjectUserId, id, "Repeated off-platform solicitation in chat", Trust.isTrusted(user, clock.nowMs()),
            decisionId = d.id, enforcementId = enf.id, evidence = mapOf("showId" to showId, "heldMessages" to "$n"),
        )
    }
}

/**
 * A shill ring: two or more accounts on the same device bidding against each other in the same
 * auction to push the price up. The synchronous rule only catches seller-device links. This
 * catches buyer-buyer links, which takes looking across bids.
 */
class LinkedBiddersDetector(
    private val store: Store, private val cases: CaseQueue, private val clock: Clock,
) : Detector("detector.linked-bidders") {
    private val biddersByAuction = HashMap<String, MutableSet<String>>()

    override fun onEvent(e: DomainEvent) {
        if (e !is BidAccepted) return
        val auction = store.auctions[e.bid.auctionId] ?: return
        val bidders = biddersByAuction.getOrPut(auction.id) { mutableSetOf() }
        if (auction.status != AuctionStatus.RUNNING) { biddersByAuction.remove(auction.id); return }
        val me = store.user(e.bid.bidderId) ?: return
        bidders.add(me.id)
        if (me.deviceId.isBlank()) return
        val linked = bidders.mapNotNull(store::user).filter { it.id != me.id && it.deviceId == me.deviceId }
        if (linked.isEmpty()) return
        (linked + me).forEach { u ->
            cases.openOrAppend(
                u.id, id, "Linked accounts bidding in the same auction", Trust.isTrusted(u, clock.nowMs()),
                evidence = mapOf("auctionId" to auction.id, "linkedTo" to (linked + me).filter { it.id != u.id }.joinToString { it.handle }),
            )
        }
    }
}
