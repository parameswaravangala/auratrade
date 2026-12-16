package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-level write guards for HISTORICAL_ONLY identities (V84; Jira execution order 10955, step
 * 2). The guards are checked directly in SQL, so they hold even if a Java caller forgets its own
 * check. Each refusal runs in a savepoint that is rolled back. Positive controls show that exits,
 * raw candles and a promoted identity still work.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class HistoricalIdentityWriteGuardIT extends PostgresIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
  private static final String HIST = "INE0HIST0001";
  private static final String LIVE = "INE0LIVE0001";

  @Autowired JdbcClient jdbc;

  @Test
  void providerKeyIsRefusedForAHistoricalIdentity() {
    long historical = historical(HIST);
    refusedWith(() -> providerKey(historical, "UPSTOX", "NSE_EQ|" + HIST), "HISTORICAL_ONLY");
  }

  @Test
  void providerKeyIsAllowedAfterPromotionAndForALiveControl() {
    long historical = historical(HIST);
    promote(historical, HIST);
    providerKey(historical, "UPSTOX", "NSE_EQ|" + HIST);
    long live = live(LIVE);
    providerKey(live, "UPSTOX", "NSE_EQ|" + LIVE);
    assertThat(count("instrument_provider_key where instrument_id = " + historical)).isEqualTo(1);
  }

  @Test
  void watchlistItemIsRefusedForAHistoricalIdentity() {
    long historical = historical(HIST);
    long watchlist = watchlist();
    refusedWith(() -> watchlistItem(watchlist, historical), "HISTORICAL_ONLY");
  }

  @Test
  void watchlistItemIsAllowedForALiveControl() {
    long live = live(LIVE);
    watchlistItem(watchlist(), live);
    assertThat(count("watchlist_item where instrument_id = " + live)).isEqualTo(1);
  }

  @Test
  void paperPositionIsRefusedForAHistoricalIdentity() {
    long account = account("guard-position");
    long historical = historical(HIST);
    refusedWith(() -> position(account, historical), "HISTORICAL_ONLY");
  }

  @Test
  void entryBuyIsRefusedForAHistoricalIdentity() {
    long account = account("guard-buy");
    long historical = historical(HIST);
    refusedWith(() -> order(account, historical, "BUY", "ENTRY"), "HISTORICAL_ONLY");
  }

  @Test
  void anySellIsRefusedForAHistoricalIdentity() {
    long account = account("guard-sell");
    long historical = historical(HIST);
    refusedWith(() -> order(account, historical, "SELL", "STOP"), "HISTORICAL_ONLY");
    assertThat(count("paper_order where account_id = " + account)).isZero();
  }

  @Test
  void rebindingAnOrderToAHistoricalIdentityIsRefused() {
    long account = account("guard-rebind");
    long live = live(LIVE);
    long historical = historical(HIST);
    long orderId = order(account, live, "SELL", "STOP");
    refusedWith(
        () ->
            jdbc.sql("update paper_order set instrument_id = :i where id = :id")
                .param("i", historical)
                .param("id", orderId)
                .update(),
        "HISTORICAL_ONLY");
  }

  @Test
  void changingTheSideOfAnOrderOnAHistoricalIdentityIsRefused() {
    // A historical order cannot exist, so the side change is refused for a live row moved onto a
    // historical identity in the same statement, and for any side change on a historical row.
    long account = account("guard-side");
    long live = live(LIVE);
    long historical = historical(HIST);
    long orderId = order(account, live, "SELL", "STOP");
    refusedWith(
        () ->
            jdbc.sql("update paper_order set side = 'BUY', instrument_id = :i where id = :id")
                .param("i", historical)
                .param("id", orderId)
                .update(),
        "HISTORICAL_ONLY");
    assertThat(count("paper_order where id = " + orderId + " and side = 'SELL'")).isEqualTo(1);
  }

  @Test
  void upsertOfAnOrderOntoAHistoricalIdentityIsRefused() {
    long account = account("guard-upsert-order");
    long live = live(LIVE);
    long historical = historical(HIST);
    long orderId = order(account, live, "SELL", "STOP");
    refusedWith(
        () ->
            jdbc.sql(
                    """
                    insert into paper_order (id, account_id, instrument_id, symbol, side, quantity,
                                             reason, signal_date, fill_date, status, created_at)
                    values (:id, :a, :i, 'SYNTH', 'SELL', 1, 'STOP', '2026-12-01', '2026-12-02',
                            'PROPOSED', :now)
                    on conflict (id) do update set instrument_id = excluded.instrument_id
                    """)
                .param("id", orderId)
                .param("a", account)
                .param("i", historical)
                .param("now", Timestamp.from(NOW))
                .update(),
        "HISTORICAL_ONLY");
    assertThat(count("paper_order where id = " + orderId + " and instrument_id = " + live))
        .isEqualTo(1);
  }

  @Test
  void rebindingAProviderKeyToAHistoricalIdentityIsRefused() {
    long live = live(LIVE);
    long historical = historical(HIST);
    providerKey(live, "UPSTOX", "NSE_EQ|" + LIVE);
    refusedWith(
        () ->
            jdbc.sql(
                    """
                    update instrument_provider_key set instrument_id = :i
                     where provider = 'UPSTOX' and provider_key = :key
                    """)
                .param("i", historical)
                .param("key", "NSE_EQ|" + LIVE)
                .update(),
        "HISTORICAL_ONLY");
    assertThat(count("instrument_provider_key where instrument_id = " + live)).isEqualTo(1);
  }

  @Test
  void upsertOfAProviderKeyOntoAHistoricalIdentityIsRefused() {
    long live = live(LIVE);
    long historical = historical(HIST);
    providerKey(live, "UPSTOX", "NSE_EQ|" + LIVE);
    refusedWith(
        () ->
            jdbc.sql(
                    """
                    insert into instrument_provider_key (provider, provider_key, instrument_id,
                                                         first_seen_on, last_seen_on)
                    values ('UPSTOX', :key, :i, '2026-12-15', '2026-12-15')
                    on conflict (provider, provider_key)
                      do update set instrument_id = excluded.instrument_id
                    """)
                .param("key", "NSE_EQ|" + LIVE)
                .param("i", historical)
                .update(),
        "HISTORICAL_ONLY");
    assertThat(count("instrument_provider_key where instrument_id = " + live)).isEqualTo(1);
  }

  @Test
  void entryBuyIsAllowedForALiveControl() {
    long account = account("guard-live-buy");
    long live = live(LIVE);
    order(account, live, "BUY", "ENTRY");
    assertThat(count("paper_order where account_id = " + account + " and side = 'BUY'"))
        .isEqualTo(1);
  }

  @Test
  void rawCandlesAreAllowedForAHistoricalIdentity() {
    long historical = historical(HIST);
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', 'NSE_BHAVCOPY_RAW', timestamp with time zone '2014-04-01 00:00+05:30',
                    100, 110, 95, 105, 1000, :now)
            """)
        .param("id", historical)
        .param("now", Timestamp.from(NOW))
        .update();
    assertThat(count("candle where instrument_id = " + historical)).isEqualTo(1);
  }

  /**
   * Runs a statement that must be refused. The refusal aborts the transaction, so it runs inside a
   * savepoint that is rolled back, which keeps the test transaction usable.
   */
  private void refusedWith(Runnable statement, String message) {
    jdbc.sql("savepoint refusal").update();
    try {
      assertThatThrownBy(statement::run).hasMessageContaining(message);
    } finally {
      jdbc.sql("rollback to savepoint refusal").update();
    }
  }

  private long historical(String isin) {
    jdbc.sql(
            "insert into instrument (exchange, isin, identity_scope) values ('NSE', :isin, 'HISTORICAL_ONLY')")
        .param("isin", isin)
        .update();
    return idOf(isin);
  }

  private long live(String isin) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', 'SYNTH', 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-15')
            """)
        .param("isin", isin)
        .update();
    return idOf(isin);
  }

  /** The promotion path: the transaction-local flag, then a LIVE_MASTER row with master fields. */
  private void promote(long id, String isin) {
    jdbc.sql("select set_config('auratrade.promote_instrument', 'on', true)").query().singleRow();
    jdbc.sql(
            """
            update instrument set identity_scope = 'LIVE_MASTER', segment = 'EQ',
                trading_symbol = 'SYNTH', series = 'EQ', instrument_type = 'EQ',
                tick_size = 0.05, lot_size = 1, first_seen_on = '2014-01-01',
                last_seen_on = '2026-12-15'
            where id = :id and isin = :isin
            """)
        .param("id", id)
        .param("isin", isin)
        .update();
    jdbc.sql("select set_config('auratrade.promote_instrument', 'off', true)").query().singleRow();
  }

  private void providerKey(long instrument, String provider, String key) {
    jdbc.sql(
            """
            insert into instrument_provider_key (provider, provider_key, instrument_id,
                                                 first_seen_on, last_seen_on)
            values (:provider, :key, :id, '2026-12-15', '2026-12-15')
            """)
        .param("provider", provider)
        .param("key", key)
        .param("id", instrument)
        .update();
  }

  private long watchlist() {
    return jdbc.sql("insert into watchlist (account_id, created_at) values (:a, :now) returning id")
        .param("a", account("guard-watchlist"))
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private void watchlistItem(long watchlist, long instrument) {
    jdbc.sql(
            """
            insert into watchlist_item (watchlist_id, instrument_id, symbol, added_at, added_by,
                                        added_from, tags_at_add)
            values (:w, :i, 'SYNTH', :now, 'OWNER', 'OTHER', '{}'::text[])
            """)
        .param("w", watchlist)
        .param("i", instrument)
        .param("now", Timestamp.from(NOW))
        .update();
  }

  private void position(long account, long instrument) {
    jdbc.sql(
            """
            insert into paper_position (account_id, instrument_id, symbol, quantity, entry_price,
                                        entry_date, entry_costs, stop_price, sessions_held)
            values (:a, :i, 'SYNTH', 1, 100, '2026-12-01', 0, 90, 1)
            """)
        .param("a", account)
        .param("i", instrument)
        .update();
  }

  private long order(long account, long instrument, String side, String reason) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
                                     signal_date, fill_date, status, created_at)
            values (:a, :i, 'SYNTH', :side, 1, :reason, '2026-12-01', '2026-12-02', 'PROPOSED', :now)
            returning id
            """)
        .param("a", account)
        .param("i", instrument)
        .param("side", side)
        .param("reason", reason)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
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

  private long idOf(String isin) {
    return jdbc.sql("select id from instrument where exchange = 'NSE' and isin = :isin")
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private long count(String fromAndWhere) {
    return jdbc.sql("select count(*) from " + fromAndWhere).query(Long.class).single();
  }
}
