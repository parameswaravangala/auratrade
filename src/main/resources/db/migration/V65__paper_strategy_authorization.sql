-- Only an explicit approval can attach a stored strategy plan to a paper entry.
CREATE TABLE paper_strategy_authorization (
  entry_order_id BIGINT PRIMARY KEY REFERENCES paper_order(id) ON DELETE CASCADE,
  run_id BIGINT NOT NULL,
  instrument_id BIGINT NOT NULL,
  first_session DATE NOT NULL,
  last_session DATE NOT NULL,
  FOREIGN KEY (run_id, instrument_id)
    REFERENCES strategy_evaluation(run_id, instrument_id),
  CHECK (last_session >= first_session)
);

CREATE INDEX paper_strategy_authorization_window_idx
  ON paper_strategy_authorization (last_session, first_session);

COMMENT ON TABLE paper_strategy_authorization IS
  'Explicit paper approval pins a passing evaluation, its exact strategy version and the entry window.';

ALTER TABLE paper_position
  ADD COLUMN strategy_entry_order_id BIGINT UNIQUE
    REFERENCES paper_strategy_authorization(entry_order_id) ON DELETE SET NULL,
  ADD COLUMN strategy_entry_quantity BIGINT CHECK (strategy_entry_quantity > 0),
  ADD COLUMN strategy_invalidation_date DATE,
  ADD COLUMN strategy_invalidation_close NUMERIC CHECK (strategy_invalidation_close > 0),
  ADD CONSTRAINT ck_paper_strategy_invalidation_evidence CHECK
    ((strategy_invalidation_date IS NULL) = (strategy_invalidation_close IS NULL));

-- Keep each authorized partial target distinct from a later stop or invalidation.
CREATE TABLE paper_strategy_exit (
  entry_order_id BIGINT NOT NULL
    REFERENCES paper_strategy_authorization(entry_order_id) ON DELETE CASCADE,
  rule_key TEXT NOT NULL CHECK (length(rule_key) BETWEEN 1 AND 40),
  exit_order_id BIGINT NOT NULL UNIQUE REFERENCES paper_order(id) ON DELETE CASCADE,
  paper_trade_id BIGINT NOT NULL UNIQUE REFERENCES paper_trade(id) ON DELETE CASCADE,
  provider_key TEXT NOT NULL CHECK (length(provider_key) > 0),
  trigger_at TIMESTAMPTZ NOT NULL,
  observed_price NUMERIC NOT NULL CHECK (observed_price > 0),
  condition_price NUMERIC NOT NULL CHECK (condition_price > 0),
  PRIMARY KEY (entry_order_id, rule_key)
);

CREATE VIEW paper_strategy_next_target AS
SELECT DISTINCT ON (entry_order_id) entry_order_id, price
FROM (
  SELECT a.entry_order_id, target.stage,
    levels.entry + (levels.entry - levels.stop) * (target.rule ->> 'rMultiple')::numeric AS price,
    p.strategy_entry_quantity AS shares,
    (target.rule ->> 'fraction')::numeric AS fraction,
    sum((target.rule ->> 'fraction')::numeric)
      OVER (PARTITION BY a.entry_order_id ORDER BY target.stage) AS cumulative
  FROM paper_position p
  JOIN paper_strategy_authorization a ON a.entry_order_id = p.strategy_entry_order_id
  JOIN strategy_evaluation e ON e.run_id = a.run_id AND e.instrument_id = a.instrument_id
  CROSS JOIN LATERAL jsonb_array_elements(e.trade_plan -> 'targets') WITH ORDINALITY target(rule, stage)
  CROSS JOIN LATERAL (
    SELECT (e.trade_plan #>> '{entry,trigger}')::numeric AS entry,
           (e.trade_plan ->> 'stop')::numeric AS stop
  ) levels
) targets
WHERE floor(shares * cumulative) > floor(shares * (cumulative - fraction))
  AND NOT EXISTS (
    SELECT 1 FROM paper_strategy_exit e
    WHERE e.entry_order_id = targets.entry_order_id AND e.rule_key = 'TARGET_' || (targets.stage - 1)
  )
ORDER BY entry_order_id, stage;
