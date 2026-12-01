# mini·whatnot

**A live-shopping marketplace in Kotlin, with a safety engine in the hot path of every bid, listing and chat message.**

I built this to understand the problems the **Safety Experience** team works on: real-time auctions, transactions and chat all happening at once, and a system that has to decide *what can be sold, to whom, and where*, then explain that decision to the buyer and to the reviewer.

> Independent fan project for learning and demonstration. Not affiliated with or endorsed by Whatnot Inc.

| | |
|---|---|
| **`server/`** | Kotlin + Ktor. Live auctions over WebSockets, the safety decision engine, detectors, review queue, friction metrics. 20 tests. |
| **`server/.../static/`** | Web **Safety Console** (live decisions, review queue, per-rule friction, abuse simulator) and a web show viewer. |
| **`android/`** | Kotlin + Jetpack Compose buyer app: live feed, live auction screen, "Why?" sheet, account controls. |
| **`analytics/`** | dbt project over the event stream (DuckDB locally, standing in for Snowflake). Rule friction, enforcement latency, daily KPIs. 27 models/tests. |

---

## From the job description to the code

| The role says… | Where it lives |
|---|---|
| *"Decides what can be sold, to whom, and where"* | [`policy/sellability.json`](server/src/main/resources/policy/sellability.json) + [`SellabilityPolicy.kt`](server/src/main/kotlin/com/miniwhatnot/safety/SellabilityPolicy.kt). Listing-scoped rules run at listing creation, buyer-location rules run **on every bid**. The same Monstera is biddable from New York and blocked from California. |
| *"Rules of what's sellable change by country and by season"* | Policy is versioned config with country, region and **seasonal windows** evaluated in the buyer's local time (e.g. German consumer fireworks only Dec 29–31, with wrap-around past New Year). Hot-reloadable from the console without a deploy, and every decision records the `policyVersion` it was made under. |
| *"The backbone that both 'here's why this got flagged' and 'here's why this got blocked' run on"* | [`SafetyEngine.kt`](server/src/main/kotlin/com/miniwhatnot/safety/SafetyEngine.kt). Every checkpoint produces one `Decision` holding all the rule `Reason`s, each with a **user-facing message**, an **internal rationale + evidence**, and an optional **remediation**. The app's "Why?" sheet, the console, the review queue, the metrics and the warehouse all read this one record. |
| *"Real control over their accounts, enforced in the moment, not on a delay"* | [`Rules.kt`](server/src/main/kotlin/com/miniwhatnot/safety/Rules.kt): daily spending limit (counts leading bids **across shows**), take-a-break pause, blocked sellers. They're read fresh in the bid path with no cache, and a per-user lock keeps the limit atomic when you bid in two shows at once. Tested: set a limit, and the very next bid is checked against it. |
| *"Event-driven pipelines … near real-time responses to high-risk behavior"* | [`Detectors.kt`](server/src/main/kotlin/com/miniwhatnot/safety/Detectors.kt): bid-velocity, chat-scam repeat offenders, and linked-account bidder rings consume the event stream and write `Enforcement`s, which the **synchronous** rules apply on the user's next request. Measured in dbt: ~1–2s from first signal to automated mute or suspension. |
| *"Balance risk and user experience … impact of protective systems on trusted users"* | [`FrictionMetrics.kt`](server/src/main/kotlin/com/miniwhatnot/safety/FrictionMetrics.kt) and [`fct_rule_friction.sql`](analytics/models/marts/fct_rule_friction.sql): per rule, **trusted-user hit rate**, remediation rate, and **review precision** (upheld ÷ reviewed). Overturning a case lifts its enforcement and counts against the rule. New accounts get **step-up friction** (verify ID) instead of a hard block. |
| *"Dashboards, notebooks, and clear written documentation"* | The Safety Console, the dbt marts (`daily_safety_kpis`, `fct_enforcement_latency`, `fct_auction_outcomes`), and this README. |
| *"Snowflake, dbt, Dagster"* | The server lands every domain event as NDJSON. dbt models it with SQL that ports to Snowflake (JSON extraction + window functions + `QUALIFY`). |

---

## Architecture

```mermaid
flowchart LR
  subgraph Clients
    A[Android app<br/>Jetpack Compose]
    W[Web viewer]
    C[Safety Console]
  end

  subgraph Server["Ktor server"]
    WS[WebSocket hub<br/>per-show rooms]
    AU[AuctionService<br/>server-owned clock,<br/>user→auction locks]
    MK[MarketplaceService<br/>listings · chat · eligibility]
    SE{{SafetyEngine<br/>one Decision per checkpoint}}
    R1[Sellability policy<br/>config · versioned]
    R2[Account controls]
    R3[Risk + chat rules]
    R4[Active enforcements]
    BUS[(Event bus)]
    DET[Async detectors<br/>velocity · chat abuse · rings]
    ENF[(Enforcements)]
    Q[(Review queue)]
  end

  WH[(NDJSON → dbt<br/>DuckDB / Snowflake)]

  A & W <--> WS
  WS --> AU & MK
  AU & MK --> SE
  SE --- R1 & R2 & R3 & R4
  SE -->|Decision| BUS
  AU & MK -->|events| BUS
  BUS --> DET --> ENF --> R4
  SE -->|reviewable| Q
  DET --> Q
  BUS --> C
  BUS --> WH
```

**The key split:** rules are **synchronous** (they gate the request and must be fast: p50 is under a millisecond here), detectors are **asynchronous** (they look across many events). Detectors never block a request themselves. They write an enforcement that a synchronous rule picks up on the next one. So detection can be slow and smart while enforcement stays instant.

---

## Run it

**Requirements:** JDK 17. Android SDK only for the app, Python 3.10–3.12 only for analytics.

```bash
# 1. Server: seeds personas and 4 live shows, keeps lots rolling, runs ambient bidders
cd server && ./gradlew run
#   → http://localhost:8080              landing page
#   → http://localhost:8080/show.html    watch and bid as any persona
#   → http://localhost:8080/console.html Safety Console

./gradlew test                     # 20 tests: policy, auctions, controls, detectors, HTTP API

# 2. Android (emulator reaches the host at 10.0.2.2)
cd android && ./gradlew installDebug
#   real device: ./gradlew installDebug -PapiBaseUrl=http://<your-lan-ip>:8080
#   (and add that IP to res/xml/network_security_config.xml)

# 3. Analytics (after the server has been running for a bit)
cd analytics && python3.12 -m venv .venv && .venv/bin/pip install -r requirements.txt
DBT_PROFILES_DIR=. .venv/bin/dbt build
```

Or with Docker: `docker build -t mini-whatnot server/ && docker run -p 8080:8080 mini-whatnot`.

Env vars: `PORT`, `EVENT_LOG`, `POLICY_FILE` (external policy you can edit and hot-reload), `DEMO_SEED=false`, `DEMO_AMBIENT=false`.

---

## A 5-minute demo

1. **Open the Safety Console** in one tab and the **show viewer** in another.
2. **"To whom, and where."** As `@jules_in_la` (California), open *Rare Aroid Drop*. Before you tap anything, the app says you can't bid and why. Switch to `@maya_collects` (New York): same listing, bid goes through.
3. **Remediation instead of a dead end.** As `@oliver_uk`, bid in *EDC Knife Night*. The bid is **held** with a *Verify your ID* button. Tap it and bid again: accepted.
4. **Seasonal rules.** As `@lena_berlin`, try the *Silvester Countdown* fireworks show. Blocked until Dec 29 in Berlin time. Look at `policy.fireworks-de-seasonal` in the console.
5. **Account controls in the moment.** As Maya, set a $50 daily limit, then bid on lots in different shows. The bid that would cross the limit is blocked, with the exact headroom left, even though you're only *leading* (not yet winning) the other lot.
6. **Abuse, live.** In the console, hit **Run all**:
   - 💬 `quickflip_deals` posts "venmo me and skip the fees". The message is held and the sender is told why. On the second try they're **auto-muted** in that show.
   - 🎭 The seller's alt account (same device) tries to bid up the seller's own lot. Blocked with a deliberately **vague** user message (we don't teach evasion), plus a review case carrying the real reason.
   - 🔗 Two linked buyer accounts bid each other up, and both get queued for review.
   - ⚡️ A script floods bids. Bidding is **suspended for 5 minutes** about 2 seconds later.
7. **Close the loop.** Overturn the velocity case as a false positive. The suspension lifts immediately, and that rule's review precision drops in the friction table.
8. **Warehouse.** `dbt build`, then query `fct_rule_friction` / `fct_enforcement_latency`.

### Personas

| Persona | Where | Why they exist |
|---|---|---|
| `maya_collects` | US-NY, 420d, 64 orders | Trusted baseline: the person safety must *not* annoy |
| `jules_in_la` | US-CA | Buyer-location policy (live-plant quarantine) |
| `oliver_uk` | GB, not ID-verified | Age-verification hold, then remediation |
| `lena_berlin` | DE | Seasonal policy (fireworks window) |
| `fresh_account_22` | 2 hours old, 0 orders | Step-up friction on bids ≥ $250 |
| `slab_hunter_99` | shares pokevault's device | Shill bidding |
| `quickflip_deals`, `turbo_sniper`, `ring_member_a/b` | | Scam chat, bid flooding, bidder ring |

---

## Design decisions worth arguing about

- **Two messages per reason.** The user sees *"This bid couldn't be placed. Contact support."* The reviewer sees *"bidder shares a device with the seller"* plus evidence. A test enforces that internal rationale never reaches a client.
- **Fail closed vs. fail open, per rule.** If a regulatory rule throws, the action is blocked: selling something illegal is worse than one blocked bid. If a heuristic throws, it's skipped: one broken detector shouldn't freeze every auction on the platform.
- **Explain *before* the tap.** `GET /auctions/{id}/eligibility` runs the same engine as a dry run (not logged, so it doesn't skew metrics). A disabled button with a reason beats a rejection after the user has committed emotionally to the bid.
- **HOLD ≠ BLOCK.** HOLD means "not yet": verify, wait, or a human reviews. It comes with a remediation. Most of the friction budget should go to HOLDs on unknown users, not BLOCKs on known ones.
- **Server-owned auction clock.** Clients only render `endsAtMs` corrected for clock skew. Standard lots extend to 10s on late bids (anti-snipe), sudden-death lots never extend. Bids take the bidder's lock and then the auction's lock, always in that order, so there's no deadlock. A test fires 20 concurrent bids at the same price and asserts exactly one wins.
- **Policy as data.** Policy people should be able to ship *"no fireworks to Germany outside Dec 29–31"* without an engineer. Every decision is stamped with the policy version, so "why was this blocked last Tuesday?" has an answer.

## What I'd do next at real scale

- Event bus → **Kafka**; detectors become stream consumers with windowed state (Flink, or Kafka Streams with RocksDB). Enforcements live in **Redis** for sub-ms reads in the bid path.
- Partition auction state by `showId` across nodes (one owner per show). Spending-limit exposure moves to an atomic counter keyed by user.
- Replace the trust heuristic with a model score as a feature, and **shadow-mode** new rules: log decisions without enforcing, read `fct_rule_friction`, then ramp.
- Per-rule **experiment flags** so friction vs. loss can be A/B'd, not argued.
- **Dagster** assets for the dbt project, with freshness checks on `fct_enforcement_latency` as the detector SLO.
- Real auth (session tokens), appeal flow for users, and an audit log of reviewer actions.

> Regulatory examples in the policy file are simplified illustrations for the demo, not legal guidance.
