package com.miniwhatnot.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.miniwhatnot.android.data.AccountControls
import com.miniwhatnot.android.data.Api
import com.miniwhatnot.android.data.Auction
import com.miniwhatnot.android.data.ClientFrame
import com.miniwhatnot.android.data.ShowFrame
import com.miniwhatnot.android.data.ShowSummary
import com.miniwhatnot.android.data.User
import com.miniwhatnot.android.data.UserDecision
import com.miniwhatnot.android.data.asMoney
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.WebSocket

/** One shared Api instance. A DI framework would be overkill for an app this size. */
object Services { val api = Api() }

// ---- Home -------------------------------------------------------------------------------------

data class HomeState(
    val users: List<User> = emptyList(),
    val me: String = "u_maya",
    val shows: List<ShowSummary> = emptyList(),
    val error: String? = null,
)

class HomeViewModel(private val api: Api = Services.api) : ViewModel() {
    private val _state = MutableStateFlow(HomeState(me = api.userId.value))
    val state: StateFlow<HomeState> = _state.asStateFlow()

    /** Personas you can switch between. Each one exercises a different safety path. */
    val personaIds = listOf("u_maya", "u_jules", "u_oliver", "u_lena", "u_fresh")

    init {
        viewModelScope.launch {
            runCatching { api.users() }.onSuccess { u -> _state.update { it.copy(users = u) } }
            while (isActive) {
                runCatching { api.shows() }
                    .onSuccess { s -> _state.update { it.copy(shows = s, error = null) } }
                    .onFailure { e -> _state.update { it.copy(error = "Can't reach the server (${e.message}). Is it running on :8080?") } }
                delay(4_000)
            }
        }
    }

    fun switchUser(id: String) {
        api.switchUser(id)
        _state.update { it.copy(me = id) }
    }
}

// ---- Live show --------------------------------------------------------------------------------

sealed interface FeedItem {
    val key: String
    data class Chat(override val key: String, val handle: String, val text: String) : FeedItem
    data class System(override val key: String, val text: String, val highlight: Boolean = false) : FeedItem
}

data class LiveState(
    val title: String = "",
    val sellerHandle: String = "",
    val sellerId: String = "",
    val auction: Auction? = null,
    val feed: List<FeedItem> = emptyList(),
    val viewers: Int = 0,
    /** serverTime - deviceTime. The countdown uses server time, so clients agree on who sniped whom. */
    val clockSkewMs: Long = 0,
    val connected: Boolean = false,
    /** Pre-checked before the user taps, so a block is explained up front instead of after they try. */
    val eligibility: UserDecision? = null,
    val notice: ShowFrame.Notice? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class LiveShowViewModel(private val showId: String, private val api: Api = Services.api) : ViewModel() {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state.asStateFlow()
    private var socket: WebSocket? = null
    private var seq = 0L

    init {
        viewModelScope.launch {
            api.userId
                .flatMapLatest { _ ->
                    api.showSocket(showId) { ws -> socket = ws; _state.update { it.copy(connected = true) } }
                        .onStart { _state.update { it.copy(feed = emptyList()) } }
                }
                .retryWhen { _, attempt ->
                    _state.update { it.copy(connected = false) }
                    delay((1_000L * (attempt + 1)).coerceAtMost(8_000))
                    true
                }
                .collect(::onFrame)
        }
    }

    private fun onFrame(f: ShowFrame) {
        when (f) {
            is ShowFrame.Snapshot -> {
                _state.update {
                    it.copy(
                        title = f.show.title, sellerHandle = f.sellerHandle, sellerId = f.show.sellerId, viewers = f.viewers,
                        clockSkewMs = f.serverTimeMs - System.currentTimeMillis(),
                        feed = f.chat.map { m -> FeedItem.Chat(m.id, m.handle, m.text) },
                    )
                }
                setAuction(f.auction)
            }
            is ShowFrame.AuctionState -> {
                _state.update { it.copy(clockSkewMs = f.serverTimeMs - System.currentTimeMillis()) }
                setAuction(f.auction)
            }
            is ShowFrame.NewBid -> append(FeedItem.System(key(), "${f.bid.bidderHandle} bid ${f.bid.amountCents.asMoney()}", highlight = true))
            is ShowFrame.Sold -> append(
                FeedItem.System(key(), if (f.winnerHandle != null) "🎉 SOLD to @${f.winnerHandle} for ${f.priceCents!!.asMoney()}" else "No bids on ${f.title}"),
            )
            is ShowFrame.Chat -> append(FeedItem.Chat(f.message.id, f.message.handle, f.message.text))
            is ShowFrame.Viewers -> _state.update { it.copy(viewers = f.count) }
            is ShowFrame.Notice -> _state.update { it.copy(notice = f) }
        }
    }

    private fun setAuction(a: Auction?) {
        val prev = _state.value.auction
        _state.update { it.copy(auction = a) }
        if (a != null && a.running && (prev?.id != a.id || prev.highBid?.amountCents != a.highBid?.amountCents)) refreshEligibility(a.id)
    }

    fun refreshEligibility(auctionId: String? = _state.value.auction?.id) {
        auctionId ?: return
        viewModelScope.launch {
            runCatching { api.eligibility(auctionId) }.onSuccess { d -> _state.update { it.copy(eligibility = d) } }
        }
    }

    private fun key() = "sys-${seq++}"
    private fun append(item: FeedItem) = _state.update { it.copy(feed = (it.feed + item).takeLast(150)) }

    fun bid(amountCents: Long) {
        val a = _state.value.auction ?: return
        socket?.let { api.send(it, ClientFrame.PlaceBid(a.id, amountCents)) }
    }

    fun chat(text: String) {
        if (text.isBlank()) return
        socket?.let { api.send(it, ClientFrame.SendChat(text.trim())) }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    fun verifyId() {
        viewModelScope.launch {
            runCatching { api.verifyId() }.onSuccess {
                _state.update { s -> s.copy(notice = ShowFrame.Notice("info", "✅ ID verified. You're good to bid.")) }
                refreshEligibility()
            }
        }
    }
}

// ---- Account controls -------------------------------------------------------------------------

data class ControlsState(val controls: AccountControls? = null, val sellers: List<User> = emptyList(), val saving: Boolean = false, val message: String? = null)

class ControlsViewModel(private val api: Api = Services.api) : ViewModel() {
    private val _state = MutableStateFlow(ControlsState())
    val state: StateFlow<ControlsState> = _state.asStateFlow()

    init { load() }

    fun load() = viewModelScope.launch {
        runCatching { api.controls() to api.users().filter { it.isSeller } }
            .onSuccess { (c, s) -> _state.update { it.copy(controls = c, sellers = s) } }
    }

    private fun save(block: suspend () -> AccountControls, msg: String) = viewModelScope.launch {
        _state.update { it.copy(saving = true) }
        runCatching { block() }
            .onSuccess { c -> _state.update { it.copy(controls = c, saving = false, message = msg) } }
            .onFailure { e -> _state.update { it.copy(saving = false, message = "Couldn't save: ${e.message}") } }
    }

    fun setLimit(dollars: String) {
        val c = _state.value.controls ?: return
        val cents = dollars.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.let { (it * 100).toLong() }
        save({ api.saveControls(c.copy(dailySpendLimitCents = cents)) }, if (cents == null) "Limit removed" else "Limit set to ${cents.asMoney()}/day. Applies to your next bid.")
    }

    fun pause(minutes: Int) = save({ api.pauseBidding(minutes) }, if (minutes == 0) "Bidding resumed" else "Bidding paused")

    fun toggleBlocked(sellerId: String) {
        val c = _state.value.controls ?: return
        val next = if (sellerId in c.blockedSellerIds) c.blockedSellerIds - sellerId else c.blockedSellerIds + sellerId
        save({ api.saveControls(c.copy(blockedSellerIds = next)) }, "Updated blocked sellers")
    }
}
