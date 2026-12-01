package com.miniwhatnot

import com.miniwhatnot.auction.BidResult
import com.miniwhatnot.domain.Category
import com.miniwhatnot.domain.ListingStatus
import com.miniwhatnot.safety.Action
import com.miniwhatnot.safety.RemediationKind
import com.miniwhatnot.safety.SeasonWindow
import kotlinx.coroutines.runBlocking
import java.time.MonthDay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SellabilityPolicyTest {

    @Test
    fun `season window handles same-year and wrap-around ranges`() {
        val dec = SeasonWindow("12-29", "12-31")
        assertTrue(dec.contains(MonthDay.of(12, 30)))
        assertFalse(dec.contains(MonthDay.of(12, 1)))
        val wrap = SeasonWindow("12-15", "01-05")
        assertTrue(wrap.contains(MonthDay.of(1, 2)))
        assertTrue(wrap.contains(MonthDay.of(12, 20)))
        assertFalse(wrap.contains(MonthDay.of(2, 1)))
    }

    @Test
    fun `fireworks are blocked for German buyers on Dec 1 but allowed on Dec 30`(): Unit = runBlocking {
        val (_, p) = testPlatform(DEC_1)
        val id = p.liveAuction(Category.FIREWORKS)
        p.user("lena", country = "DE", region = null)
        val r = p.auctions.placeBid(id, "lena", 10_00)
        assertIs<BidResult.Rejected>(r)
        assertEquals(Action.BLOCK, r.decision!!.action)
        assertTrue(r.decision!!.messages.single().contains("Dec 29"))

        val (_, p2) = testPlatform(DEC_30)
        val id2 = p2.liveAuction(Category.FIREWORKS)
        p2.user("lena", country = "DE", region = null)
        assertIs<BidResult.Accepted>(p2.auctions.placeBid(id2, "lena", 10_00))
    }

    @Test
    fun `same listing - California buyer blocked from live plants, New York buyer allowed`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(Category.LIVE_PLANTS)
        p.user("jules", region = "US-CA")
        p.user("maya", region = "US-NY")
        assertIs<BidResult.Rejected>(p.auctions.placeBid(id, "jules", 10_00))
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "maya", 10_00))
    }

    @Test
    fun `UK knife buyer is held with a verify-ID remediation, then allowed after verifying`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(Category.KNIVES)
        p.user("oliver", country = "GB", region = null)
        val r = p.auctions.placeBid(id, "oliver", 10_00)
        assertIs<BidResult.Rejected>(r)
        assertEquals(Action.HOLD, r.decision!!.action)
        assertEquals(RemediationKind.VERIFY_ID, r.decision!!.remediations.single().kind)

        p.store.users.computeIfPresent("oliver") { _, u -> u.copy(idVerified = true) }
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "oliver", 10_00))
    }

    @Test
    fun `listing checkpoint - alcohol removed, supplements live but queued for review, replicas removed`() {
        val (_, p) = testPlatform()
        p.user("s", seller = true)
        assertEquals(ListingStatus.REMOVED, p.marketplace.createListing("s", "Aged bourbon", Category.ALCOHOL, 50_00).listing.status)

        val supp = p.marketplace.createListing("s", "Creatine 500g", Category.SUPPLEMENTS, 20_00)
        assertEquals(ListingStatus.ACTIVE, supp.listing.status)
        assertEquals(Action.FLAG, supp.decision.action)
        assertTrue(p.cases.all().any { it.source == "policy.supplements-review" })

        assertEquals(ListingStatus.REMOVED, p.marketplace.createListing("s", "Jordan 1 Chicago 1:1 rep", Category.SNEAKERS, 50_00).listing.status)
    }

    @Test
    fun `every decision records the policy version it was made under`(): Unit = runBlocking {
        val (_, p) = testPlatform()
        val id = p.liveAuction(Category.LIVE_PLANTS)
        p.user("jules", region = "US-CA")
        p.auctions.placeBid(id, "jules", 10_00)
        val d = p.decisions.recent(1, nonAllowOnly = true).single()
        assertEquals(p.policy.policy.version, d.policyVersion)
        assertTrue(d.reasons.single().internalDetail.isNotBlank())
    }
}
