package com.auratrade.marketdata;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Test fixture for legacy defences (OM-27 review correction 5). The V84 guards refuse the state the
 * Java defences protect against, so a test that asserts those defences must seed that state first.
 * This disables the four V84 triggers for the current test transaction only. Production guards are
 * not changed, and the transaction rolls the DDL back. Only @Transactional test classes may call
 * it.
 */
public final class LegacyHistoricalState {

  private LegacyHistoricalState() {}

  public static void disableV84Guards(JdbcClient jdbc) {
    jdbc.sql(
            "alter table instrument_provider_key disable trigger trg_provider_key_historical_guard")
        .update();
    jdbc.sql("alter table watchlist_item disable trigger trg_watchlist_item_historical_guard")
        .update();
    jdbc.sql("alter table paper_position disable trigger trg_paper_position_historical_guard")
        .update();
    jdbc.sql("alter table paper_order disable trigger trg_paper_order_historical_guard").update();
  }
}
