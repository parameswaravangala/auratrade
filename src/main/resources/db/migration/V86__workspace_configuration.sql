-- Immutable versions. The head is the highest revision in each scope.
create table workspace_config_revision (
 scope text not null,
 revision bigint not null check (revision > 0),
 settings jsonb not null check (jsonb_typeof(settings)='object'),
 actor text not null,
 reason text not null,
 changed_at timestamptz not null default clock_timestamp(),
 restored_from bigint,
 primary key(scope,revision),
 foreign key(scope,restored_from) references workspace_config_revision(scope,revision),
 check (restored_from is null or restored_from < revision)
);
create function protect_workspace_config() returns trigger language plpgsql as $$
begin
 raise exception 'Configuration history is append only';
end $$;
create trigger immutable_config before update or delete or truncate on workspace_config_revision
 for each statement execute function protect_workspace_config();

insert into intelligence_feed_monitor(feed_id,interval_minutes) values ('WORLD_BANK',1440),('GDELT',120);
insert into workspace_config_revision(scope,revision,settings,actor,reason) values
('discovery',1,'{"economy":"WLD","topic":"INFLATION","articleLimit":10,"lookbackHours":24}','system','Initial global discovery settings'),
('backtests',1,'{"initialCapital":1000000,"maxPositionPct":20,"slippageBps":5,"atrTenths":20,"maxHold":15,"riskBps":50,"maxPositions":3,"regime":false,"costs":true}','system','Initial portfolio experiment preset'),
('learning',1,'{"autoTrain":false,"cadenceDays":1,"lookbackDays":365,"minimumInstruments":50,"minimumSamples":60,"holdoutPct":20}','system','Initial shadow learning settings'),
('monitoring',1,'{"minimumRuns":25,"historyRuns":100,"deviations":3,"feedHours":24,"quarantine":1,"pipelineMinutes":60,"minimumTrades":0,"longRunMinutes":120,"attentionFirst":true}', 'system','Initial shared monitoring defaults');
insert into workspace_config_revision(scope,revision,settings,actor,reason)
 select feed_id,1,jsonb_build_object('enabled',enabled,'intervalMinutes',interval_minutes),'system','Existing feed schedule'
 from intelligence_feed_monitor;

-- The feed row serializes edits from this interface and existing collector settings clients.
create function record_feed_configuration() returns trigger language plpgsql as $$
begin
 insert into workspace_config_revision(scope,revision,settings,actor,reason,restored_from)
 select new.feed_id,coalesce(max(revision),0)+1,
        jsonb_build_object('enabled',new.enabled,'intervalMinutes',new.interval_minutes),
        coalesce(nullif(current_setting('auratrade.config_actor',true),''),'database'),
        coalesce(nullif(current_setting('auratrade.config_reason',true),''),'Feed schedule updated'),
        nullif(current_setting('auratrade.config_restore',true),'')::bigint
 from workspace_config_revision where scope=new.feed_id;
 return new;
end $$;
create trigger feed_config_update after update of enabled,interval_minutes on intelligence_feed_monitor
 for each row when ((old.enabled,old.interval_minutes) is distinct from (new.enabled,new.interval_minutes))
 execute function record_feed_configuration();

create index job_run_finished_review on job_run(finished_at desc,id desc) where finished_at>=started_at and status in ('SUCCEEDED','FAILED','PARTIAL');

-- Frozen inputs and outcomes. No path from these tables to execution.
create table shadow_experiment (
 id bigint generated always as identity primary key,
 scope text not null default 'learning' check(scope='learning'),
 revision bigint not null,
 cutoff date not null,
 created_at timestamptz not null default clock_timestamp(),
 data jsonb not null, result jsonb not null,
 unique(revision,cutoff),
 foreign key(scope,revision) references workspace_config_revision(scope,revision)
);
create table shadow_review(
 experiment_id bigint primary key references shadow_experiment(id),
 decision text not null check(decision in ('RETAIN','REJECT')),
 reviewer text not null,reason text not null,
 reviewed_at timestamptz not null default clock_timestamp()
);
create trigger immutable_experiment before update or delete or truncate on shadow_experiment
 for each statement execute function protect_workspace_config();
create trigger immutable_review before update or delete or truncate on shadow_review
 for each statement execute function protect_workspace_config();
create index mi_available_observation on market_intelligence_source_document(source_seen_at) where ingestion_status='NORMALIZED';
