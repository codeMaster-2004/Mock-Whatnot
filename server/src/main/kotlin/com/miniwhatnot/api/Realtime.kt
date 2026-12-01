package com.miniwhatnot.api

import com.miniwhatnot.domain.Auction
import com.miniwhatnot.domain.Bid
import com.miniwhatnot.domain.ChatMessage
import com.miniwhatnot.domain.Show
import com.miniwhatnot.events.AuctionClosed
import com.miniwhatnot.events.AuctionUpdated
import com.miniwhatnot.events.BidAccepted
import com.miniwhatnot.events.ChatPosted
import com.miniwhatnot.events.DomainEvent
import com.miniwhatnot.events.EnforcementApplied
import com.miniwhatnot.events.EventBus
import com.miniwhatnot.events.eventJson
import com.miniwhatnot.safety.UserDecision
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.concurrent.ConcurrentHashMap

/** Server → client frames on /ws/shows/{id}. Discriminated by "type". */
@Serializable
sealed interface ShowFrame {
    @Serializable @SerialName("snapshot")
    data class Snapshot(val show: Show, val sellerHandle: String, val auction: Auction?, val chat: List<ChatMessage>, val viewers: Int, val serverTimeMs: Long) : ShowFrame

    @Serializable @SerialName("auction")
    data class AuctionState(val auction: Auction, val serverTimeMs: Long) : ShowFrame

    @Serializable @SerialName("bid")
    data class NewBid(val bid: Bid) : ShowFrame

    @Serializable @SerialName("sold")
    data class Sold(val auctionId: String, val title: String, val winnerHandle: String?, val priceCents: Long?) : ShowFrame

    @Serializable @SerialName("chat")
    data class Chat(val message: ChatMessage) : ShowFrame

    @Serializable @SerialName("viewers")
    data class Viewers(val count: Int) : ShowFrame

    /** Private to one user: "your bid was blocked, here's why", "you've been muted", and so on. */
    @Serializable @SerialName("notice")
    data class Notice(val level: String, val text: String, val decision: UserDecision? = null) : ShowFrame
}

/** Client → server frames. */
@Serializable
sealed interface ClientFrame {
    @Serializable @SerialName("bid")
    data class PlaceBid(val auctionId: String, val amountCents: Long) : ClientFrame

    @Serializable @SerialName("chat")
    data class SendChat(val text: String) : ClientFrame
}

/**
 * One connected client. Sends go through a bounded queue, so a slow phone on bad wifi can't
 * stall the broadcast for everyone else. It just drops old frames, and the next "auction" frame
 * resyncs it.
 */
class Conn(val userId: String, val session: DefaultWebSocketSession) {
    private val out = Channel<String>(256, BufferOverflow.DROP_OLDEST)
    fun send(text: String) { out.trySend(text) }
    suspend fun pump() { for (t in out) session.send(Frame.Text(t)) }
    fun close() = out.close()
}

class ShowHub(private val bus: EventBus, private val scope: CoroutineScope, private val auctionTitle: (String) -> String, private val handleOf: (String) -> String?) {
    private val rooms = ConcurrentHashMap<String, MutableSet<Conn>>()

    fun viewers(showId: String) = rooms[showId]?.size ?: 0

    fun join(showId: String, c: Conn) {
        rooms.getOrPut(showId) { ConcurrentHashMap.newKeySet() }.add(c)
        broadcast(showId, ShowFrame.Viewers(viewers(showId)))
    }

    fun leave(showId: String, c: Conn) {
        rooms[showId]?.remove(c)
        c.close()
        broadcast(showId, ShowFrame.Viewers(viewers(showId)))
    }

    fun broadcast(showId: String, f: ShowFrame) {
        val text = eventJson.encodeToString<ShowFrame>(f)
        rooms[showId]?.forEach { it.send(text) }
    }

    fun sendTo(userId: String, showId: String?, f: ShowFrame) {
        val text = eventJson.encodeToString<ShowFrame>(f)
        val targets = if (showId != null) rooms[showId].orEmpty().asSequence() else rooms.values.asSequence().flatten()
        targets.filter { it.userId == userId }.forEach { it.send(text) }
    }

    fun start() {
        scope.launch {
            bus.events.collect { e ->
                when (e) {
                    is AuctionUpdated -> broadcast(e.auction.showId, ShowFrame.AuctionState(e.auction, e.atMs))
                    is BidAccepted -> broadcast(e.showId, ShowFrame.NewBid(e.bid))
                    is AuctionClosed -> broadcast(e.showId, ShowFrame.Sold(e.auctionId, auctionTitle(e.auctionId), e.winnerId?.let(handleOf), e.priceCents))
                    is ChatPosted -> if (e.visible) broadcast(e.message.showId, ShowFrame.Chat(e.message))
                    is EnforcementApplied -> if (!e.enforcement.lifted) {
                        sendTo(e.enforcement.userId, e.enforcement.showId, ShowFrame.Notice("warning", e.enforcement.userMessage))
                    }
                    else -> Unit
                }
            }
        }
    }
}

/** The Safety Console gets the whole event stream. */
class ConsoleHub(private val bus: EventBus, private val scope: CoroutineScope) {
    private val conns = ConcurrentHashMap.newKeySet<Conn>()
    fun join(c: Conn) = conns.add(c)
    fun leave(c: Conn) { conns.remove(c); c.close() }
    fun start() {
        scope.launch {
            bus.events.collect { e ->
                val text = eventJson.encodeToString<DomainEvent>(e)
                conns.forEach { it.send(text) }
            }
        }
    }
}
