-- Latest state of each review case.
select
    json_extract_string(payload, '$.case.id')                    as case_id,
    json_extract_string(payload, '$.case.userId')                as user_id,
    json_extract_string(payload, '$.case.source')                as source,
    json_extract_string(payload, '$.case.status')                as status,
    json_extract(payload, '$.case.trustedUser')::boolean         as is_trusted_user,
    to_timestamp(json_extract(payload, '$.case.createdAtMs')::bigint / 1000.0) as opened_at,
    to_timestamp(json_extract(payload, '$.case.resolvedAtMs')::bigint / 1000.0) as resolved_at
from {{ ref('stg_events') }}
where event_type = 'case_updated'
qualify row_number() over (partition by case_id order by event_at desc) = 1
