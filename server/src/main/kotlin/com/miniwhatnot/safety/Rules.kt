package com.miniwhatnot.safety

import com.miniwhatnot.domain.Store
import java.time.Instant

private fun money(c: Long) = "$" + "%,.2f".format(c / 100.0)

// ---------------------------------------------------------------------------------------------
// Account controls: limits the user set on themselves, read fresh on every bid (no cache), so
// a change applies "in the moment".
// ---------------------------------------------------------------------------------------------

class BiddingPausedRule(private val store: Store) : Rule {
    override val id = "controls.bidding-paused"
    override val checkpoints = setOf(Checkpoint.BID)
    override fun evaluate(ctx: EvalContext): Reason? {
        val until = store.controlsFor(ctx.actor.id).biddingPausedUntilMs ?: return null
        if (ctx.nowMs >= until) return null
        return Reason(
            ruleId = id, action = Action.BLOCK,
            userMessage = "You paused bidding until ${Instant.ofEpochMilli(until)}. Taking a break is a good call.",
            internalDetail = "Self-imposed bidding pause active",
            evidence = mapOf("pausedUntil" to until.toString()),
            remediation = Remediation(RemediationKind.OPEN_ACCOUNT_CONTROLS, "Manage bidding pause"),
        )
    }
}

class BlockedSellerRule(private val store: Store) : Rule {
    override val id = "controls.blocked-seller"
    override val checkpoints = setOf(Checkpoint.BID)
    override fun evaluate(ctx: EvalContext): Reason? {
        val seller = ctx.seller ?: return null
        if (seller.id !in store.controlsFor(ctx.actor.id).blockedSellerIds) return null
        return Reason(
            ruleId = id, action = Action.BLOCK,
            userMessage = "You blocked @${seller.handle}, so you can't bid in their shows.",
            internalDetail = "Buyer has seller on block list",
            remediation = Remediation(RemediationKind.OPEN_ACCOUNT_CONTROLS, "Manage blocked sellers"),
        )
    }
}

class DailySpendLimitRule(private val store: Store) : Rule {
    override val id = "controls.daily-spend-limit"
    override val checkpoints = setOf(Checkpoint.BID)
    override fun evaluate(ctx: EvalContext): Reason? {
        val limit = store.controlsFor(ctx.actor.id).dailySpendLimitCents ?: return null
        val amount = ctx.bidAmountCents ?: return null
        val exposure = store.spendExposureCents(ctx.actor.id, ctx.nowMs, excludingAuctionId = ctx.auction?.id)
        if (exposure + amount <= limit) return null
        val headroom = (limit - exposure).coerceAtLeast(0)
        return Reason(
            ruleId = id, action = Action.BLOCK,
            userMessage = "This bid would put you over your daily limit of ${money(limit)}. You have ${money(headroom)} left today.",
            internalDetail = "Exposure ${money(exposure)} + bid ${money(amount)} > limit ${money(limit)}",
            evidence = mapOf("limitCents" to "$limit", "exposureCents" to "$exposure", "bidCents" to "$amount"),
            remediation = Remediation(RemediationKind.OPEN_ACCOUNT_CONTROLS, "Change spending limit"),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Risk: auction-integrity rules that run synchronously in the bid path.
// ---------------------------------------------------------------------------------------------

class SelfBidRule : Rule {
    override val id = "risk.self-bid"
    override val checkpoints = setOf(Checkpoint.BID)
    override fun evaluate(ctx: EvalContext): Reason? =
        if (ctx.seller?.id != ctx.actor.id) null else Reason(
            ruleId = id, action = Action.BLOCK,
            userMessage = "You can't bid on your own items.",
            internalDetail = "Bidder is the seller",
        )
}

/**
 * A bidder on the same device as the seller is almost always shill bidding: the seller's alt
 * account pushing the price up. The user message is deliberately vague so it doesn't teach
 * anyone how to get around it.
 */
class LinkedAccountBidRule : Rule {
    override val id = "risk.linked-account-bid"
    override val checkpoints = setOf(Checkpoint.BID)
    override fun evaluate(ctx: EvalContext): Reason? {
        val seller = ctx.seller ?: return null
        if (seller.id == ctx.actor.id || ctx.actor.deviceId.isBlank() || ctx.actor.deviceId != seller.deviceId) return null
        return Reason(
            ruleId = id, action = Action.BLOCK,
            userMessage = "This bid couldn't be placed. If you think this is a mistake, contact support.",
            internalDetail = "Possible shill bidding: bidder shares a device with the seller",
            evidence = mapOf("sellerId" to seller.id, "signal" to "shared_device"),
            remediation = Remediation(RemediationKind.CONTACT_SUPPORT, "Contact support"),
            reviewable = true,
        )
    }
}

/**
 * Step-up friction: a brand-new account with no order history placing a big bid. We don't
 * block it. We ask for ID verification, which a real buyer can do in a minute.
 */
class NewAccountHighValueRule(private val thresholdCents: Long = 250_00, private val maxAgeHours: Long = 24) : Rule {
    override val id = "risk.new-account-high-value"
    override val checkpoints = setOf(Checkpoint.BID)
    override fun evaluate(ctx: EvalContext): Reason? {
        val amount = ctx.bidAmountCents ?: return null
        val a = ctx.actor
        if (a.idVerified || a.completedOrders > 0 || Trust.accountAgeHours(a, ctx.nowMs) >= maxAgeHours) return null
        if (amount < thresholdCents) return null
        return Reason(
            ruleId = id, action = Action.HOLD,
            userMessage = "For bids over ${money(thresholdCents)} on a new account, we need a quick ID check first.",
            internalDetail = "Account < ${maxAgeHours}h old, 0 orders, bid ${money(amount)}",
            evidence = mapOf("accountAgeHours" to "${Trust.accountAgeHours(a, ctx.nowMs)}", "bidCents" to "$amount"),
            remediation = Remediation(RemediationKind.VERIFY_ID, "Verify ID (takes ~1 min)"),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Enforcements: async detectors write them, and these rules apply them synchronously.
// ---------------------------------------------------------------------------------------------

class ActiveEnforcementRule(private val enforcements: EnforcementStore) : Rule {
    override val id = "enforcement.active"
    override val checkpoints = setOf(Checkpoint.BID, Checkpoint.CHAT)
    override fun evaluate(ctx: EvalContext): Reason? {
        val kind = if (ctx.checkpoint == Checkpoint.BID) EnforcementKind.BID_SUSPENSION else EnforcementKind.CHAT_MUTE
        val e = enforcements.active(ctx.actor.id, kind, ctx.show?.id, ctx.nowMs) ?: return null
        return Reason(
            ruleId = id, action = Action.BLOCK,
            userMessage = e.userMessage,
            internalDetail = "Active ${e.kind} from ${e.source}",
            evidence = mapOf("enforcementId" to e.id, "expiresAtMs" to "${e.expiresAtMs}"),
            remediation = Remediation(RemediationKind.WAIT, "Try again later"),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Chat: the most common live-shopping scam is "pay me on Venmo and skip the fees", which moves
// the buyer off-platform where they have no buyer protection.
// ---------------------------------------------------------------------------------------------

class OffPlatformPaymentRule : Rule {
    override val id = "chat.off-platform-payment"
    override val checkpoints = setOf(Checkpoint.CHAT)
    private val pattern = Regex(
        """\b(venmo|cash\s?app|zelle|paypal\s?(me|f&f|friends)|apple\s?cash|wire\s?me|pay\s?(me\s?)?(direct|outside)|dm\s?(me\s?)?(to|for)\s?(pay|deal|price)|skip\s?the\s?fees?)\b""",
        RegexOption.IGNORE_CASE,
    )

    override fun evaluate(ctx: EvalContext): Reason? {
        val m = pattern.find(ctx.text ?: return null) ?: return null
        return Reason(
            ruleId = id, action = Action.HOLD,
            userMessage = "Your message wasn't posted: payments have to stay in the app so buyers stay protected.",
            internalDetail = "Off-platform payment solicitation",
            evidence = mapOf("match" to m.value),
        )
    }
}

class ContactInfoRule : Rule {
    override val id = "chat.contact-info"
    override val checkpoints = setOf(Checkpoint.CHAT)
    private val email = Regex("""[\w.+-]+@[\w-]+\.[\w.]+""")
    private val phone = Regex("""(\+?\d[\s.-]?)?\(?\d{3}\)?[\s.-]?\d{3}[\s.-]?\d{4}""")

    override fun evaluate(ctx: EvalContext): Reason? {
        val t = ctx.text ?: return null
        val kind = when {
            email.containsMatchIn(t) -> "email"
            phone.containsMatchIn(t) -> "phone"
            else -> return null
        }
        return Reason(
            ruleId = id, action = Action.HOLD,
            userMessage = "Your message wasn't posted: sharing contact info in chat isn't allowed.",
            internalDetail = "Contact info in public chat",
            evidence = mapOf("kind" to kind),
        )
    }
}

class SellerChatShieldRule(private val store: Store) : Rule {
    override val id = "chat.seller-new-account-shield"
    override val checkpoints = setOf(Checkpoint.CHAT)
    override fun evaluate(ctx: EvalContext): Reason? {
        val show = ctx.show ?: return null
        if (!store.controlsFor(show.sellerId).hideChatFromNewAccounts) return null
        if (Trust.accountAgeHours(ctx.actor, ctx.nowMs) >= 7 * 24 || ctx.actor.id == show.sellerId) return null
        return Reason(
            ruleId = id, action = Action.HOLD,
            userMessage = "This seller limits chat to accounts older than 7 days. You can still bid!",
            internalDetail = "Seller enabled new-account chat shield",
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Listings
// ---------------------------------------------------------------------------------------------

class CounterfeitKeywordRule : Rule {
    override val id = "listing.counterfeit-keywords"
    override val checkpoints = setOf(Checkpoint.LISTING_CREATE)
    private val pattern = Regex("""\b(replica|counterfeit|fake|bootleg|unauthori[sz]ed\s+(copy|reprint)|1:1|rep\b|reps\b)""", RegexOption.IGNORE_CASE)

    override fun evaluate(ctx: EvalContext): Reason? {
        val m = pattern.find(ctx.text ?: return null) ?: return null
        return Reason(
            ruleId = id, action = Action.BLOCK,
            userMessage = "Listings for replicas or counterfeit items aren't allowed.",
            internalDetail = "Counterfeit indicator in title",
            evidence = mapOf("match" to m.value),
            reviewable = true,
        )
    }
}
