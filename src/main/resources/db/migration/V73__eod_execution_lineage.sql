-- Replay observations created before this migration have unknown revision lineage.
alter table replay_plan_outcome add column evaluated_revision integer;
alter table replay_plan_outcome add constraint replay_plan_outcome_evaluated_revision_fk
  foreign key (recommendation_id, evaluated_revision)
  references recommendation_revision (recommendation_id, revision) on delete restrict;

create index paper_strategy_authorization_evaluation_idx
  on paper_strategy_authorization (run_id, instrument_id);
