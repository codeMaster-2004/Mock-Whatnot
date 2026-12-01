package com.miniwhatnot

import com.miniwhatnot.api.ConsoleHub
import com.miniwhatnot.api.ShowHub
import com.miniwhatnot.api.apiRoutes
import com.miniwhatnot.auction.AuctionException
import com.miniwhatnot.demo.Seed
import com.miniwhatnot.demo.Simulator
import com.miniwhatnot.events.eventJson
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.callloging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import kotlinx.serialization.Serializable
import java.io.File
import java.time.Duration

@Serializable
data class ApiError(val code: String, val message: String)

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val platform = Platform(
        eventLogFile = File(System.getenv("EVENT_LOG") ?: "data/events.ndjson"),
        policyFile = System.getenv("POLICY_FILE")?.let(::File),
    )
    if (System.getenv("DEMO_SEED") != "false") {
        Seed.load(platform)
        Seed.startDirector(platform)
        if (System.getenv("DEMO_AMBIENT") != "false") Seed.startAmbientBidders(platform)
    }
    embeddedServer(Netty, port = port, host = "0.0.0.0") { module(platform) }.start(wait = true)
}

fun Application.module(platform: Platform) {
    install(ContentNegotiation) { json(eventJson) }
    install(WebSockets) {
        pingPeriod = Duration.ofSeconds(15)
        timeout = Duration.ofSeconds(30)
    }
    install(CORS) {
        anyHost()
        allowHeader(HttpHeaders.ContentType)
        allowHeader("X-User-Id")
        allowMethod(HttpMethod.Put)
    }
    install(CallLogging) { filter { it.request.path().startsWith("/api") } }
    install(StatusPages) {
        exception<AuctionException> { call, e ->
            val status = when (e.code) {
                "NOT_FOUND" -> HttpStatusCode.NotFound
                "FORBIDDEN" -> HttpStatusCode.Forbidden
                "UNAUTHENTICATED", "UNKNOWN_USER" -> HttpStatusCode.Unauthorized
                "CONFLICT" -> HttpStatusCode.Conflict
                else -> HttpStatusCode.UnprocessableEntity
            }
            call.respond(status, ApiError(e.code, e.message ?: e.code))
        }
        exception<IllegalArgumentException> { call, e -> call.respond(HttpStatusCode.BadRequest, ApiError("BAD_REQUEST", e.message ?: "bad request")) }
        exception<io.ktor.server.plugins.BadRequestException> { call, e -> call.respond(HttpStatusCode.BadRequest, ApiError("BAD_REQUEST", e.message ?: "bad request")) }
    }

    val hub = ShowHub(platform.bus, platform.scope, { platform.store.auctions[it]?.title ?: "" }, { platform.store.user(it)?.handle }).also { it.start() }
    val console = ConsoleHub(platform.bus, platform.scope).also { it.start() }
    val simulator = Simulator(platform)

    routing {
        apiRoutes(platform, hub, console, simulator)
        staticResources("/", "static")
    }
}
