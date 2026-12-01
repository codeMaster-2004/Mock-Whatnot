package com.miniwhatnot.auction

import com.miniwhatnot.domain.Auction
import com.miniwhatnot.domain.AuctionMode
import com.miniwhatnot.domain.AuctionStatus
import com.miniwhatnot.domain.Bid
import com.miniwhatnot.domain.Cents
import com.miniwhatnot.domain.Clock
import com.miniwhatnot.domain.Ids
import com.miniwhatnot.domain.ListingStatus
import com.miniwhatnot.domain.Order
import com.miniwhatnot.domain.Store
import com.miniwhatnot.events.AuctionClosed
import com.miniwhatnot.events.AuctionUpdated
import com.miniwhatnot.events.BidAccepted
import com.miniwhatnot.events.BidRejected
import com.miniwhatnot.events.EventBus
import com.miniwhatnot.safety.Action
import com.miniwhatnot.safety.Checkpoint
import com.miniwhatnot.safety.EvalContext
import com.miniwhatnot.safety.SafetyEngine
import com.miniwhatnot.safety.UserDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

@Serializable
sealed interface BidResult {
    @Serializable @SerialName("accepted")
    data class Accepted(val auction: Auction, val bid: Bid) : BidResult

    @Serializable @SerialName("rejected")
    data class Rejected(val code: String, val message: String, val decision: UserDecision? = null) : BidResult
}

class AuctionException(val code: String, message: String) : RuntimeException(message)

/**
 * Server-authoritative live auctions. The server owns the clock: clients only render endsAtMs.
 *
 * Concurrency: a bid takes the bidder's lock, then the auction's lock, always in that order so
 * they can't deadlock. The auction lock serializes bids on one lot. The bidder lock makes the
 * spending-limit check atomic when the same user bids in two shows at once.
 */
class AuctionService(
    private val store: Store,
    private val safety: SafetyEngine,
    private val bus: EventBus,
    private val clock: Clock,
    private val scope: CoroutineScope,
) {
    companion object {
        /** In STANDARD mode, a bid with less than this left on the clock resets it to this. */
        const val ANTI_SNIPE_MS = 10_000L
    }

    private val auctionLocks = ConcurrentHashMap<String, Mutex>()
    private val userLocks = ConcurrentHashMap<String, Mutex>()

    fun start(showId: String, listingId: String, sellerId: String, mode: AuctionMode, durationMs: Long): Auction {
        val show = store.shows[showId] ?: throw AuctionException("NOT_FOUND", "Show not found")
        if (show.sellerId != sellerId) throw AuctionException("FORBIDDEN", "Only the host can start auctions")
        show.currentAuctionId?.let { store.auctions[it] }?.let {
            if (it.status == AuctionStatus.RUNNING) throw AuctionException("CONFLICT", "An auction is already running in this show")
        }
        val listing = store.listings[listingId] ?: throw AuctionException("NOT_FOUND", "Listing not found")
        if (listing.sellerId != sellerId) throw AuctionException("FORBIDDEN", "Not your listing")
        if (listing.status != ListingStatus.ACTIVE) throw AuctionException("NOT_SELLABLE", "Listing is ${listing.status}")

        val now = clock.nowMs()
        val a = Auction(
            id = Ids.next("auc"), showId = showId, listingId = listingId, sellerId = sellerId, title = listing.title,
            category = listing.category, mode = mode, startingPriceCents = listing.startingPriceCents,
            status = AuctionStatus.RUNNING, endsAtMs = now + durationMs,
        )
        store.auctions[a.id] = a
        store.shows[showId] = show.copy(currentAuctionId = a.id)
        bus.publish(AuctionUpdated(a, now))
        scheduleClose(a.id)
        return a
    }

    suspend fun placeBid(auctionId: String, bidderId: String, amountCents: Cents): BidResult {
        val bidder = store.user(bidderId) ?: return BidResult.Rejected("UNKNOWN_USER", "Unknown user")
        return userLocks.getOrPut(bidderId) { Mutex() }.withLock {
            auctionLocks.getOrPut(auctionId) { Mutex() }.withLock { placeBidLocked(auctionId, bidder.id, amountCents) }
        }
    }

    private fun placeBidLocked(auctionId: String, bidderId: String, amountCents: Cents): BidResult {
        val now = clock.nowMs()
        val a = store.auctions[auctionId] ?: return BidResult.Rejected("NOT_FOUND", "Auction not found")
        fun reject(code: String, msg: String, decisionId: String? = null, decision: UserDecision? = null): BidResult {
            bus.publish(BidRejected(a.id, a.showId, bidderId, amountCents, decisionId, code, now))
            return BidResult.Rejected(code, msg, decision)
        }

        if (a.status != AuctionStatus.RUNNING || now >= a.endsAtMs) return reject("AUCTION_CLOSED", "This auction has ended.")
        if (amountCents < a.minNextBid()) return reject("BID_TOO_LOW", "Someone beat you to it! Minimum bid is now ${fmt(a.minNextBid())}.")
        if (a.highBid?.bidderId == bidderId) return reject("ALREADY_WINNING", "You're already the top bidder.")

        // Safety sits in the hot path. The bid isn't accepted until it's evaluated.
        val bidder = store.user(bidderId)!!
        val decision = safety.evaluate(
            EvalContext(
                checkpoint = Checkpoint.BID, actor = bidder, nowMs = now, subjectRef = a.id, category = a.category,
                seller = store.user(a.sellerId), show = store.shows[a.showId], auction = a, bidAmountCents = amountCents,
            ),
        )
        if (decision.action >= Action.HOLD) {
            val view = decision.userView()
            return reject("SAFETY_${decision.action}", view.messages.firstOrNull() ?: "Bid not allowed.", decision.id, view)
        }

        val bid = Bid(Ids.next("bid"), a.id, bidderId, bidder.handle, amountCents, now)
        val remaining = a.endsAtMs - now
        val endsAt = if (a.mode == AuctionMode.STANDARD && remaining < ANTI_SNIPE_MS) now + ANTI_SNIPE_MS else a.endsAtMs
        val updated = a.copy(highBid = bid, bidCount = a.bidCount + 1, endsAtMs = endsAt)
        store.auctions[a.id] = updated
        bus.publish(BidAccepted(bid, a.showId, a.sellerId, now))
        bus.publish(AuctionUpdated(updated, now))
        return BidResult.Accepted(updated, bid)
    }

    private fun scheduleClose(auctionId: String) {
        scope.launch {
            while (true) {
                val a = store.auctions[auctionId] ?: return@launch
                if (a.status != AuctionStatus.RUNNING) return@launch
                val wait = a.endsAtMs - clock.nowMs()
                if (wait > 0) { delay(wait); continue } // the clock may have been extended while we slept
                auctionLocks.getOrPut(auctionId) { Mutex() }.withLock { closeLocked(auctionId) }
                return@launch
            }
        }
    }

    private fun closeLocked(auctionId: String) {
        val a = store.auctions[auctionId] ?: return
        if (a.status != AuctionStatus.RUNNING || clock.nowMs() < a.endsAtMs) return
        val now = clock.nowMs()
        val high = a.highBid
        val closed = a.copy(status = if (high != null) AuctionStatus.SOLD else AuctionStatus.UNSOLD)
        store.auctions[a.id] = closed
        if (high != null) {
            store.orders.add(Order(Ids.next("ord"), a.id, high.bidderId, a.sellerId, high.amountCents, now))
            store.listings.computeIfPresent(a.listingId) { _, l -> l.copy(status = ListingStatus.SOLD) }
        }
        bus.publish(AuctionUpdated(closed, now))
        bus.publish(AuctionClosed(a.id, a.showId, a.sellerId, high?.bidderId, high?.amountCents, now))
    }

    /** For tests and the demo: close now, whatever the clock says. */
    suspend fun forceCloseForTest(auctionId: String) {
        auctionLocks.getOrPut(auctionId) { Mutex() }.withLock {
            store.auctions.computeIfPresent(auctionId) { _, a -> a.copy(endsAtMs = clock.nowMs()) }
            closeLocked(auctionId)
        }
    }

    private fun fmt(c: Cents) = "$" + "%,.2f".format(c / 100.0)
}
