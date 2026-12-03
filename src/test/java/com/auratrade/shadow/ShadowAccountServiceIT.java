package com.auratrade.shadow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.backtest.GateRunService;
import com.auratrade.backtest.GateRunService.ForwardDay;
import com.auratrade.backtest.GateRunService.ForwardRequest;
import com.auratrade.backtest.GateRunService.ForwardRun;
import com.auratrade.backtest.GateRunService.ForwardTrade;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.strategy.InvalidParametersException;
import com.auratrade.strategy.StrategyRegistry;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Shadow accounts on the real schema, with the forward replay replaced by a scripted one. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ShadowAccountServiceIT extends PostgresIntegrationTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 3); // a Thursday
  private static final LocalDate FRIDAY = LocalDate.of(2026, 12, 4);

  @Autowired ShadowRepository repo;
  @Autowired StrategyRegistry registry;
  @Autowired TradingCalendar calendar;
  @Autowired PlatformTransactionManager transactions;
  @Autowired JdbcClient jdbc;

  /** Returns whatever the test scripts, and records what it was asked. */
  static final class ScriptedGate extends GateRunService {
    final List<ForwardRequest> requests = new ArrayList<>();
    List<ForwardTrade> trades = List.of();
    List<ForwardDay> days = List.of();

    ScriptedGate() {
      super(null, null, null, null, null);
    }

    @Override
    public ForwardRun forward(ForwardRequest r) {
      requests.add(r);
      return new ForwardRun("x@1", r.from(), r.to(), 0, trades, days, 1, new BigDecimal("1001000"));
    }
  }

  private final ScriptedGate gate = new ScriptedGate();

  private ShadowAccountService service() {
    Instant now = TODAY.atTime(LocalTime.of(10, 0)).atZone(MarketZones.IST).toInstant();
    return new ShadowAccountService(
        repo,
        gate,
        registry,
        calendar,
        new TransactionTemplate(transactions),
        Clock.fixed(now, ZoneOffset.UTC));
  }

  private ShadowRepository.Account create(String name) {
    return service()
        .create(
            new ShadowAccountService.Create(
                name,
                "relative-strength-v2",
                Map.of("stopAtrMultiple", new BigDecimal("3"), "regimeFilter", BigDecimal.ONE),
                120,
                "v2's selection keeps beating Nifty on sessions the gate never saw"));
  }

  private static ForwardTrade trade(String symbol, String net) {
    return new ForwardTrade(
        symbol,
        FRIDAY,
        LocalDate.of(2026, 12, 7),
        new BigDecimal("101.123456"),
        50,
        LocalDate.of(2026, 12, 9),
        "STOP",
        2,
        new BigDecimal(net));
  }

  @Test
  void anAccountStartsOnTheNextTradingDayWithItsFullValidatedParameters() {
    var a = create("rs-v2-start");
    assertThat(a.startedOn()).isEqualTo(FRIDAY);
    assertThat(a.strategyVersion()).isEqualTo("2.0.0");
    assertThat(a.params())
        .containsEntry("stopAtrMultiple", new BigDecimal("3"))
        .containsEntry("regimeFilter", BigDecimal.ONE)
        .containsKey("maxStopDistance"); // defaults filled in and frozen
    assertThat(a.maxPositions()).isEqualTo(5);
    assertThat(a.active()).isTrue();
  }

  @Test
  void creationFailsClosed() {
    var s = service();
    assertThatThrownBy(() ->
            s.create(
                new ShadowAccountService.Create(
                    "bad-hold", "relative-strength-v2", Map.of(), 121, "h")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("121");
    assertThatThrownBy(() ->
            s.create(
                new ShadowAccountService.Create(
                    "bad-param",
                    "relative-strength-v2",
                    Map.of("stopAtrMultiple", new BigDecimal("9")),
                    60,
                    "h")))
        .isInstanceOf(InvalidParametersException.class);
    assertThatThrownBy(() ->
            s.create(
                new ShadowAccountService.Create(
                    "no-hypothesis", "relative-strength-v2", Map.of(), 60, " ")))
        .hasMessageContaining("hypothesis");
    assertThatThrownBy(() ->
            s.create(new ShadowAccountService.Create("unknown", "no-such", Map.of(), 60, "h")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theDatabaseRejectsAnAccountThatStartsOnOrBeforeItsCreationDay() {
    assertThatThrownBy(() ->
            jdbc.sql(
                    """
                    insert into shadow_account (name, strategy_id, strategy_version, params,
                        max_hold_sessions, started_on, initial_capital, max_positions,
                        risk_per_trade, max_position, slippage_bps, hypothesis, active,
                        created_at)
                    values ('backdated', 'relative-strength', '1.1.0', '{}', 20, :started,
                        1000000, 5, 0.0075, 0.2, 5, 'h', true, :at)
                    """)
                .param("started", TODAY)
                .param(
                    "at",
                    Timestamp.from(
                        TODAY.atTime(LocalTime.NOON).atZone(MarketZones.IST).toInstant()))
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void nightsBookNewRowsOnceAndReportDriftWithoutRewriting() {
    var a = create("rs-v2-booking");
    var s = service();
    LocalDate d = LocalDate.of(2026, 12, 9);
    gate.trades = List.of(trade("AAA", "-1500.25"));
    gate.days = List.of(new ForwardDay(FRIDAY, new BigDecimal("1000000"), 0));

    var first = s.runOne(a, d);
    assertThat(first.error()).isNull();
    assertThat(first.tradesBooked()).isEqualTo(1);
    assertThat(first.daysBooked()).isEqualTo(1);
    assertThat(gate.requests.getLast().from()).isEqualTo(FRIDAY);
    assertThat(gate.requests.getLast().maxHold()).isEqualTo(120);

    var second = s.runOne(a, d);
    assertThat(second.tradesBooked()).isZero();
    assertThat(second.drift()).isZero();

    gate.trades = List.of(trade("AAA", "-900"));
    var third = s.runOne(a, d);
    assertThat(third.drift()).isEqualTo(1);
    assertThat(repo.trades(a.id()))
        .singleElement()
        .satisfies(t -> assertThat(t.netPnl()).isEqualByComparingTo("-1500.25"));
    assertThat(repo.drift(a.id()))
        .singleElement()
        .satisfies(x -> assertThat(x.kind()).isEqualTo("TRADE_CHANGED"));
    assertThat(repo.runs(a.id(), 10)).hasSize(3);
  }

  @Test
  void anAccountWhoseStrategyVersionChangedFailsClosed() {
    var a = create("rs-v2-version");
    jdbc.sql("update shadow_account set strategy_version = '1.9.9' where id = :id")
        .param("id", a.id())
        .update();
    var stale = repo.account(a.id()).orElseThrow();
    var r = service().runOne(stale, LocalDate.of(2026, 12, 9));
    assertThat(r.error()).contains("open a new account");
    assertThat(repo.runs(a.id(), 10)).isEmpty();
  }

  @Test
  void runAllSkipsAccountsThatHaveNotStarted() {
    var a = create("rs-v2-not-started");
    var results = service().runAll(TODAY);
    assertThat(results).extracting(ShadowAccountService.Result::accountId).doesNotContain(a.id());
  }
}
