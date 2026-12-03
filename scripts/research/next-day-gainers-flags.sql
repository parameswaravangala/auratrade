\pset footer off
-- 1. event flags
create temp view fl as
select 'all' f, * from research.rs_feat union all
select 'today top10 gainer', * from research.rs_feat where rk_up<=10 union all
select 'today top10 loser', * from research.rs_feat where rk_dn<=10 union all
select 'up>=4.5% & closed at high', * from research.rs_feat where r>=0.045 and clv>=0.999 union all
select 'up>=9.5% & closed at high', * from research.rs_feat where r>=0.095 and clv>=0.999 union all
select 'up>=4.5% & close_loc<0.5 (faded)', * from research.rs_feat where r>=0.045 and clv<0.5 union all
select 'vol ratio>=3', * from research.rs_feat where vr>=3 union all
select 'vol ratio>=3 & up>=4.5%', * from research.rs_feat where vr>=3 and r>=0.045 union all
select 'vol ratio>=3 & down<=-4.5%', * from research.rs_feat where vr>=3 and r<=-0.045 union all
select 'new 52w high & vol ratio>=2', * from research.rs_feat where dh>=0.999 and vr>=2 union all
select 'top vol decile', * from research.rs_feat where q_vol=10;
select f, count(*) n_obs,
  round((avg((nrk_up<=10)::int)/avg(10.0/n))::numeric,2) lift_up,
  round((avg((nrk_dn<=10)::int)/avg(10.0/n))::numeric,2) lift_dn,
  round(100*avg(nr)::numeric,2) mean_next, round(100*avg(ngap)::numeric,2) mean_gap_next,
  round(100*avg(nr-ngap)::numeric,2) mean_open_to_close,
  round(100*(percentile_cont(0.5) within group (order by nr))::numeric,2) med_next,
  round(100*avg((nr>0)::int)::numeric,1) pct_up,
  round((avg((nrk_up<=10)::int) filter (where d<'2023-01-01')/avg(10.0/n) filter (where d<'2023-01-01'))::numeric,2) lift18_22,
  round((avg((nrk_up<=10)::int) filter (where d>='2023-01-01')/avg(10.0/n) filter (where d>='2023-01-01'))::numeric,2) lift23_26
from fl group by f order by lift_up desc;

-- 2. direction given volatility: inside the top volatility decile
select 'q_r' feat, q_r q, count(*), round((avg((nrk_up<=10)::int)/avg(10.0/n))::numeric,2) lift_up,
  round((avg((nrk_dn<=10)::int)/avg(10.0/n))::numeric,2) lift_dn, round(100*avg(nr)::numeric,2) mean_next
from research.rs_feat where q_vol=10 group by q_r
union all
select 'q_clv', q_clv, count(*), round((avg((nrk_up<=10)::int)/avg(10.0/n))::numeric,2),
  round((avg((nrk_dn<=10)::int)/avg(10.0/n))::numeric,2), round(100*avg(nr)::numeric,2)
from research.rs_feat where q_vol=10 group by q_clv
union all
select 'q_dh', q_dh, count(*), round((avg((nrk_up<=10)::int)/avg(10.0/n))::numeric,2),
  round((avg((nrk_dn<=10)::int)/avg(10.0/n))::numeric,2), round(100*avg(nr)::numeric,2)
from research.rs_feat where q_vol=10 group by q_dh
order by 1,2;
