package com.miniwhatnot.safety

import com.miniwhatnot.domain.Category
import com.miniwhatnot.domain.User
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.MonthDay
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

/**
 * What can be sold, to whom, and where. It lives in config (policy/sellability.json), not in
 * code, because these rules change by country and by season and the policy team should be able
 * to ship a change without a deploy. The file is versioned, and every decision records the
 * version it used.
 */
@Serializable
data class PolicyFile(val version: String, val rules: List<PolicyRule>)

@Serializable
enum class PolicyScope {
    /** Applies to the listing itself, whoever buys it. Checked when the listing is created. */
    LISTING,

    /** Depends on where the buyer is. Checked on every bid, since a listing can be fine for one buyer and not another. */
    BUYER_LOCATION,
}

@Serializable
data class PolicyRule(
    val id: String,
    val category: Category,
    val scope: PolicyScope,
    val action: Action,
    val userMessage: String,
    val rationale: String,
    /** Empty means everywhere. */
    val countries: List<String> = emptyList(),
    val regions: List<String> = emptyList(),
    /** If set, sales are allowed only inside this window and the rule fires outside it. */
    val allowedWindow: SeasonWindow? = null,
    /** Lifted for buyers who passed ID and age verification. */
    val exemptIfIdVerified: Boolean = false,
)

/** An inclusive MM-dd window, evaluated in the buyer's local time. Can wrap past New Year. */
@Serializable
data class SeasonWindow(val from: String, val to: String) {
    fun contains(day: MonthDay): Boolean {
        val f = MonthDay.parse("--$from")
        val t = MonthDay.parse("--$to")
        return if (!f.isAfter(t)) !day.isBefore(f) && !day.isAfter(t) else !day.isBefore(f) || !day.isAfter(t)
    }
}

class PolicyStore(private val externalFile: File? = null) {
    private val json = Json { ignoreUnknownKeys = true }
    private val current = AtomicReference(load())

    val policy: PolicyFile get() = current.get()

    /** Swaps the policy atomically. In-flight evaluations keep the version they started with. */
    fun reload(): PolicyFile = load().also(current::set)

    private fun load(): PolicyFile {
        val text = externalFile?.takeIf { it.exists() }?.readText()
            ?: PolicyStore::class.java.getResource("/policy/sellability.json")!!.readText()
        return json.decodeFromString(PolicyFile.serializer(), text)
    }
}

private val countryZones = mapOf(
    "US" to "America/New_York", "GB" to "Europe/London", "IE" to "Europe/Dublin",
    "DE" to "Europe/Berlin", "PL" to "Europe/Warsaw", "AU" to "Australia/Sydney",
)

fun localMonthDay(u: User, nowMs: Long): MonthDay =
    MonthDay.from(Instant.ofEpochMilli(nowMs).atZone(ZoneId.of(countryZones[u.country] ?: "UTC")))

/** Turns each config rule into an engine [Rule]. Regulatory rules fail closed. */
class SellabilityRule(private val p: PolicyRule) : Rule {
    override val id = "policy.${p.id}"
    override val checkpoints = when (p.scope) {
        PolicyScope.LISTING -> setOf(Checkpoint.LISTING_CREATE)
        PolicyScope.BUYER_LOCATION -> setOf(Checkpoint.BID)
    }
    override val failMode = FailMode.CLOSED

    override fun evaluate(ctx: EvalContext): Reason? {
        if (ctx.category != p.category) return null
        val who = ctx.actor // the seller at LISTING_CREATE, the buyer at BID
        if (p.scope == PolicyScope.BUYER_LOCATION) {
            val countryHit = p.countries.isEmpty() || who.country in p.countries
            val regionHit = p.regions.isEmpty() || who.region in p.regions
            if (!countryHit || !regionHit) return null
        }
        if (p.allowedWindow != null && p.allowedWindow.contains(localMonthDay(who, ctx.nowMs))) return null
        if (p.exemptIfIdVerified && who.idVerified) return null

        return Reason(
            ruleId = id,
            action = p.action,
            userMessage = p.userMessage,
            internalDetail = p.rationale,
            evidence = buildMap {
                put("category", p.category.name)
                put("actorCountry", who.country)
                who.region?.let { put("actorRegion", it) }
                p.allowedWindow?.let { put("allowedWindow", "${it.from}..${it.to}") }
            },
            remediation = if (p.exemptIfIdVerified) Remediation(RemediationKind.VERIFY_ID, "Verify your ID to continue") else null,
            reviewable = p.action == Action.FLAG,
        )
    }
}
