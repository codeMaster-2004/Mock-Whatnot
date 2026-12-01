package com.miniwhatnot

import com.miniwhatnot.auction.BidResult
import com.miniwhatnot.safety.CaseStatus
import com.miniwhatnot.safety.EnforcementKind
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DetectorsAndApiTest {

    private suspend fun eventually(block: () -> Boolean) = withTimeout(3_000) { while (!block()) delay(20) }

    @Test
    fun `off-platform payment chat is held, repeat offender is muted, mute blocks the next message`(): Unit = runBlocking {
        val (clock, p) = testPlatform(detectors = true)
        p.liveAuction()
        p.user("scammer", ageDays = 3, orders = 0)
        delay(100) // let detector collectors subscribe

        val first = p.marketplace.postChat("show1", "scammer", "venmo me and skip the fees")
        assertFalse(first.visible)
        p.marketplace.postChat("show1", "scammer", "dm me to pay")
        eventually { p.enforcements.active("scammer", EnforcementKind.CHAT_MUTE, "show1", clock.now) != null }

        val third = p.marketplace.postChat("show1", "scammer", "hello everyone!")
        assertFalse(third.visible, "muted user can't post even clean messages")
        assertTrue(p.store.recentChat("show1").isEmpty())
    }

    @Test
    fun `bid velocity suspends bidding, overturning the case lifts it`(): Unit = runBlocking {
        val (clock, p) = testPlatform(detectors = true)
        val id = p.liveAuction()
        p.user("bot"); p.user("other")
        delay(100)
        repeat(10) { p.auctions.placeBid(id, "bot", 1_00) } // too low, but attempts still count
        eventually { p.enforcements.active("bot", EnforcementKind.BID_SUSPENSION, null, clock.now) != null }
        val r = p.auctions.placeBid(id, "bot", 10_00)
        assertIs<BidResult.Rejected>(r)

        val case = p.cases.all().single { it.source == "detector.bid-velocity" }
        p.cases.resolve(case.id, uphold = false)
        assertEquals(CaseStatus.OVERTURNED, p.cases.get(case.id)!!.status)
        assertNull(p.enforcements.active("bot", EnforcementKind.BID_SUSPENSION, null, clock.now))
        assertIs<BidResult.Accepted>(p.auctions.placeBid(id, "bot", 10_00))
    }

    @Test
    fun `linked buyer accounts bidding each other up are queued for review`(): Unit = runBlocking {
        val (_, p) = testPlatform(detectors = true)
        val id = p.liveAuction()
        p.user("ringA", device = "dev_ring"); p.user("ringB", device = "dev_ring")
        delay(100)
        p.auctions.placeBid(id, "ringA", 10_00)
        p.auctions.placeBid(id, "ringB", 12_00)
        eventually { p.cases.all().count { it.source == "detector.linked-bidders" } == 2 }
    }

    @Test
    fun `HTTP API - list shows, rejected bid explains itself, user can only read their own decisions`() = testApplication {
        val (_, p) = testPlatform()
        val auctionId = p.liveAuction(com.miniwhatnot.domain.Category.LIVE_PLANTS)
        p.user("jules", region = "US-CA")
        p.user("maya")
        application { module(p) }

        assertTrue(client.get("/api/shows").bodyAsText().contains("show1"))

        val body = client.post("/api/auctions/$auctionId/bids") {
            header("X-User-Id", "jules"); contentType(ContentType.Application.Json); setBody("""{"amountCents":1000}""")
        }.bodyAsText()
        assertTrue(body.contains("\"type\":\"rejected\""), body)
        assertTrue(body.contains("agricultural quarantine"), body)
        assertFalse(body.contains("phytosanitary"), "internal rationale must not reach the client: $body")

        val decisionId = p.decisions.recent(1, true).single().id
        assertEquals(HttpStatusCode.OK, client.get("/api/me/decisions/$decisionId") { header("X-User-Id", "jules") }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/me/decisions/$decisionId") { header("X-User-Id", "maya") }.status)
        assertNotNull(client.get("/api/console/metrics").bodyAsText().contains("trustedInterventionRate"))
    }
}
