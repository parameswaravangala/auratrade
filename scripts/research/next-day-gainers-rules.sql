\pset footer off
-- clustering of closed-at-high gains (0.25% buckets) - evidence of price bands
select round((floor(r*400)/4)::numeric,2) bucket_pct, count(*) from research.rs_feat
where clv>=0.999 and r>=0.03 and r<0.21 group by 1 having count(*)>300 order by 1;

-- pick-rule backtest: 10 names per day, scored at day t close
create temp table picks as
select * from (
 select 'A top vol20' rule, row_number() over (partition by si order by vol20 desc) k, * from research.rs_feat
 union all
 select 'B today top gainers', row_number() over (partition by si order by r desc), * from research.rs_feat
 union all
 select 'C up>=4.5% closed at high', row_number() over (partition by si order by r desc, vr desc), * from research.rs_feat where r>=0.045 and clv>=0.999
 union all
 select 'D vol>=3x & up>=4.5% & close_loc>=0.9', row_number() over (partition by si order by vr desc), * from research.rs_feat where vr>=3 and r>=0.045 and clv>=0.9
) x where k<=10;
select rule, case when d<'2023-01-01' then '2018-22' else '2023-26' end period,
  count(distinct si) days, round(count(*)::numeric/count(distinct si),1) picks_per_day,
  round(sum((nrk_up<=10)::int)::numeric/count(distinct si),2) hits_top10_up_per_day,
  round(sum((nrk_dn<=10)::int)::numeric/count(distinct si),2) hits_top10_dn_per_day,
  round(100*avg(nr)::numeric,2) close_to_close_pct,
  round(100*avg(ngap)::numeric,2) gap_pct,
  round(100*avg((1+nr)/(1+ngap)-1)::numeric,2) open_to_close_pct
from picks group by 1,2 order by 1,2;
-- random-pick expectation
select round(avg(100.0/n)::numeric,3) random_hits_per_day from (select distinct si,n from research.rs_feat) z;
