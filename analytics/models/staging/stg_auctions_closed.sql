select
    json_extract_string(payload, '$.auctionId')        as auction_id,
    json_extract_string(payload, '$.showId')           as show_id,
    json_extract_string(payload, '$.sellerId')         as seller_id,
    json_extract_string(payload, '$.winnerId')         as winner_id,
    json_extract(payload, '$.priceCents')::bigint      as price_cents,
    event_at                                           as closed_at
from {{ ref('stg_events') }}
where event_type = 'auction_closed'
