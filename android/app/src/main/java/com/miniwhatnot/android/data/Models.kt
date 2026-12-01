package com.miniwhatnot.android.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Client-side mirrors of the server's JSON. Kept deliberately loose (ignoreUnknownKeys), so the
// server can add fields without breaking older app versions already in the store.

@Serializable
data class User(
    val id: String,
    val handle: String,
    val country: String,
    val region: String? = null,
    val createdAtMs: Long,
    val completedOrders: Int = 0,
    val idVerified: Boolean = false,
    val isSeller: Boolean = false,
)

@Serializable
data class Show(val id: String, val sellerId: String, val title: String, val category: String, val status: String, val currentAuctionId: String? = null)

@Serializable
data class Bid(val id: String, val auctionId: String, val bidderId: String, val bidderHandle: String, val amountCents: Long, val atMs: Long)

@Serializable
data class Auction(
    val id: String,
    val showId: String,
    val sellerId: String,
    val title: String,
    val category: String,
    val mode: String,
    val startingPriceCents: Long,
    val status: String,
    val endsAtMs: Long,
    val highBid: Bid? = null,
    val bidCount: Int = 0,
) {
    val running get() = status == "RUNNING"
    val suddenDeath get() = mode == "SUDDEN_DEATH"

    /** Mirrors the server's tiered increments, so the button shows the right amount. The server re-validates anyway. */
    fun minNextBid(): Long = highBid?.let { it.amountCents + increment(it.amountCents) } ?: startingPriceCents

    private fun increment(c: Long) = when {
        c < 10_00 -> 1_00
        c < 100_00 -> 2_00
        c < 500_00 -> 5_00
        c < 1_000_00 -> 10_00
        else -> 25_00
    }.toLong()
}

@Serializable
data class ShowSummary(val show: Show, val sellerHandle: String, val auction: Auction? = null, val viewers: Int = 0)

@Serializable
data class ChatMessage(val id: String, val showId: String, val userId: String, val handle: String, val text: String, val atMs: Long)

@Serializable
data class Remediation(val kind: String, val label: String)

/** The user-facing view of a safety decision: what happened, and what you can do about it. */
@Serializable
data class UserDecision(val id: String, val action: String, val messages: List<String>, val remediations: List<Remediation> = emptyList()) {
    val blocksAction get() = action == "HOLD" || action == "BLOCK"
}

@Serializable
data class AccountControls(
    val userId: String,
    val dailySpendLimitCents: Long? = null,
    val biddingPausedUntilMs: Long? = null,
    val blockedSellerIds: Set<String> = emptySet(),
    val hideChatFromNewAccounts: Boolean = false,
)

@Serializable
data class PauseReq(val minutes: Int)

@Serializable
sealed interface ShowFrame {
    @Serializable @SerialName("snapshot")
    data class Snapshot(val show: Show, val sellerHandle: String, val auction: Auction? = null, val chat: List<ChatMessage>, val viewers: Int, val serverTimeMs: Long) : ShowFrame

    @Serializable @SerialName("auction")
    data class AuctionState(val auction: Auction, val serverTimeMs: Long) : ShowFrame

    @Serializable @SerialName("bid")
    data class NewBid(val bid: Bid) : ShowFrame

    @Serializable @SerialName("sold")
    data class Sold(val auctionId: String, val title: String, val winnerHandle: String? = null, val priceCents: Long? = null) : ShowFrame

    @Serializable @SerialName("chat")
    data class Chat(val message: ChatMessage) : ShowFrame

    @Serializable @SerialName("viewers")
    data class Viewers(val count: Int) : ShowFrame

    @Serializable @SerialName("notice")
    data class Notice(val level: String, val text: String, val decision: UserDecision? = null) : ShowFrame
}

@Serializable
sealed interface ClientFrame {
    @Serializable @SerialName("bid")
    data class PlaceBid(val auctionId: String, val amountCents: Long) : ClientFrame

    @Serializable @SerialName("chat")
    data class SendChat(val text: String) : ClientFrame
}

fun Long.asMoney(): String = if (this % 100 == 0L) "$" + "%,d".format(this / 100) else "$" + "%,.2f".format(this / 100.0)
