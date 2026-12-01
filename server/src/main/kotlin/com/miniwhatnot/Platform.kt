package com.miniwhatnot

import com.miniwhatnot.auction.AuctionService
import com.miniwhatnot.auction.MarketplaceService
import com.miniwhatnot.domain.Clock
import com.miniwhatnot.domain.Store
import com.miniwhatnot.events.EventBus
import com.miniwhatnot.events.NdjsonSink
import com.miniwhatnot.safety.ActiveEnforcementRule
import com.miniwhatnot.safety.BidVelocityDetector
import com.miniwhatnot.safety.BiddingPausedRule
import com.miniwhatnot.safety.BlockedSellerRule
import com.miniwhatnot.safety.CaseQueue
import com.miniwhatnot.safety.ChatAbuseDetector
import com.miniwhatnot.safety.ContactInfoRule
import com.miniwhatnot.safety.CounterfeitKeywordRule
import com.miniwhatnot.safety.DailySpendLimitRule
import com.miniwhatnot.safety.DecisionLog
import com.miniwhatnot.safety.EnforcementStore
import com.miniwhatnot.safety.LinkedAccountBidRule
import com.miniwhatnot.safety.LinkedBiddersDetector
import com.miniwhatnot.safety.NewAccountHighValueRule
import com.miniwhatnot.safety.OffPlatformPaymentRule
import com.miniwhatnot.safety.PolicyStore
import com.miniwhatnot.safety.Rule
import com.miniwhatnot.safety.SafetyEngine
import com.miniwhatnot.safety.SelfBidRule
import com.miniwhatnot.safety.SellabilityRule
import com.miniwhatnot.safety.SellerChatShieldRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File

/** Wires everything together by hand. At this size a DI framework would be more ceremony than it's worth. */
class Platform(
    val clock: Clock = Clock.SYSTEM,
    eventLogFile: File? = null,
    policyFile: File? = null,
    startDetectors: Boolean = true,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store = Store()
    val bus = EventBus()
    val policy = PolicyStore(policyFile)
    val decisions = DecisionLog()
    val enforcements = EnforcementStore(bus, clock)
    val cases = CaseQueue(bus, clock, enforcements)

    private val staticRules: List<Rule> = listOf(
        BiddingPausedRule(store), BlockedSellerRule(store), DailySpendLimitRule(store),
        SelfBidRule(), LinkedAccountBidRule(), NewAccountHighValueRule(),
        ActiveEnforcementRule(enforcements),
        OffPlatformPaymentRule(), ContactInfoRule(), SellerChatShieldRule(store),
        CounterfeitKeywordRule(),
    )

    /** Policy rules are rebuilt from the current policy file, so a reload applies to the next request. */
    fun rules(): List<Rule> = staticRules + policy.policy.rules.map(::SellabilityRule)

    val safety = SafetyEngine(::rules, { policy.policy.version }, decisions, bus, cases)
    val auctions = AuctionService(store, safety, bus, clock, scope)
    val marketplace = MarketplaceService(store, safety, bus, clock)

    init {
        eventLogFile?.let { NdjsonSink(it).start(scope, bus) }
        if (startDetectors) {
            BidVelocityDetector(store, enforcements, cases, clock).start(scope, bus)
            ChatAbuseDetector(store, enforcements, cases, clock).start(scope, bus)
            LinkedBiddersDetector(store, cases, clock).start(scope, bus)
        }
    }

    fun shutdown() = scope.cancel()
}
