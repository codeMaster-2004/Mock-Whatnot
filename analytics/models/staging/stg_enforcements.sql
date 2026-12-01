-- Latest state of each enforcement (lifting one re-emits it with lifted = true).
select
    json_extract_string(payload, '$.enforcement.id')                        as enforcement_id,
    json_extract_string(payload, '$.enforcement.userId')                    as user_id,
    json_extract_string(payload, '$.enforcement.kind')                      as kind,
    json_extract_string(payload, '$.enforcement.showId')                    as show_id,
    json_extract_string(payload, '$.enforcement.source')                    as source,
    to_timestamp(json_extract(payload, '$.enforcement.createdAtMs')::bigint / 1000.0) as created_at,
    json_extract(payload, '$.enforcement.lifted')::boolean                  as is_lifted
from {{ ref('stg_events') }}
where event_type = 'enforcement_applied'
qualify row_number() over (partition by enforcement_id order by event_at desc) = 1
