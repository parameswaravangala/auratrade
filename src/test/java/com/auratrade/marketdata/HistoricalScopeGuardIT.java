package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.watchlist.WatchlistRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * HISTORICAL_ONLY instruments are kept out of direct-ID writes and live watchlist reads (OM-27
 * reader audit, 10953; review of PR #248). Remediation stays possible: a legacy historical
 * watchlist row can still be removed. Each refusal has a live control. Synthetic rows only; each
 * test rolls back.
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
  void watchlistAddRefusesAHistoricalInstrument() {
    long list = watchlistFor(account("guard-add-historical"));
    long historical = historicalInstrument("INE00GUARDH2");

    boolean added = watchlists.add(list, item(historical, "SYNHIST"));

    assertThat(added).isFalse();
    assertThat(watchlistItemCount(list, historical)).isZero();
  }

  @Test
  void watchlistReadsKeepTheLiveControlAndTheDatabaseRefusesAHistoricalRow() {
    long account = account("guard-visibility");
    long list = watchlistFor(account);
    long historical = historicalInstrument("INE00GUARDH3");
    long live = liveInstrument("INE00GUARDL3");
    // V84: the database refuses a historical row, so a legacy row cannot be seeded for this read
    // path.
    refusedInsert(list, historical);
    insertWatchlistItem(list, live);

    List<WatchlistRepository.Item> items = watchlists.items(list);

    assertThat(items).extracting(WatchlistRepository.Item::instrumentId).containsExactly(live);
    assertThat(watchlists.count(list)).isEqualTo(1);
    assertThat(watchlists.countForAccount(account)).isEqualTo(1);
  }

  @Test
  void watchlistRemoveStillWorksForALiveInstrument() {
    long list = watchlistFor(account("guard-cleanup"));
    long live = liveInstrument("INE00GUARDL5");
    insertWatchlistItem(list, live);

    boolean removed = watchlists.remove(list, live);

    assertThat(removed).isTrue();
    assertThat(watchlistItemCount(list, live)).isZero();
  }

  /** Runs an insert that must be refused, in a savepoint so the test transaction stays usable. */
  private void refusedInsert(long watchlistId, long instrumentId) {
    jdbc.sql("savepoint refused_watchlist_item").update();
    try {
      assertThatThrownBy(() -> insertWatchlistItem(watchlistId, instrumentId))
          .hasMessageContaining("HISTORICAL_ONLY");
    } finally {
      jdbc.sql("rollback to savepoint refused_watchlist_item").update();
    }
  }

  @Test
  void watchlistAddStillWorksForALiveInstrument() {
    long list = watchlistFor(account("guard-add-live"));
    long live = liveInstrument("INE00GUARDL4");

    boolean added = watchlists.add(list, item(live, "SYNLIVE"));

    assertThat(added).isTrue();
    assertThat(watchlistItemCount(list, live)).isEqualTo(1);
  }

  private WatchlistRepository.Item item(long instrumentId, String symbol) {
    return new WatchlistRepository.Item(
        instrumentId,
        symbol,
        NOW,
        "OWNER",
        "RADAR",
        null,
        null,
        new BigDecimal("50"),
        List.of(),
        null);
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
