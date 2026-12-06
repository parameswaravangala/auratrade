ALTER TABLE market_context_observation
  DROP CONSTRAINT market_context_observation_context_type_check,
  ADD CONSTRAINT market_context_observation_context_type_check
    CHECK (context_type IN ('SECTOR', 'INSTITUTIONAL', 'FUNDAMENTAL', 'NEWS_EVENT', 'EXPOSURE'));
