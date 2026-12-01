package com.miniwhatnot

import com.miniwhatnot.domain.AuctionMode
import com.miniwhatnot.domain.Category
import com.miniwhatnot.domain.Clock
import com.miniwhatnot.domain.Show
import com.miniwhatnot.domain.ShowStatus
import com.miniwhatnot.domain.User
import java.time.ZonedDateTime
import java.time.ZoneOffset

class TestClock(var now: Long) : Clock {
    override fun nowMs() = now
    fun advance(ms: Long) { now += ms }
}

const val DAY = 24 * 60 * 60 * 1000L

/** Dec 1 2026, 12:00 UTC: outside the German fireworks window. */
val DEC_1: Long = ZonedDateTime.of(2026, 12, 1, 12, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
val DEC_30: Long = ZonedDateTime.of(2026, 12, 30, 12, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

fun testPlatform(now: Long = DEC_1, detectors: Boolean = false) = TestClock(now).let { it to Platform(clock = it, startDetectors = detectors) }

fun Platform.user(
    id: String, country: String = "US", region: String? = "US-NY", ageDays: Int = 365, orders: Int = 20,
    seller: Boolean = false, device: String = "dev_$id", verified: Boolean = false,
): User = User(id, id, country, region, clock.nowMs() - ageDays * DAY, orders, verified, seller, device).also { store.users[id] = it }

/** A seller, their live show, and a running auction for [category]. Returns the auction id. */
fun Platform.liveAuction(
    category: Category = Category.TRADING_CARDS, start: Long = 10_00, mode: AuctionMode = AuctionMode.STANDARD,
    durationMs: Long = 60_000, sellerDevice: String = "dev_seller",
): String {
    user("seller", seller = true, device = sellerDevice)
    store.shows["show1"] = Show("show1", "seller", "Test show", category, ShowStatus.LIVE)
    val listing = marketplace.createListing("seller", "Test lot", category, start).listing
    return auctions.start("show1", listing.id, "seller", mode, durationMs).id
}
