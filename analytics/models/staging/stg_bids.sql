-- Accepted and rejected bid attempts in one shape.
select
    'accepted'                                              as outcome,
    json_extract_string(payload, '$.bid.auctionId')         as auction_id,
    json_extract_string(payload, '$.showId')                as show_id,
    json_extract_string(payload, '$.bid.bidderId')          as bidder_id,
    json_extract(payload, '$.bid.amountCents')::bigint      as amount_cents,
    null                                                    as reject_reason,
    null                                                    as decision_id,
    event_at
from {{ ref('stg_events') }} where event_type = 'bid_accepted'
union all
select
    'rejected',
    json_extract_string(payload, '$.auctionId'),
    json_extract_string(payload, '$.showId'),
    json_extract_string(payload, '$.bidderId'),
    json_extract(payload, '$.amountCents')::bigint,
    json_extract_string(payload, '$.reason'),
    json_extract_string(payload, '$.decisionId'),
    event_at
from {{ ref('stg_events') }} where event_type = 'bid_rejected'
