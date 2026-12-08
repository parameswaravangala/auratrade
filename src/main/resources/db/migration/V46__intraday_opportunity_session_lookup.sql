create index idx_intraday_opportunity_session_candle
  on intraday_opportunity (session_date, candle_time desc, id desc);
