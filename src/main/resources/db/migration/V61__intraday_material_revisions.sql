-- A material revision must not widen the original risk or relax invalidation.
CREATE FUNCTION intraday_material_plan_change(old_plan JSONB, new_plan JSONB)
RETURNS BOOLEAN LANGUAGE sql IMMUTABLE STRICT AS $$
  SELECT coalesce(
    (old_plan->>'entry')::numeric > (old_plan->>'stop')::numeric
    AND (new_plan->>'entry')::numeric > (new_plan->>'stop')::numeric
    AND (new_plan->>'maxEntry')::numeric >= (new_plan->>'entry')::numeric
    AND (new_plan->>'target')::numeric > (new_plan->>'maxEntry')::numeric
    AND (new_plan->>'stop')::numeric >= (old_plan->>'stop')::numeric
    AND (new_plan->>'invalidation')::numeric >= (old_plan->>'invalidation')::numeric
    AND (new_plan->>'maxEntry')::numeric - (new_plan->>'stop')::numeric
        <= (old_plan->>'maxEntry')::numeric - (old_plan->>'stop')::numeric
    AND greatest(
      abs((new_plan->>'entry')::numeric - (old_plan->>'entry')::numeric),
      abs((new_plan->>'stop')::numeric - (old_plan->>'stop')::numeric),
      abs((new_plan->>'maxEntry')::numeric - (old_plan->>'maxEntry')::numeric),
      abs((new_plan->>'target')::numeric - (old_plan->>'target')::numeric),
      abs((new_plan->>'invalidation')::numeric - (old_plan->>'invalidation')::numeric)
    ) >= ((old_plan->>'entry')::numeric - (old_plan->>'stop')::numeric) * 0.25,
    false);
$$;

-- Research observations only, never fills or orders.
CREATE OR REPLACE FUNCTION recommendation_revision_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  rec recommendation%ROWTYPE;
  prev recommendation_revision%ROWTYPE;
  source_run strategy_run%ROWTYPE;
  evaluation strategy_evaluation%ROWTYPE;
  evidence recommendation_market_evidence%ROWTYPE;
  win intraday_run_window%ROWTYPE;
  pin intraday_evaluation_evidence%ROWTYPE;
  expected_rank INT;
  prior_plan JSONB;
  prior_source TEXT;
BEGIN
  SELECT * INTO STRICT rec FROM recommendation WHERE id = NEW.recommendation_id FOR UPDATE;
  SELECT * INTO STRICT source_run FROM strategy_run WHERE id = NEW.run_id;
  SELECT * INTO STRICT evaluation FROM strategy_evaluation
    WHERE run_id = NEW.run_id AND instrument_id = NEW.instrument_id;
  IF rec.style = 'SWING' THEN
    IF NEW.candle_time IS NOT NULL OR EXISTS
        (SELECT 1 FROM intraday_run_window WHERE run_id=NEW.run_id) THEN
      RAISE EXCEPTION 'swing recommendation requires EOD lineage';
    END IF;
  ELSE
    SELECT * INTO STRICT win FROM intraday_run_window WHERE run_id=NEW.run_id;
    SELECT * INTO STRICT pin FROM intraday_evaluation_evidence
      WHERE run_id=NEW.run_id AND instrument_id=NEW.instrument_id;
    IF NEW.candle_time IS NULL OR NEW.candle_time <> win.window_start
       OR pin.candle_time IS DISTINCT FROM NEW.candle_time OR NOT pin.volume_complete
       OR pin.observed_at > NEW.observed_at OR win.membership_date <> NEW.session_date
       OR source_run.provider <> win.candle_source
       OR source_run.status <> 'COMPLETED' OR source_run.coverage_pct <> 100
       OR source_run.universe_count <> 500 OR source_run.covered_count <> 500
       OR evaluation.evaluation_status <> 'PASSED'
       OR rec.signal_type IS DISTINCT FROM evaluation.trade_plan->>'signalType'
       OR NOT EXISTS (SELECT 1 FROM instrument WHERE id=NEW.instrument_id AND exchange='NSE')
       OR (evaluation.trade_plan->>'validUntil') IS NULL
       OR NEW.valid_until > (evaluation.trade_plan->>'validUntil')::timestamptz
       OR (NEW.revision=1 AND NEW.valid_until IS DISTINCT FROM
           (evaluation.trade_plan->>'validUntil')::timestamptz)
       OR NEW.state NOT IN ('PUBLISHED','EXPIRED','INVALIDATED','TRIGGERED','STALE') THEN
      RAISE EXCEPTION 'intraday recommendation evidence mismatch';
    END IF;
    SELECT count(*)+1 INTO expected_rank FROM strategy_evaluation p
      WHERE p.run_id=NEW.run_id AND p.evaluation_status='PASSED'
        AND (p.score > evaluation.score OR (p.score=evaluation.score
          AND (p.symbol,p.instrument_id)<(evaluation.symbol,evaluation.instrument_id)));
    IF expected_rank > 5 OR NEW.rank_in_run IS DISTINCT FROM expected_rank THEN
      RAISE EXCEPTION 'intraday recommendation outside top five';
    END IF;
    IF NEW.state='PUBLISHED' AND (NEW.published_at>=NEW.valid_until
        OR NEW.published_at>win.window_end+interval '2 minutes') THEN
      RAISE EXCEPTION 'intraday publication outside fresh evaluation window';
    END IF;
  END IF;
  IF rec.instrument_id <> NEW.instrument_id OR rec.strategy_id <> source_run.strategy_id
     OR rec.strategy_version <> source_run.strategy_version
     OR NEW.session_date <> source_run.session_date
     OR NEW.session_date < rec.signal_session
     OR NEW.published_at < rec.first_published_at
     OR NEW.published_at < source_run.completed_at THEN
    RAISE EXCEPTION 'recommendation lineage mismatch';
  END IF;
  IF NEW.state = 'PUBLISHED' AND (source_run.status = 'FAILED_CLOSED'
     OR evaluation.evaluation_status <> 'PASSED') THEN
    RAISE EXCEPTION 'publication requires passing evaluation';
  END IF;
  IF NEW.state = 'PUBLISHED' AND source_run.status = 'PARTIAL'
     AND NOT NEW.warnings @> '["PARTIAL_RUN"]'::jsonb THEN
    RAISE EXCEPTION 'partial publication requires warning';
  END IF;
  SELECT * INTO prev FROM recommendation_revision
    WHERE recommendation_id = rec.id ORDER BY revision DESC LIMIT 1;
  IF NOT FOUND THEN
    IF NEW.revision <> 1 OR NEW.state <> 'PUBLISHED' OR NEW.change_reason <> 'NEW'
       OR NEW.session_date <> rec.signal_session OR NEW.published_at <> rec.first_published_at THEN
      RAISE EXCEPTION 'invalid first recommendation revision';
    END IF;
  ELSE
    IF NEW.revision <> prev.revision + 1 OR prev.state <> 'PUBLISHED'
       OR NEW.observed_at < prev.observed_at OR NEW.published_at < prev.published_at
       OR NEW.session_date < prev.session_date
       OR NEW.state NOT IN ('PUBLISHED', 'TRIGGERED', 'EXPIRED', 'WITHDRAWN', 'INVALIDATED', 'STALE')
       OR NEW.change_reason <> (CASE WHEN NEW.state = 'PUBLISHED' THEN 'MATERIAL_CHANGE' ELSE NEW.state END) THEN
      RAISE EXCEPTION 'invalid recommendation revision sequence or transition';
    END IF;
  END IF;
  IF rec.style='INTRADAY' AND NEW.state='PUBLISHED' AND NEW.revision>1 THEN
    SELECT e.trade_plan,w.candle_source INTO STRICT prior_plan,prior_source
      FROM strategy_evaluation e JOIN intraday_run_window w ON w.run_id=e.run_id
      WHERE e.run_id=prev.run_id AND e.instrument_id=prev.instrument_id;
    IF win.candle_source <> 'UPSTOX_LIVE' OR prior_source <> win.candle_source
       OR NEW.run_id<=prev.run_id OR NEW.session_date<>prev.session_date
       OR NEW.candle_time<=prev.candle_time
       OR NEW.published_at<prev.published_at+interval '5 minutes'
       OR NEW.observed_at<prev.observed_at+interval '5 minutes'
       OR NEW.valid_until<>prev.valid_until
       OR NOT intraday_material_plan_change(prior_plan,evaluation.trade_plan)
       OR NOT EXISTS (
         SELECT 1 FROM regime_snapshot g
         WHERE source_run.regime_snapshot_ids @> jsonb_build_array(g.id)
           AND g.methodology_id='nifty-trend' AND g.methodology_version='1.0.0'
           AND g.complete AND g.computed_at<=source_run.started_at
           AND g.session_date<source_run.session_date
           AND (g.state='BULLISH' OR
                (g.state='SIDEWAYS' AND rec.strategy_id='vwap-reclaim'))
           AND g.features->>'replayRegimeProvenance'
               IS DISTINCT FROM 'RECONSTRUCTED_KNOWN_INPUTS')
       THEN RAISE EXCEPTION 'intraday material revision rejected by stability or risk policy';
    END IF;
  END IF;
  IF NEW.state = 'EXPIRED' AND (NEW.observed_at < NEW.valid_until
      OR NEW.valid_until <> prev.valid_until OR NEW.run_id <> prev.run_id) THEN
    RAISE EXCEPTION 'expiry must preserve prior evidence and respect deadline';
  END IF;
  IF NEW.state = 'WITHDRAWN' AND (source_run.status <> 'COMPLETED'
      OR evaluation.evaluation_status <> 'FAILED' OR NEW.run_id <= prev.run_id) THEN
    RAISE EXCEPTION 'withdrawal requires newer completed rejecting evaluation';
  END IF;
  IF NEW.state IN ('TRIGGERED', 'INVALIDATED', 'STALE') THEN
    SELECT * INTO STRICT evidence FROM recommendation_market_evidence
      WHERE recommendation_id = rec.id AND id = NEW.market_evidence_id;
    IF rec.style = 'INTRADAY' AND (
        evidence.provider <> win.candle_source OR
        (NEW.state='INVALIDATED' AND
          (evidence.observation_kind <> 'MINUTE_CLOSE' OR NOT evidence.source_verified
           OR NOT evidence.coverage_complete OR evidence.price IS NULL
           OR evidence.price >= (evaluation.trade_plan->>'invalidation')::numeric))
        OR (NEW.state='TRIGGERED' AND
          (evidence.observation_kind <> 'TRADE' OR NOT evidence.source_verified
           OR NOT evidence.coverage_complete OR evidence.price IS NULL
           OR evidence.price < (evaluation.trade_plan->>'entry')::numeric
           OR evidence.price > (evaluation.trade_plan->>'maxEntry')::numeric
           OR evidence.assessed_at-evidence.observed_at > interval '5 seconds'))
        OR (NEW.state='STALE' AND
          (evidence.observation_kind <> 'FEED_GAP' OR evidence.coverage_complete))
        ) THEN
      RAISE EXCEPTION 'invalid intraday market evidence';
    END IF;
    IF rec.style = 'SWING' AND evidence.observation_kind = 'MINUTE_CLOSE' THEN
      RAISE EXCEPTION 'minute evidence cannot invalidate swing recommendation';
    END IF;
    IF evidence.evaluated_revision <> prev.revision OR evidence.decision <> NEW.state
       OR evidence.assessed_at > NEW.published_at OR evidence.observed_at > NEW.observed_at
       OR evidence.observed_at < prev.published_at
       OR NEW.run_id <> prev.run_id OR NEW.valid_until <> prev.valid_until
       OR (NEW.state IN ('TRIGGERED', 'INVALIDATED')
           AND evidence.observed_at >= prev.valid_until) THEN
      RAISE EXCEPTION 'market lifecycle evidence mismatch';
    END IF;
  ELSIF NEW.market_evidence_id IS NOT NULL THEN
    RAISE EXCEPTION 'unexpected market lifecycle evidence';
  END IF;
  RETURN NEW;
END;
$$;

