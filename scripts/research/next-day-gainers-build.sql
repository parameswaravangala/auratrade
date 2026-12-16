\timing on
set work_mem='512MB';
create schema if not exists research; drop table if exists research.rs_feat; drop table if exists research.rs_tmp;
-- sessions from NIFTY 50 daily bars
create temp table sess as
select ts, row_number() over (order by ts) as si
from candle where instrument_id=30878 and bar_interval='DAY' and source='UPSTOX';

create temp table b1 as
select c.instrument_id id, (c.ts at time zone 'Asia/Kolkata')::date d, s.si,
       c.open::float8 o, c.high::float8 h, c.low::float8 l, c.close::float8 cl, c.volume::float8 v
from candle c
join instrument_live i on i.id=c.instrument_id and i.series='EQ' and i.segment='EQ'
join sess s on s.ts=c.ts
where c.bar_interval='DAY' and c.source='UPSTOX';

create temp table b2 as
select *,
  lag(cl) over w pc, lag(si) over w psi,
  lead(cl) over w nc, lead(si) over w nsi, lead(o) over w no_,
  lag(cl,5) over w c5, lag(cl,20) over w c20, lag(si,20) over w si20,
  avg(v) over (partition by id order by si rows between 20 preceding and 1 preceding) v20,
  avg(cl*v) over (partition by id order by si rows between 19 preceding and current row) to20,
  max(h) over (partition by id order by si rows between 251 preceding and current row) h252,
  count(*) over (partition by id order by si rows between 251 preceding and current row) nhist
from b1 window w as (partition by id order by si);

create temp table b3 as
select *, cl/pc-1 r, nc/cl-1 nr, o/pc-1 gap, no_/cl-1 ngap,
  case when h>l then (cl-l)/(h-l) end clv
from b2 where psi=si-1;

create temp table rs_feat as
select b.*,
  stddev_samp(r) over (partition by id order by si rows between 19 preceding and current row) vol20,
  cl/c5-1 r5, case when si20=si-20 then cl/c20-1 end r20,
  v/nullif(v20,0) vr, cl/h252 dh
from b3 b;
delete from rs_feat where nsi is distinct from si+1 or abs(r)>0.4 or abs(nr)>0.4 or nhist<60 or to20<1e7;
-- drop pairs touching a detected split/bonus date (any status)
delete from rs_feat f using price_adjustment p
where p.instrument_id=f.id and p.ex_date in (f.d,
  (select (s.ts at time zone 'Asia/Kolkata')::date from sess s where s.si=f.si+1));

-- cross-sectional ranks within each day (universe = liquid EQ shares with 60+ sessions)
create table research.rs_tmp as
select f.*,
  count(*) over (partition by si) n,
  rank() over (partition by si order by nr desc) nrk_up,
  rank() over (partition by si order by nr asc)  nrk_dn,
  rank() over (partition by si order by r desc)  rk_up,
  rank() over (partition by si order by r asc)   rk_dn,
  ntile(10) over (partition by si order by r) q_r,
  ntile(10) over (partition by si order by vol20) q_vol,
  ntile(10) over (partition by si order by vr) q_vr,
  ntile(10) over (partition by si order by r5) q_r5,
  ntile(10) over (partition by si order by r20 nulls first) q_r20,
  ntile(10) over (partition by si order by dh) q_dh,
  ntile(10) over (partition by si order by to20) q_to,
  ntile(10) over (partition by si order by cl) q_px,
  ntile(10) over (partition by si order by clv nulls first) q_clv,
  ntile(10) over (partition by si order by gap) q_gap
from rs_feat f;
drop table rs_feat;
alter table research.rs_tmp rename to rs_feat;
select count(*), count(distinct si), min(d), max(d), avg(n)::int from research.rs_feat;
