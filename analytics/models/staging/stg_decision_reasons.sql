-- One row per rule that fired inside a decision.
with exploded as (
    select decision_id, user_id, checkpoint, is_trusted_user, decided_at,
           unnest(json_extract(reasons, '$[*]')) as reason
    from {{ ref('stg_decisions') }}
)
select
    decision_id, user_id, checkpoint, is_trusted_user, decided_at,
    json_extract_string(reason, '$.ruleId')             as rule_id,
    json_extract_string(reason, '$.action')             as reason_action,
    json_extract(reason, '$.reviewable')::boolean       as is_reviewable,
    json_extract_string(reason, '$.remediation.kind')   as remediation_kind
from exploded
