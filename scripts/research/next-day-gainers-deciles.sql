\pset footer off
create temp view u as
select 'ret_today' f, q_r q, * from research.rs_feat union all
select 'vol20', q_vol, * from research.rs_feat union all
select 'vol_ratio', q_vr, * from research.rs_feat union all
select 'ret_5d', q_r5, * from research.rs_feat union all
select 'ret_20d', q_r20, * from research.rs_feat union all
select 'dist_52wh', q_dh, * from research.rs_feat union all
select 'turnover20', q_to, * from research.rs_feat union all
select 'price', q_px, * from research.rs_feat union all
select 'close_loc', q_clv, * from research.rs_feat union all
select 'gap_today', q_gap, * from research.rs_feat;
select f, q,
  round(100*avg((nrk_up<=10)::int)::numeric,2) p_top10_up,
  round((avg((nrk_up<=10)::int)/avg(10.0/n))::numeric,2) lift_up,
  round((avg((nrk_dn<=10)::int)/avg(10.0/n))::numeric,2) lift_dn,
  round(100*avg(nr)::numeric,3) mean_next_pct,
  round(100*(percentile_cont(0.5) within group (order by nr))::numeric,3) med_next_pct,
  round(100*avg((nr>0)::int)::numeric,1) pct_up,
  round((avg((nrk_up<=10)::int) filter (where d<'2023-01-01')/avg(10.0/n) filter (where d<'2023-01-01'))::numeric,2) lift_up_18_22,
  round((avg((nrk_up<=10)::int) filter (where d>='2023-01-01')/avg(10.0/n) filter (where d>='2023-01-01'))::numeric,2) lift_up_23_26
from u group by f,q order by f,q;
