package com.miniwhatnot.auction

import com.miniwhatnot.domain.Category
import com.miniwhatnot.domain.Cents
import com.miniwhatnot.domain.ChatMessage
import com.miniwhatnot.domain.Clock
import com.miniwhatnot.domain.Ids
import com.miniwhatnot.domain.Listing
import com.miniwhatnot.domain.ListingStatus
import com.miniwhatnot.domain.Show
import com.miniwhatnot.domain.ShowStatus
import com.miniwhatnot.domain.Store
import com.miniwhatnot.events.ChatPosted
import com.miniwhatnot.events.EventBus
import com.miniwhatnot.safety.Action
import com.miniwhatnot.safety.Checkpoint
import com.miniwhatnot.safety.EvalContext
import com.miniwhatnot.safety.SafetyEngine
import com.miniwhatnot.safety.UserDecision
import kotlinx.serialization.Serializable

@Serializable
data class ListingResult(val listing: Listing, val decision: UserDecision)

@Serializable
data class ChatResult(val message: ChatMessage, val visible: Boolean, val decision: UserDecision)

class MarketplaceService(
    private val store: Store,
    private val safety: SafetyEngine,
    private val bus: EventBus,
    private val clock: Clock,
) {
    fun createShow(sellerId: String, title: String, category: Category): Show {
        val seller = store.user(sellerId) ?: throw AuctionException("UNKNOWN_USER", "Unknown user")
        if (!seller.isSeller) throw AuctionException("FORBIDDEN", "Only approved sellers can go live")
        val show = Show(Ids.next("show"), sellerId, title, category, ShowStatus.LIVE)
        store.shows[show.id] = show
        return show
    }

    fun createListing(sellerId: String, title: String, category: Category, startingPriceCents: Cents): ListingResult {
        val seller = store.user(sellerId) ?: throw AuctionException("UNKNOWN_USER", "Unknown user")
        if (!seller.isSeller) throw AuctionException("FORBIDDEN", "Only approved sellers can list")
        require(startingPriceCents >= 1_00) { "Starting price must be at least $1" }
        val id = Ids.next("lst")
        val decision = safety.evaluate(
            EvalContext(Checkpoint.LISTING_CREATE, seller, clock.nowMs(), subjectRef = id, category = category, text = title),
        )
        val status = when (decision.action) {
            Action.ALLOW, Action.FLAG -> ListingStatus.ACTIVE // FLAG: stays live while a reviewer looks
            Action.HOLD -> ListingStatus.IN_REVIEW
            Action.BLOCK -> ListingStatus.REMOVED
        }
        val listing = Listing(id, sellerId, title, category, startingPriceCents, decision.id, status)
        store.listings[id] = listing
        return ListingResult(listing, decision.userView())
    }

    fun postChat(showId: String, userId: String, rawText: String): ChatResult {
        val user = store.user(userId) ?: throw AuctionException("UNKNOWN_USER", "Unknown user")
        val show = store.shows[showId] ?: throw AuctionException("NOT_FOUND", "Show not found")
        val text = rawText.trim().take(280)
        require(text.isNotEmpty()) { "Message is empty" }
        val msg = ChatMessage(Ids.next("msg"), showId, userId, user.handle, text, clock.nowMs())
        val decision = safety.evaluate(
            EvalContext(Checkpoint.CHAT, user, msg.atMs, subjectRef = "$showId:${msg.id}", show = show, seller = store.user(show.sellerId), text = text),
        )
        val visible = decision.action <= Action.FLAG
        if (visible) store.addChat(msg)
        bus.publish(ChatPosted(msg, visible, decision.id, msg.atMs))
        return ChatResult(msg, visible, decision.userView())
    }

    /** "Can I bid on this?", asked before the user taps, so the UI can say why up front. Not logged. */
    fun bidEligibility(auctionId: String, userId: String): UserDecision {
        val user = store.user(userId) ?: throw AuctionException("UNKNOWN_USER", "Unknown user")
        val a = store.auctions[auctionId] ?: throw AuctionException("NOT_FOUND", "Auction not found")
        return safety.evaluate(
            EvalContext(
                Checkpoint.BID, user, clock.nowMs(), subjectRef = a.id, category = a.category, seller = store.user(a.sellerId),
                show = store.shows[a.showId], auction = a, bidAmountCents = a.minNextBid(),
            ),
            record = false,
        ).userView()
    }
}
