package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.watchlist.WatchlistRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Direct-ID writes refuse HISTORICAL_ONLY instruments (OM-27 reader audit, 10953). Each test has a
 * live control so a refusal cannot be an accident of the fixture. Synthetic rows only; each test
 * rolls back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class HistoricalScopeGuardIT extends PostgresIntegrationTest {

  private static final LocalDate EX_DATE = LocalDate.parse("2017-07-10");
  private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired PriceAdjustmentRepository adjustments;
  @Autowired WatchlistRepository watchlists;

  @Test
  void priceAdjustmentReviewRefusesAHistoricalInstrument() {
    long historical = historicalInstrument("INE00GUARDH1");
    insertPendingAdjustment(historical);

    boolean updated = adjustments.review(historical, "UPSTOX", EX_DATE, "REJECTED", "synthetic");

    assertThat(updated).isFalse();
    assertThat(adjustmentStatus(historical)).isEqualTo("UNMATCHED");
  }

  @Test
  void priceAdjustmentReviewStillWorksForALiveInstrument() {
    long live = liveInstrument("INE00GUARDL1");
    insertPendingAdjustment(live);

    boolean updated = adjustments.review(live, "UPSTOX", EX_DATE, "REJECTED", "synthetic");

    assertThat(updated).isTrue();
    assertThat(adjustmentStatus(live)).isEqualTo("REJECTED");
  }

  @Test
  void watchlistRemoveRefusesAHistoricalInstrument() {
    long account = account("guard-historical");
    long list = watchlistFor(account);
    long historical = historicalInstrument("INE00GUARDH2");
    insertWatchlistItem(list, historical);

    boolean removed = watchlists.remove(list, historical);

    assertThat(removed).isFalse();
    assertThat(watchlistItemCount(list, historical)).isEqualTo(1);
  }

  @Test
  void watchlistRemoveStillWorksForALiveInstrument() {
    long account = account("guard-live");
    long list = watchlistFor(account);
    long live = liveInstrument("INE00GUARDL2");
    insertWatchlistItem(list, live);

    boolean removed = watchlists.remove(list, live);

    assertThat(removed).isTrue();
    assertThat(watchlistItemCount(list, live)).isZero();
  }

  private long historicalInstrument(String isin) {
    return jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', :isin, 'HISTORICAL_ONLY')
            returning id
            """)
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private long liveInstrument(String isin) {
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            returning id
            """)
        .param("symbol", "SYN" + isin.substring(isin.length() - 6))
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private void insertPendingAdjustment(long instrumentId) {
    jdbc.sql(
            """
            insert into price_adjustment (instrument_id, candle_source, ex_date, factor,
              observed_ratio, source, status, detail, detected_at)
            values (:id, 'UPSTOX', :exDate, null, 2.0, 'INFERRED', 'UNMATCHED', 'synthetic',
                    :now)
            """)
        .param("id", instrumentId)
        .param("exDate", EX_DATE)
        .param("now", Timestamp.from(NOW))
        .update();
  }

  private String adjustmentStatus(long instrumentId) {
    return jdbc.sql(
            "select status from price_adjustment where instrument_id = :id and ex_date = :exDate")
        .param("id", instrumentId)
        .param("exDate", EX_DATE)
        .query(String.class)
        .single();
  }

  private long account(String name) {
    return jdbc.sql(
            """
            insert into paper_account (name, screen, initial_capital, cash, max_positions,
              risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
              slippage_bps, go_live_criteria, started_on, created_at)
            values (:name, 'screen-x', 1000000, 1000000, 10, 0.01, 0.2, 3, 120, true, 5,
                    'synthetic criteria', '2026-12-01', :now)
            returning id
            """)
        .param("name", name)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private long watchlistFor(long accountId) {
    return jdbc.sql(
            """
            insert into watchlist (account_id, created_at) values (:account, :now)
            returning id
            """)
        .param("account", accountId)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private void insertWatchlistItem(long watchlistId, long instrumentId) {
    jdbc.sql(
            """
            insert into watchlist_item (watchlist_id, instrument_id, symbol, added_at, added_by,
              added_from, tags_at_add)
            values (:list, :instrument, 'SYNWL', :now, 'OWNER', 'RADAR', '{}'::text[])
            """)
        .param("list", watchlistId)
        .param("instrument", instrumentId)
        .param("now", Timestamp.from(NOW))
        .update();
  }

  private long watchlistItemCount(long watchlistId, long instrumentId) {
    return jdbc.sql(
            "select count(*) from watchlist_item where watchlist_id = :list and instrument_id = :id")
        .param("list", watchlistId)
        .param("id", instrumentId)
        .query(Long.class)
        .single();
  }
}
