-- Invariant: the engine never holds or blocks without at least one rule explaining why.
-- (Returns offending rows; dbt fails the test if any come back.)
select d.decision_id
from {{ ref('stg_decisions') }} d
left join {{ ref('stg_decision_reasons') }} r using (decision_id)
where d.is_intervention
group by 1
having count(r.rule_id) = 0
