package com.miniwhatnot.api

import com.miniwhatnot.Platform
import com.miniwhatnot.auction.AuctionException
import com.miniwhatnot.auction.BidResult
import com.miniwhatnot.demo.Simulator
import com.miniwhatnot.domain.AccountControls
import com.miniwhatnot.domain.Auction
import com.miniwhatnot.domain.AuctionMode
import com.miniwhatnot.domain.Category
import com.miniwhatnot.domain.Show
import com.miniwhatnot.domain.User
import com.miniwhatnot.events.eventJson
import com.miniwhatnot.safety.FrictionMetrics
import com.miniwhatnot.safety.Trust
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.close
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable data class CreateShowReq(val title: String, val category: Category)
@Serializable data class CreateListingReq(val title: String, val category: Category, val startingPriceCents: Long)
@Serializable data class StartAuctionReq(val listingId: String, val mode: AuctionMode = AuctionMode.STANDARD, val durationSec: Int = 30)
@Serializable data class BidReq(val amountCents: Long)
@Serializable data class ChatReq(val text: String)
@Serializable data class PauseReq(val minutes: Int)
@Serializable data class ResolveReq(val uphold: Boolean)

@Serializable
data class ControlsReq(
    val dailySpendLimitCents: Long? = null,
    val biddingPausedUntilMs: Long? = null,
    val blockedSellerIds: Set<String> = emptySet(),
    val hideChatFromNewAccounts: Boolean = false,
)

@Serializable
data class ShowSummary(val show: Show, val sellerHandle: String, val auction: Auction?, val viewers: Int)

@Serializable
data class ConsoleUser(val user: User, val trusted: Boolean, val accountAgeHours: Long, val controls: AccountControls)

/**
 * Demo auth: the caller says who they are in X-User-Id (or ?userId= on WebSockets). It's fine
 * for a demo with personas. In a real deployment this would be a verified session token.
 */
fun ApplicationCall.userId(): String =
    request.headers["X-User-Id"] ?: request.queryParameters["userId"] ?: throw AuctionException("UNAUTHENTICATED", "Missing X-User-Id")

fun Route.apiRoutes(p: Platform, hub: ShowHub, console: ConsoleHub, simulator: Simulator) {
    fun summary(s: Show) = ShowSummary(s, p.store.user(s.sellerId)?.handle ?: "?", s.currentAuctionId?.let(p.store.auctions::get), hub.viewers(s.id))

    route("/api") {
        get("/health") { call.respond(mapOf("ok" to "true", "policyVersion" to p.policy.policy.version)) }

        // ---- Identity & account controls -----------------------------------------------------
        get("/users") { call.respond(p.store.users.values.sortedBy { it.handle }) }
        get("/me") { call.respond(p.store.user(call.userId()) ?: throw AuctionException("NOT_FOUND", "Unknown user")) }
        get("/me/controls") { call.respond(p.store.controlsFor(call.userId())) }
        put("/me/controls") {
            val uid = call.userId()
            val r = call.receive<ControlsReq>()
            val c = AccountControls(uid, r.dailySpendLimitCents, r.biddingPausedUntilMs, r.blockedSellerIds, r.hideChatFromNewAccounts)
            p.store.controls[uid] = c // takes effect on the very next request, nothing is cached
            call.respond(c)
        }
        post("/me/controls/pause") {
            val uid = call.userId()
            val mins = call.receive<PauseReq>().minutes.coerceIn(0, 60 * 24 * 30)
            val c = p.store.controlsFor(uid).copy(biddingPausedUntilMs = if (mins == 0) null else p.clock.nowMs() + mins * 60_000L)
            p.store.controls[uid] = c
            call.respond(c)
        }
        /** Stand-in for a real KYC vendor flow. */
        post("/me/verify-id") {
            val uid = call.userId()
            val u = p.store.users.computeIfPresent(uid) { _, u -> u.copy(idVerified = true) } ?: throw AuctionException("NOT_FOUND", "Unknown user")
            call.respond(u)
        }
        /** "Why?" for the user. Only the user-facing view, and only for decisions about you. */
        get("/me/decisions/{id}") {
            val d = p.decisions.get(call.parameters["id"]!!) ?: throw AuctionException("NOT_FOUND", "Unknown decision")
            if (d.subjectUserId != call.userId()) throw AuctionException("NOT_FOUND", "Unknown decision")
            call.respond(d.userView())
        }

        // ---- Shows, listings, auctions ----------------------------------------------------------
        get("/shows") { call.respond(p.store.shows.values.map(::summary).sortedByDescending { it.viewers }) }
        get("/shows/{id}") { call.respond(summary(p.store.shows[call.parameters["id"]!!] ?: throw AuctionException("NOT_FOUND", "Show not found"))) }
        post("/shows") {
            val r = call.receive<CreateShowReq>()
            call.respond(HttpStatusCode.Created, p.marketplace.createShow(call.userId(), r.title, r.category))
        }
        post("/listings") {
            val r = call.receive<CreateListingReq>()
            call.respond(HttpStatusCode.Created, p.marketplace.createListing(call.userId(), r.title, r.category, r.startingPriceCents))
        }
        post("/shows/{id}/auctions") {
            val r = call.receive<StartAuctionReq>()
            val a = p.auctions.start(call.parameters["id"]!!, r.listingId, call.userId(), r.mode, r.durationSec.coerceIn(5, 600) * 1000L)
            call.respond(HttpStatusCode.Created, a)
        }
        get("/auctions/{id}") { call.respond(p.store.auctions[call.parameters["id"]!!] ?: throw AuctionException("NOT_FOUND", "Auction not found")) }
        get("/auctions/{id}/eligibility") { call.respond(p.marketplace.bidEligibility(call.parameters["id"]!!, call.userId())) }
        post("/auctions/{id}/bids") {
            val r: BidResult = p.auctions.placeBid(call.parameters["id"]!!, call.userId(), call.receive<BidReq>().amountCents)
            call.respond(r)
        }
        post("/shows/{id}/chat") { call.respond(p.marketplace.postChat(call.parameters["id"]!!, call.userId(), call.receive<ChatReq>().text)) }

        // ---- Safety console (ops-facing; would sit behind staff SSO) --------------------------
        route("/console") {
            get("/decisions") {
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 100
                val all = call.request.queryParameters["all"] == "true"
                call.respond(p.decisions.recent(limit, nonAllowOnly = !all))
            }
            get("/decisions/{id}") { call.respond(p.decisions.get(call.parameters["id"]!!) ?: throw AuctionException("NOT_FOUND", "Unknown decision")) }
            get("/cases") { call.respond(p.cases.all()) }
            post("/cases/{id}/resolve") {
                call.respond(p.cases.resolve(call.parameters["id"]!!, call.receive<ResolveReq>().uphold) ?: throw AuctionException("NOT_FOUND", "Unknown case"))
            }
            get("/enforcements") { call.respond(p.enforcements.allActive(p.clock.nowMs())) }
            get("/metrics") { call.respond(FrictionMetrics.compute(p.decisions, p.cases, p.enforcements, p.clock.nowMs())) }
            get("/policy") { call.respond(p.policy.policy) }
            post("/policy/reload") { call.respond(p.policy.reload()) }
            get("/users") {
                val now = p.clock.nowMs()
                call.respond(p.store.users.values.sortedBy { it.handle }.map { ConsoleUser(it, Trust.isTrusted(it, now), Trust.accountAgeHours(it, now), p.store.controlsFor(it.id)) })
            }
        }

        // ---- Demo -------------------------------------------------------------------------------
        post("/demo/simulate/{showId}") {
            val scenario = call.request.queryParameters["scenario"] ?: "all"
            simulator.run(call.parameters["showId"]!!, scenario)
            call.respond(HttpStatusCode.Accepted, mapOf("started" to scenario))
        }
    }

    webSocket("/ws/shows/{id}") {
        val showId = call.parameters["id"]!!
        val uid = call.request.queryParameters["userId"] ?: return@webSocket reject()
        val show = p.store.shows[showId] ?: return@webSocket reject()
        val conn = Conn(uid, this)
        val pump = launch { conn.pump() }
        hub.join(showId, conn)
        conn.send(
            eventJson.encodeToString<ShowFrame>(
                ShowFrame.Snapshot(
                    show, p.store.user(show.sellerId)?.handle ?: "?", show.currentAuctionId?.let(p.store.auctions::get),
                    p.store.recentChat(showId), hub.viewers(showId), p.clock.nowMs(),
                ),
            ),
        )
        try {
            for (frame in incoming) {
                if (frame !is Frame.Text) continue
                val msg = runCatching { eventJson.decodeFromString(ClientFrame.serializer(), frame.readText()) }.getOrNull() ?: continue
                runCatching {
                    when (msg) {
                        is ClientFrame.PlaceBid -> when (val r = p.auctions.placeBid(msg.auctionId, uid, msg.amountCents)) {
                            is BidResult.Accepted -> Unit // everyone, the bidder included, sees it via the broadcast
                            is BidResult.Rejected -> conn.send(eventJson.encodeToString<ShowFrame>(ShowFrame.Notice(if (r.decision != null) "safety" else "info", r.message, r.decision)))
                        }
                        is ClientFrame.SendChat -> {
                            val r = p.marketplace.postChat(showId, uid, msg.text)
                            if (!r.visible) conn.send(eventJson.encodeToString<ShowFrame>(ShowFrame.Notice("safety", r.decision.messages.firstOrNull() ?: "Message not posted", r.decision)))
                        }
                    }
                }.onFailure { conn.send(eventJson.encodeToString<ShowFrame>(ShowFrame.Notice("error", it.message ?: "error"))) }
            }
        } finally {
            hub.leave(showId, conn)
            pump.cancel()
        }
    }

    webSocket("/ws/console") {
        val conn = Conn("console", this)
        val pump = launch { conn.pump() }
        console.join(conn)
        try { for (@Suppress("UNUSED_VARIABLE") f in incoming) Unit } finally { console.leave(conn); pump.cancel() }
    }
}

private suspend fun io.ktor.server.websocket.DefaultWebSocketServerSession.reject() =
    close(io.ktor.websocket.CloseReason(io.ktor.websocket.CloseReason.Codes.VIOLATED_POLICY, "bad request"))
