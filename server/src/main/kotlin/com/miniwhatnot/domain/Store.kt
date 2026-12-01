package com.miniwhatnot.domain

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

fun interface Clock {
    fun nowMs(): Long

    companion object {
        val SYSTEM = Clock { System.currentTimeMillis() }
    }
}

object Ids {
    fun next(prefix: String) = prefix + "_" + UUID.randomUUID().toString().replace("-", "").take(12)
}

@kotlinx.serialization.Serializable
data class Order(val id: String, val auctionId: String, val buyerId: String, val sellerId: String, val priceCents: Cents, val atMs: Long)

/**
 * In-memory persistence. Everything goes through this class, so swapping in Postgres later
 * only touches one file. Writes to a single auction are serialized by AuctionService.
 */
class Store {
    val users = ConcurrentHashMap<String, User>()
    val listings = ConcurrentHashMap<String, Listing>()
    val shows = ConcurrentHashMap<String, Show>()
    val auctions = ConcurrentHashMap<String, Auction>()
    val controls = ConcurrentHashMap<String, AccountControls>()
    val orders = CopyOnWriteArrayList<Order>()
    private val chat = ConcurrentHashMap<String, CopyOnWriteArrayList<ChatMessage>>()

    fun user(id: String): User? = users[id]
    fun controlsFor(userId: String): AccountControls = controls[userId] ?: AccountControls(userId)

    fun addChat(m: ChatMessage) {
        val list = chat.getOrPut(m.showId) { CopyOnWriteArrayList() }
        list.add(m)
        while (list.size > 200) list.removeAt(0)
    }

    fun recentChat(showId: String, n: Int = 30): List<ChatMessage> = chat[showId]?.takeLast(n) ?: emptyList()

    /**
     * What this user is on the hook for in the last 24h: auctions they won, plus auctions
     * they're currently winning. This is the number a spending limit has to protect.
     */
    fun spendExposureCents(userId: String, nowMs: Long, excludingAuctionId: String? = null): Cents {
        val since = nowMs - 24 * 60 * 60 * 1000L
        val won = orders.filter { it.buyerId == userId && it.atMs >= since }.sumOf { it.priceCents }
        val leading = auctions.values
            .filter { it.status == AuctionStatus.RUNNING && it.id != excludingAuctionId && it.highBid?.bidderId == userId }
            .sumOf { it.highBid!!.amountCents }
        return won + leading
    }
}
