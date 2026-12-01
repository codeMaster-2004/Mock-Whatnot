package com.miniwhatnot.demo

import com.miniwhatnot.Platform
import com.miniwhatnot.domain.AuctionStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Scripted abuse, so the Safety Console has something real to show. Every action here goes
 * through the same public services a phone would call. Nothing writes straight to the safety
 * stores.
 */
class Simulator(private val p: Platform) {

    fun run(showId: String, scenario: String) {
        p.scope.launch {
            when (scenario) {
                "shill" -> shill(showId)
                "ring" -> ring(showId)
                "scam" -> scam(showId)
                "velocity" -> velocity(showId)
                else -> {
                    scam(showId); delay(1_500)
                    shill(showId); delay(1_500)
                    ring(showId); delay(1_500)
                    velocity(showId)
                }
            }
        }
    }

    private fun running(showId: String) =
        p.store.shows[showId]?.currentAuctionId?.let(p.store.auctions::get)?.takeIf { it.status == AuctionStatus.RUNNING }

    /** The seller's alt account (same device) tries to bid up their own lot. */
    private suspend fun shill(showId: String) {
        val a = running(showId) ?: return
        p.auctions.placeBid(a.id, "u_pv_alt", a.minNextBid())
    }

    /** Two linked buyer accounts bid against each other. */
    private suspend fun ring(showId: String) {
        repeat(2) {
            listOf("u_ring_a", "u_ring_b").forEach { uid ->
                val a = running(showId) ?: return
                p.auctions.placeBid(a.id, uid, a.minNextBid())
                delay(700)
            }
        }
    }

    /** The classic "pay me on Venmo, skip the fees" scam in chat, plus a contact-info drop. */
    private suspend fun scam(showId: String) {
        listOf(
            "anyone want this cheaper? venmo me and skip the fees 🔥",
            "seriously dm me to pay, way better price",
            "text me 415-555-0134 for deals",
        ).forEach {
            runCatching { p.marketplace.postChat(showId, "u_quickflip", it) }
            delay(900)
        }
    }

    /** A script hammering the bid endpoint. */
    private suspend fun velocity(showId: String) {
        repeat(14) {
            val a = running(showId) ?: return
            p.auctions.placeBid(a.id, "u_sniper", a.minNextBid())
            delay(250)
        }
    }
}
