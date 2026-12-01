select
    json_extract_string(payload, '$.decision.id')                  as decision_id,
    json_extract_string(payload, '$.decision.checkpoint')          as checkpoint,
    json_extract_string(payload, '$.decision.subjectUserId')       as user_id,
    json_extract_string(payload, '$.decision.subjectRef')          as subject_ref,
    json_extract_string(payload, '$.decision.action')              as action,
    json_extract_string(payload, '$.decision.policyVersion')       as policy_version,
    json_extract(payload, '$.decision.latencyMicros')::bigint      as latency_us,
    json_extract(payload, '$.decision.trustedUser')::boolean       as is_trusted_user,
    action in ('HOLD', 'BLOCK')                                    as is_intervention,
    event_at                                                       as decided_at,
    payload -> '$.decision.reasons'                                as reasons
from {{ ref('stg_events') }}
where event_type = 'safety_decision'
