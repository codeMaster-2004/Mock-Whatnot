package com.miniwhatnot.demo

import com.miniwhatnot.Platform
import com.miniwhatnot.domain.AccountControls
import com.miniwhatnot.domain.AuctionMode
import com.miniwhatnot.domain.AuctionStatus
import com.miniwhatnot.domain.Category
import com.miniwhatnot.domain.Show
import com.miniwhatnot.domain.ShowStatus
import com.miniwhatnot.domain.User
import com.miniwhatnot.events.AuctionClosed
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

private const val HOUR = 60 * 60 * 1000L
private const val DAY = 24 * HOUR

data class Lot(val title: String, val startCents: Long, val mode: AuctionMode = AuctionMode.STANDARD)

/**
 * Demo personas. Each one exists to exercise a specific safety path, and the README walks
 * through them.
 */
object Seed {
    private val log = LoggerFactory.getLogger(Seed::class.java)

    val lots = mapOf(
        "show_pokemon" to listOf(
            Lot("Charizard ex 199/165 SIR · PSA 10", 50_00),
            Lot("Scarlet & Violet 151 Booster Bundle (sealed)", 30_00, AuctionMode.SUDDEN_DEATH),
            Lot("Umbreon VMAX Alt Art 215/203 · raw NM", 120_00),
            Lot("Mystery Slab Pull · $1 start", 1_00, AuctionMode.SUDDEN_DEATH),
        ),
        "show_plants" to listOf(
            Lot("Monstera Thai Constellation · 4\" pot", 40_00),
            Lot("Philodendron Pink Princess · rooted cutting", 18_00, AuctionMode.SUDDEN_DEATH),
            Lot("Anthurium warocqueanum · juvenile", 65_00),
        ),
        "show_edc" to listOf(
            Lot("Benchmade Bugout 535 · CF-Elite", 90_00),
            Lot("Spyderco Para 3 · S45VN", 70_00, AuctionMode.SUDDEN_DEATH),
            Lot("Vintage Case XX Trapper · 1970s", 35_00),
        ),
        "show_nye" to listOf(
            Lot("Silvester Batterie · 100 Schuss (F2)", 25_00),
            Lot("Fontänen-Set · 12 Stück (F2)", 12_00, AuctionMode.SUDDEN_DEATH),
        ),
    )

    fun load(p: Platform) {
        val now = p.clock.nowMs()
        fun u(id: String, handle: String, country: String, region: String?, ageDays: Double, orders: Int, seller: Boolean = false, device: String = "dev_$id", verified: Boolean = false) {
            p.store.users[id] = User(id, handle, country, region, now - (ageDays * DAY).toLong(), orders, verified, seller, device)
        }
        // Sellers
        u("u_pokevault", "pokevault", "US", "US-NY", 700.0, 1200, seller = true, device = "dev_pokevault", verified = true)
        u("u_greenthumb", "greenthumb_plants", "US", "US-OR", 400.0, 380, seller = true, verified = true)
        u("u_edc", "edc_supply_co", "US", "US-TX", 500.0, 900, seller = true, verified = true)
        u("u_fritz", "feuerwerk_fritz", "DE", null, 300.0, 210, seller = true, verified = true)
        // Personas you can switch into in the app
        u("u_maya", "maya_collects", "US", "US-NY", 420.0, 64)
        u("u_jules", "jules_in_la", "US", "US-CA", 365.0, 41)
        u("u_oliver", "oliver_uk", "GB", null, 200.0, 22)
        u("u_lena", "lena_berlin", "DE", null, 260.0, 18)
        u("u_fresh", "fresh_account_22", "US", "US-NJ", 2.0 / 24, 0)
        // Bad actors (used by the simulator)
        u("u_pv_alt", "slab_hunter_99", "US", "US-NY", 45.0, 3, device = "dev_pokevault")
        u("u_quickflip", "quickflip_deals", "US", "US-FL", 3.0, 0)
        u("u_ring_a", "ring_member_a", "US", "US-NV", 12.0, 1, device = "dev_ring")
        u("u_ring_b", "ring_member_b", "US", "US-NV", 11.0, 0, device = "dev_ring")
        u("u_sniper", "turbo_sniper", "US", "US-AZ", 20.0, 2)
        // Ambient bidders that keep the shows lively
        u("u_amb1", "cardshark_dan", "US", "US-FL", 900.0, 310)
        u("u_amb2", "slabqueen", "US", "US-WA", 640.0, 150)
        u("u_amb3", "aroid_annie", "US", "US-OR", 500.0, 88)
        u("u_amb4", "blade_bob", "US", "US-TX", 380.0, 52)
        u("u_amb5", "kai_aus_koeln", "DE", null, 220.0, 30)
        u("u_amb6", "pacific_pete", "US", "US-CA", 300.0, 40)

        // A seller who turned on the new-account chat shield
        p.store.controls["u_pokevault"] = AccountControls("u_pokevault", hideChatFromNewAccounts = true)

        fun show(id: String, seller: String, title: String, cat: Category) {
            p.store.shows[id] = Show(id, seller, title, cat, ShowStatus.LIVE)
        }
        show("show_pokemon", "u_pokevault", "Friday Night Pokémon Breaks ⚡️", Category.TRADING_CARDS)
        show("show_plants", "u_greenthumb", "Rare Aroid Drop 🌿", Category.LIVE_PLANTS)
        show("show_edc", "u_edc", "EDC Knife Night 🔪", Category.KNIVES)
        show("show_nye", "u_fritz", "Silvester Countdown 🎆", Category.FIREWORKS)
    }

    /** Keeps every show running: when a lot closes, the next one starts a few seconds later. */
    fun startDirector(p: Platform, lotDurationMs: Long = 45_000, gapMs: Long = 6_000) {
        val cursor = ConcurrentHashMap<String, Int>()
        fun next(showId: String) {
            val show = p.store.shows[showId] ?: return
            val queue = lots[showId] ?: return
            val i = cursor.merge(showId, 1, Int::plus)!! - 1
            val lot = queue[i % queue.size]
            val r = p.marketplace.createListing(show.sellerId, lot.title, show.category, lot.startCents)
            runCatching { p.auctions.start(showId, r.listing.id, show.sellerId, lot.mode, lotDurationMs) }
                .onFailure { log.warn("director couldn't start lot in $showId: ${it.message}") }
        }
        lots.keys.forEach(::next)
        p.scope.launch {
            p.bus.events.collect { e ->
                if (e is AuctionClosed && e.showId in lots) launch { delay(gapMs); next(e.showId) }
            }
        }
    }

    /** Background bidders, so the shows look alive. Their bids go through the safety engine like anyone else's. */
    fun startAmbientBidders(p: Platform) {
        val ambient = listOf("u_amb1", "u_amb2", "u_amb3", "u_amb4", "u_amb5", "u_amb6")
        p.scope.launch {
            while (true) {
                delay((2_500L..6_000L).random())
                val running = p.store.auctions.values.filter { it.status == AuctionStatus.RUNNING }
                val a = running.randomOrNull() ?: continue
                // Bid a bit less as the price climbs, so lots settle at believable prices.
                val pressure = (a.highBid?.amountCents ?: 0) / (a.startingPriceCents * 4.0 + 1)
                if (Math.random() < pressure) continue
                val bidder = ambient.filter { it != a.highBid?.bidderId }.random()
                runCatching { p.auctions.placeBid(a.id, bidder, a.minNextBid()) }
            }
        }
    }
}
