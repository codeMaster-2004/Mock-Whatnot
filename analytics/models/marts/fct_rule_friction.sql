-- For each rule: how often it fires, how much of that lands on trusted users, and how often
-- human review agrees with it. Use this to decide which rules to tune, relax, or kill.
with hits as (
    select
        rule_id,
        count(*)                                                    as hits,
        count(distinct user_id)                                     as users_affected,
        count(*) filter (where reason_action in ('HOLD', 'BLOCK'))  as interventions,
        count(*) filter (where is_trusted_user)                     as trusted_hits,
        count(*) filter (where remediation_kind is not null)        as hits_with_remediation
    from {{ ref('stg_decision_reasons') }}
    group by 1
),
reviews as (
    select
        source                                         as rule_id,
        count(*)                                       as cases,
        count(*) filter (where status = 'UPHELD')      as upheld,
        count(*) filter (where status = 'OVERTURNED')  as overturned
    from {{ ref('stg_cases') }}
    group by 1
)
select
    coalesce(h.rule_id, r.rule_id)                                    as rule_id,
    coalesce(h.hits, 0)                                               as hits,
    coalesce(h.users_affected, 0)                                     as users_affected,
    coalesce(h.interventions, 0)                                      as interventions,
    coalesce(h.trusted_hits, 0)                                       as trusted_hits,
    round(coalesce(h.trusted_hits, 0) / nullif(h.hits, 0), 3)         as trusted_hit_rate,
    round(coalesce(h.hits_with_remediation, 0) / nullif(h.hits, 0), 3) as remediation_rate,
    coalesce(r.cases, 0)                                              as cases,
    coalesce(r.upheld, 0)                                             as upheld,
    coalesce(r.overturned, 0)                                         as overturned,
    round(r.upheld / nullif(r.upheld + r.overturned, 0), 3)           as review_precision
from hits h
full outer join reviews r using (rule_id)
order by hits desc
