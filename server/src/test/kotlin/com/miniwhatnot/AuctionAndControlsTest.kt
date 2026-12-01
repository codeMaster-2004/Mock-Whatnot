package com.miniwhatnot

import com.miniwhatnot.auction.AuctionService
import com.miniwhatnot.auction.BidResult
import com.miniwhatnot.domain.AccountControls
import com.miniwhatnot.domain.AuctionMode
import com.miniwhatnot.domain.AuctionStatus
import com.miniwhatnot.safety.Action
import com.miniwhatnot.safety.CaseStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AuctionAndControlsTest {

    @Test
    fun `bids must meet the tiered increment`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(start = 10_00)
        p.user("a"); p.user("b")
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "a", 10_00))
        val low = p.auctions.placeBid(id, "b", 11_00)
        assertIs<BidResult.Rejected>(low); assertEquals("BID_TOO_LOW", low.code)
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "b", 12_00))
    }

    @Test
    fun `standard auctions extend on late bids, sudden death never does`(): Unit = runBlocking {
        val (clock, p) = testPlatform()
        val id = p.liveAuction(durationMs = 30_000)
        p.user("a")
        clock.advance(27_000) // 3s left
        val r = p.auctions.placeBid(id, "a", 10_00) as BidResult.Accepted
        assertEquals(clock.now + AuctionService.ANTI_SNIPE_MS, r.auction.endsAtMs)

        val (clock2, p2) = testPlatform()
        val id2 = p2.liveAuction(mode = AuctionMode.SUDDEN_DEATH, durationMs = 30_000)
        val originalEnd = p2.store.auctions[id2]!!.endsAtMs
        p2.user("a")
        clock2.advance(29_000)
        val r2 = p2.auctions.placeBid(id2, "a", 10_00) as BidResult.Accepted
        assertEquals(originalEnd, r2.auction.endsAtMs)
    }

    @Test
    fun `concurrent bids at the same price - exactly one wins`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(start = 10_00)
        (1..20).forEach { p.user("u$it") }
        val results = (1..20).map { i -> async { p.auctions.placeBid(id, "u$i", 10_00) } }.awaitAll()
        assertEquals(1, results.count { it is BidResult.Accepted })
        assertEquals(1, p.store.auctions[id]!!.bidCount)
    }

    @Test
    fun `closing creates an order for the winner`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction()
        p.user("a")
        p.auctions.placeBid(id, "a", 10_00)
        p.auctions.forceCloseForTest(id)
        assertEquals(AuctionStatus.SOLD, p.store.auctions[id]!!.status)
        assertEquals("a", p.store.orders.single().buyerId)
    }

    @Test
    fun `spending limit applies to the very next bid after the user sets it`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(start = 10_00)
        p.user("maya"); p.user("other")
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "maya", 10_00))
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "other", 12_00))

        p.store.controls["maya"] = AccountControls("maya", dailySpendLimitCents = 13_00)
        val r = p.auctions.placeBid(id, "maya", 14_00)
        assertIs<BidResult.Rejected>(r)
        assertTrue(r.message.contains("daily limit"))
    }

    @Test
    fun `spending limit counts leading bids in other auctions`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val a1 = p.liveAuction(start = 40_00)
        p.store.shows["show2"] = p.store.shows["show1"]!!.copy(id = "show2", currentAuctionId = null)
        val l2 = p.marketplace.createListing("seller", "Second lot", p.store.auctions[a1]!!.category, 40_00).listing
        val a2 = p.auctions.start("show2", l2.id, "seller", AuctionMode.STANDARD, 60_000).id
        p.user("maya")
        p.store.controls["maya"] = AccountControls("maya", dailySpendLimitCents = 50_00)
        assertIs<BidResult.Accepted>(p.auctions.placeBid(a1, "maya", 40_00))
        assertIs<BidResult.Rejected>(p.auctions.placeBid(a2, "maya", 40_00))
    }

    @Test
    fun `bidding pause and blocked sellers are enforced`(): Unit = runBlocking {
        val (clock, p) = testPlatform()
        val id = p.liveAuction(durationMs = 10 * 60_000)
        p.user("a")
        p.store.controls["a"] = AccountControls("a", biddingPausedUntilMs = clock.now + 60_000)
        assertIs<BidResult.Rejected>(p.auctions.placeBid(id, "a", 10_00))
        clock.advance(61_000)
        p.store.controls["a"] = AccountControls("a", blockedSellerIds = setOf("seller"))
        assertIs<BidResult.Rejected>(p.auctions.placeBid(id, "a", 10_00))
        p.store.controls["a"] = AccountControls("a")
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "a", 10_00))
    }

    @Test
    fun `shill bid from the seller's device is blocked, vaguely worded, and opens a case`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(sellerDevice = "dev_X")
        p.user("alt", device = "dev_X")
        val r = p.auctions.placeBid(id, "alt", 10_00) as BidResult.Rejected
        assertEquals(Action.BLOCK, r.decision!!.action)
        assertTrue("device" !in r.message.lowercase(), "user message must not leak the detection signal")
        val case = p.cases.all().single { it.source == "risk.linked-account-bid" }
        assertEquals(CaseStatus.OPEN, case.status)
    }

    @Test
    fun `new account gets step-up friction on big bids, not small ones`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(start = 10_00)
        p.user("fresh", ageDays = 0, orders = 0)
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "fresh", 10_00))
        p.user("x")
        p.auctions.placeBid(id, "x", 12_00)
        val big = p.auctions.placeBid(id, "fresh", 300_00) as BidResult.Rejected
        assertEquals(Action.HOLD, big.decision!!.action)
    }

    @Test
    fun `friction metrics separate trusted-user hits`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(com.miniwhatnot.domain.Category.LIVE_PLANTS)
        p.user("trustedCA", region = "US-CA", ageDays = 400, orders = 50)
        p.auctions.placeBid(id, "trustedCA", 10_00)
        val m = com.miniwhatnot.safety.FrictionMetrics.compute(p.decisions, p.cases, p.enforcements, p.clock.nowMs())
        val rule = m.rules.single { it.ruleId == "policy.live-plants-agricultural-quarantine" }
        assertEquals(1, rule.trustedUserHits)
        assertEquals(1.0, rule.trustedHitRate)
    }
}
