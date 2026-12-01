package com.miniwhatnot.domain

import kotlinx.serialization.Serializable

/** Money is always integer cents. Never floats for money. */
typealias Cents = Long

@Serializable
enum class Category {
    TRADING_CARDS, SPORTS_CARDS, FUNKO, SNEAKERS, VINTAGE_FASHION, COMICS,
    ELECTRONICS, LIVE_PLANTS, KNIVES, FIREWORKS, ALCOHOL, SUPPLEMENTS
}

@Serializable
data class User(
    val id: String,
    val handle: String,
    /** ISO-3166 alpha-2, e.g. "US", "GB", "DE". */
    val country: String,
    /** ISO-3166-2 subdivision, e.g. "US-CA". Optional outside the US. */
    val region: String? = null,
    val createdAtMs: Long,
    val completedOrders: Int = 0,
    /** Passed ID + age verification (step-up flow). */
    val idVerified: Boolean = false,
    val isSeller: Boolean = false,
    /** Device fingerprint. Used for linked-account detection, never shown to clients. */
    @kotlinx.serialization.Transient val deviceId: String = "",
)

@Serializable
data class Listing(
    val id: String,
    val sellerId: String,
    val title: String,
    val category: Category,
    val startingPriceCents: Cents,
    val decisionId: String,
    val status: ListingStatus,
)

@Serializable
enum class ListingStatus { ACTIVE, IN_REVIEW, REMOVED, SOLD }

@Serializable
data class Show(
    val id: String,
    val sellerId: String,
    val title: String,
    val category: Category,
    val status: ShowStatus,
    val currentAuctionId: String? = null,
    val viewerCount: Int = 0,
)

@Serializable
enum class ShowStatus { LIVE, ENDED }

@Serializable
enum class AuctionMode {
    /** Bids in the final seconds extend the clock, so sniping doesn't win. */
    STANDARD,

    /** The clock never extends. Whoever's on top at zero wins. */
    SUDDEN_DEATH,
}

@Serializable
enum class AuctionStatus { RUNNING, SOLD, UNSOLD, CANCELLED }

@Serializable
data class Bid(
    val id: String,
    val auctionId: String,
    val bidderId: String,
    val bidderHandle: String,
    val amountCents: Cents,
    val atMs: Long,
)

@Serializable
data class Auction(
    val id: String,
    val showId: String,
    val listingId: String,
    val sellerId: String,
    val title: String,
    val category: Category,
    val mode: AuctionMode,
    val startingPriceCents: Cents,
    val status: AuctionStatus,
    val endsAtMs: Long,
    val highBid: Bid? = null,
    val bidCount: Int = 0,
) {
    fun minNextBid(): Cents = highBid?.let { it.amountCents + increment(it.amountCents) } ?: startingPriceCents

    companion object {
        /** Tiered increments, like most live-auction houses. */
        fun increment(current: Cents): Cents = when {
            current < 10_00 -> 1_00
            current < 100_00 -> 2_00
            current < 500_00 -> 5_00
            current < 1_000_00 -> 10_00
            else -> 25_00
        }
    }
}

@Serializable
data class ChatMessage(
    val id: String,
    val showId: String,
    val userId: String,
    val handle: String,
    val text: String,
    val atMs: Long,
)

/**
 * Controls a user sets on their own account. They are read on every request rather than
 * cached, so a change applies to the very next bid.
 */
@Serializable
data class AccountControls(
    val userId: String,
    /** Max total of winning + currently-leading bids per rolling 24h. null = no limit. */
    val dailySpendLimitCents: Cents? = null,
    /** Self-imposed bidding pause ("take a break"). Epoch ms, null = not paused. */
    val biddingPausedUntilMs: Long? = null,
    val blockedSellerIds: Set<String> = emptySet(),
    /** Hide chat from accounts younger than 7 days in my own shows (sellers). */
    val hideChatFromNewAccounts: Boolean = false,
)
