-- A minute the replay driver skipped is a coverage gap, never silently absent.
alter table replay_signal_coverage drop constraint replay_signal_coverage_reason_check;
alter table replay_signal_coverage add constraint replay_signal_coverage_reason_check
  check (reason in ('MISSING_OR_INCOMPLETE_BAR','NO_TRADED_VOLUME','FRAME_NOT_REPLAYED'));
