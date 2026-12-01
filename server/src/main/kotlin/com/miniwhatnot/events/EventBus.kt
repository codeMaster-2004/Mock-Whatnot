package com.miniwhatnot.events

import com.miniwhatnot.domain.Auction
import com.miniwhatnot.domain.Bid
import com.miniwhatnot.domain.Cents
import com.miniwhatnot.domain.ChatMessage
import com.miniwhatnot.safety.Case
import com.miniwhatnot.safety.Decision
import com.miniwhatnot.safety.Enforcement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Everything that happens on the platform is a [DomainEvent]. The auction engine and safety
 * engine publish them, while detectors, the console and the warehouse sink consume them.
 * Here it's an in-process SharedFlow. In production it would be Kafka or similar.
 */
@Serializable
sealed interface DomainEvent {
    val atMs: Long
}

@Serializable @SerialName("bid_accepted")
data class BidAccepted(val bid: Bid, val showId: String, val sellerId: String, override val atMs: Long) : DomainEvent

@Serializable @SerialName("bid_rejected")
data class BidRejected(
    val auctionId: String, val showId: String, val bidderId: String, val amountCents: Cents,
    val decisionId: String?, val reason: String, override val atMs: Long,
) : DomainEvent

@Serializable @SerialName("auction_closed")
data class AuctionClosed(
    val auctionId: String, val showId: String, val sellerId: String, val winnerId: String?,
    val priceCents: Cents?, override val atMs: Long,
) : DomainEvent

/** Full auction state after any change (start, bid, extension, close). Live clients render from this. */
@Serializable @SerialName("auction_updated")
data class AuctionUpdated(val auction: Auction, override val atMs: Long) : DomainEvent

@Serializable @SerialName("chat_posted")
data class ChatPosted(val message: ChatMessage, val visible: Boolean, val decisionId: String, override val atMs: Long) : DomainEvent

@Serializable @SerialName("safety_decision")
data class DecisionMade(val decision: Decision, override val atMs: Long) : DomainEvent

@Serializable @SerialName("enforcement_applied")
data class EnforcementApplied(val enforcement: Enforcement, override val atMs: Long) : DomainEvent

@Serializable @SerialName("case_updated")
data class CaseUpdated(val case: Case, override val atMs: Long) : DomainEvent

val eventJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    classDiscriminator = "type"
}

class EventBus {
    private val flow = MutableSharedFlow<DomainEvent>(
        extraBufferCapacity = 10_000,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<DomainEvent> = flow

    fun publish(event: DomainEvent) {
        flow.tryEmit(event)
    }
}

/**
 * Appends every event as NDJSON. This is the "warehouse landing zone" that the dbt project in
 * /analytics reads from (via DuckDB locally, standing in for Snowflake + a loader).
 */
class NdjsonSink(private val file: File) {
    private val log = LoggerFactory.getLogger(NdjsonSink::class.java)

    fun start(scope: CoroutineScope, bus: EventBus) {
        file.parentFile?.mkdirs()
        scope.launch {
            bus.events.collect { e ->
                runCatching { file.appendText(eventJson.encodeToString<DomainEvent>(e) + "\n") }
                    .onFailure { log.warn("event sink write failed", it) }
            }
        }
    }
}
