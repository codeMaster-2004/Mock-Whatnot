-- One row per closed auction: what it sold for, and how much bid demand safety turned away.
with bids as (
    select
        auction_id,
        count(*) filter (where outcome = 'accepted')                              as accepted_bids,
        count(*) filter (where outcome = 'rejected')                              as rejected_bids,
        count(*) filter (where reject_reason like 'SAFETY_%')                     as safety_rejected_bids,
        count(distinct bidder_id) filter (where outcome = 'accepted')             as unique_bidders,
        max(amount_cents) filter (where reject_reason like 'SAFETY_%')            as max_safety_rejected_cents
    from {{ ref('stg_bids') }}
    group by 1
)
select
    c.auction_id,
    c.show_id,
    c.seller_id,
    c.winner_id is not null                     as is_sold,
    c.price_cents,
    coalesce(b.accepted_bids, 0)                as accepted_bids,
    coalesce(b.rejected_bids, 0)                as rejected_bids,
    coalesce(b.safety_rejected_bids, 0)         as safety_rejected_bids,
    coalesce(b.unique_bidders, 0)               as unique_bidders,
    -- If a blocked bid was higher than the clearing price, safety "cost" the seller this much
    -- (or, more often, kept a shill or ineligible buyer from inflating it).
    greatest(coalesce(b.max_safety_rejected_cents, 0) - coalesce(c.price_cents, 0), 0) as blocked_demand_above_clear_cents,
    c.closed_at
from {{ ref('stg_auctions_closed') }} c
left join bids b using (auction_id)
