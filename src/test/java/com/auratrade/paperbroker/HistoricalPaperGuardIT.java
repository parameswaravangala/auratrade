package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Paper session and position queries must not return a HISTORICAL_ONLY instrument, even when a
 * corrupt provider-key row points at it (review of PR #248, item 2). The database has no rule that
 * stops a provider key on a historical identity, so the corrupt reference is created directly. Each
 * refusal has a live control. Synthetic rows only; each test rolls back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class HistoricalPaperGuardIT extends PostgresIntegrationTest {

  private static final LocalDate DAY = LocalDate.parse("2026-12-15");
  private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired PaperRepository paper;

  /** Not a bean: PaperTradingService constructs it, so the test does the same. */
  private PaperPlanSelection selection() {
    return new PaperPlanSelection(jdbc, tools.jackson.databind.json.JsonMapper.builder().build());
  }

  @Test
  void sessionOrdersOmitAHistoricalInstrumentWithACorruptProviderKey() {
    long account = account("hist-orders");
    long historical = historicalInstrument();
    providerKey(historical, "HISTKEY" + unique());
    long order = approvedOrder(account, historical);

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .extracting(PaperRepository.SessionOrder::id)
        .doesNotContain(order);
  }

  @Test
  void sessionOrdersKeepALiveInstrumentControl() {
    long account = account("live-orders");
    long live = liveInstrument();
    String key = "LIVEKEY" + unique();
    providerKey(live, key);
    long order = approvedOrder(account, live);

    assertThat(paper.sessionOrders(DAY, "UPSTOX"))
        .filteredOn(o -> o.id() == order)
        .singleElement()
        .satisfies(o -> assertThat(o.providerKey()).isEqualTo(key));
  }

  @Test
  void watchOmitsAHistoricalPositionWithACorruptProviderKey() {
    long account = account("hist-watch");
    long historical = historicalInstrument();
    providerKey(historical, "HISTKEY" + unique());
    long run = strategyRun("UPSTOX");
    evaluation(run, historical);
    long order = filledEntry(account, historical);
    authorization(order, run, historical);
    position(account, historical, order);

    assertThat(selection().watch("UPSTOX", DAY))
        .extracting(PaperPlanSelection.WatchedPosition::entryOrderId)
        .doesNotContain(order);
  }

  @Test
  void watchKeepsALivePositionControl() {
    long account = account("live-watch");
    long live = liveInstrument();
    providerKey(live, "LIVEKEY" + unique());
    long run = strategyRun("UPSTOX");
    evaluation(run, live);
    long order = filledEntry(account, live);
    authorization(order, run, live);
    position(account, live, order);

    assertThat(selection().watch("UPSTOX", DAY))
        .filteredOn(w -> w.entryOrderId() == order)
        .singleElement()
        .satisfies(w -> {
          assertThat(w.providerKey()).startsWith("LIVEKEY");
          assertThat(w.stop()).isEqualByComparingTo("90");
        });
  }

  private static String unique() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
  }

  private long historicalInstrument() {
    return jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', :isin, 'HISTORICAL_ONLY')
            returning id
            """)
        .param("isin", "IN" + unique().substring(0, 9) + "7")
        .query(Long.class)
        .single();
  }

  private long liveInstrument() {
    String isin = "IN" + unique().substring(0, 9) + "7";
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            returning id
            """)
        .param("symbol", "SYN" + unique().substring(0, 6))
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private void providerKey(long instrumentId, String key) {
    jdbc.sql(
            """
            insert into instrument_provider_key
              (provider, provider_key, instrument_id, first_seen_on, last_seen_on)
            values ('UPSTOX', :key, :id, '2026-01-01', '2026-12-31')
            """)
        .param("key", key)
        .param("id", instrumentId)
        .update();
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
        .param("name", name + unique())
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private long approvedOrder(long account, long instrument) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
              signal_date, fill_date, status, decided_at, created_at)
            values (:account, :instrument, 'SYNORD', 'BUY', 10, 'ENTRY', '2026-12-14',
              :day, 'APPROVED', :now, :now)
            returning id
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("day", DAY)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private long filledEntry(long account, long instrument) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
              signal_date, fill_date, status, fill_price, filled_at, created_at)
            values (:account, :instrument, 'SYNFILL', 'BUY', 10, 'ENTRY', '2026-12-14',
              '2026-12-15', 'FILLED', 100, :now, :now)
            returning id
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private long strategyRun(String provider) {
    jdbc.sql(
            """
            insert into strategy_version
              (strategy_id, version, name, description, descriptor, parameters, registered_at)
            values ('paper-fixture', '1.0.0', 'Fixture', 'Tests', '{"style":"SWING"}', '{}', :now)
            on conflict do nothing
            """)
        .param("now", Timestamp.from(NOW))
        .update();
    String hash = unique() + unique() + unique() + unique() + unique() + unique();
    return jdbc.sql(
            """
            insert into strategy_run
              (strategy_id, strategy_version, session_date, status, provider, universe_scope,
               universe_count, universe_hash, data_as_of, regime_read_seq, canonical_inputs,
               input_hash, idempotency_key, evaluation_count, covered_count, passed_count,
               partial_count, failed_count, not_evaluated_count, skipped_count, error_count,
               coverage_pct, app_version, started_at, completed_at)
            values ('paper-fixture', '1.0.0', :day, 'COMPLETED', :provider, 'ALL_EQ',
              1, :hash, :day, 0, '{}', :hash, :key, 1, 1, 1, 0, 0, 0, 0, 0, 100, 'fixture',
              :now, :now)
            returning id
            """)
        .param("day", DAY)
        .param("provider", provider)
        .param("hash", hash.substring(0, 64).toLowerCase())
        .param(
            "key",
            (unique() + unique() + unique() + unique() + unique() + unique())
                .substring(0, 64)
                .toLowerCase())
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }

  private void evaluation(long run, long instrument) {
    jdbc.sql(
            """
            insert into strategy_evaluation
              (run_id, instrument_id, symbol, evaluation_status, score, explanation, trade_plan)
            values (:run, :instrument, 'SYNEVAL', 'PASSED', 85, 'fixture', '{}'::jsonb)
            """)
        .param("run", run)
        .param("instrument", instrument)
        .update();
  }

  private void authorization(long order, long run, long instrument) {
    jdbc.sql(
            """
            insert into paper_strategy_authorization
              (entry_order_id, run_id, instrument_id, first_session, last_session)
            values (:order, :run, :instrument, '2026-12-15', '2026-12-15')
            """)
        .param("order", order)
        .param("run", run)
        .param("instrument", instrument)
        .update();
  }

  private void position(long account, long instrument, long entryOrder) {
    jdbc.sql(
            """
            insert into paper_position
              (account_id, instrument_id, symbol, quantity, entry_price, entry_date,
               entry_costs, stop_price, sessions_held, strategy_entry_order_id,
               strategy_entry_quantity)
            values (:account, :instrument, 'SYNPOS', 10, 100, '2026-12-15',
               5, 90, 1, :order, 10)
            """)
        .param("account", account)
        .param("instrument", instrument)
        .param("order", entryOrder)
        .update();
  }
}
