-- The leadership dashboard row: protection vs. friction, per day.
with d as (
    select
        date_trunc('day', decided_at)                                               as day,
        count(*)                                                                    as decisions,
        avg(is_intervention::int)                                                   as intervention_rate,
        avg(is_intervention::int) filter (where is_trusted_user)                    as trusted_intervention_rate,
        quantile_cont(latency_us, 0.5)                                              as p50_latency_us,
        quantile_cont(latency_us, 0.99)                                             as p99_latency_us
    from {{ ref('stg_decisions') }}
    group by 1
),
gmv as (
    select date_trunc('day', closed_at) as day, sum(price_cents) as gmv_cents, count(*) filter (where is_sold) as lots_sold
    from {{ ref('fct_auction_outcomes') }}
    group by 1
)
select
    d.day,
    d.decisions,
    round(d.intervention_rate, 4)          as intervention_rate,
    round(d.trusted_intervention_rate, 4)  as trusted_intervention_rate,
    d.p50_latency_us,
    d.p99_latency_us,
    coalesce(g.gmv_cents, 0)               as gmv_cents,
    coalesce(g.lots_sold, 0)               as lots_sold
from d
left join gmv g using (day)
order by day
