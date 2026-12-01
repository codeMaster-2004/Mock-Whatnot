-- How long between a user's first flagged behaviour and the automated enforcement?
-- This is the "near real-time" SLO for the async detectors.
with first_signal as (
    select
        e.enforcement_id,
        min(d.decided_at) as first_signal_at
    from {{ ref('stg_enforcements') }} e
    join {{ ref('stg_decision_reasons') }} d
      on d.user_id = e.user_id
     and d.decided_at between e.created_at - interval 15 minute and e.created_at
    group by 1
),
first_bid_attempt as (
    select e.enforcement_id, min(b.event_at) as first_signal_at
    from {{ ref('stg_enforcements') }} e
    join {{ ref('stg_bids') }} b
      on b.bidder_id = e.user_id
     and b.event_at between e.created_at - interval 10 second and e.created_at
    where e.kind = 'BID_SUSPENSION'
    group by 1
)
select
    e.enforcement_id,
    e.user_id,
    e.kind,
    e.source,
    e.is_lifted,
    e.created_at,
    coalesce(fb.first_signal_at, fs.first_signal_at)                              as first_signal_at,
    date_diff('millisecond', coalesce(fb.first_signal_at, fs.first_signal_at), e.created_at) / 1000.0 as seconds_to_enforce
from {{ ref('stg_enforcements') }} e
left join first_signal fs using (enforcement_id)
left join first_bid_attempt fb using (enforcement_id)
