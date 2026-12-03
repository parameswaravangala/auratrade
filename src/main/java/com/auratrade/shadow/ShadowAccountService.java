package com.auratrade.shadow;

import com.auratrade.backtest.GateRunService;
import com.auratrade.backtest.GateRunService.ForwardRequest;
import com.auratrade.backtest.GateRunService.ForwardRun;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyRegistry;
import com.auratrade.strategy.StrategyVersion;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Shadow paper accounts (ADR 0074): research-only forward tests. Each night the gate's own pipeline
 * replays the account's frozen setting from its start date to the last completed session, and the
 * new trades and sessions are booked. There are no orders, approvals or cash, so nothing here can
 * reach a real or paper order. Owner decision 2026-12-03: shadow accounts need no per-trade
 * approval; the main paper account keeps it (ADR 0005, 0024).
 */
public class ShadowAccountService {

  private static final Logger log = LoggerFactory.getLogger(ShadowAccountService.class);

  private final ShadowRepository repo;
  private final GateRunService gate;
  private final StrategyRegistry registry;
  private final TradingCalendar calendar;
  private final TransactionTemplate tx;
  private final Clock clock;

  public ShadowAccountService(
      ShadowRepository repo,
      GateRunService gate,
      StrategyRegistry registry,
      TradingCalendar calendar,
      TransactionTemplate tx,
      Clock clock) {
    this.repo = repo;
    this.gate = gate;
    this.registry = registry;
    this.calendar = calendar;
    this.tx = tx;
    this.clock = clock;
  }

  public record Create(
      String name,
      String strategyId,
      Map<String, BigDecimal> params,
      int maxHoldSessions,
      String hypothesis) {}

  /**
   * Opens an account that starts on the next trading day, so its first signal comes from data that
   * did not exist when the hypothesis was written. Fails on an unknown strategy, parameters outside
   * the strategy's schema, a holding limit outside it, or a missing hypothesis.
   */
  public ShadowRepository.Account create(Create c) {
    if (c.name() == null || c.name().isBlank()) {
      throw new IllegalArgumentException("name is required");
    }
    if (c.hypothesis() == null || c.hypothesis().isBlank()) {
      throw new IllegalArgumentException(
          "hypothesis is required: write what this test should show");
    }
    Strategy strategy = registry.get(c.strategyId());
    Map<String, BigDecimal> params = c.params() == null ? Map.of() : c.params();
    // Fails closed with every schema violation listed.
    StrategyVersion version = StrategyVersion.of(strategy, strategy.version(), params);
    checkHold(strategy, c.maxHoldSessions());
    LocalDate today = LocalDate.now(clock.withZone(MarketZones.IST));
    LocalDate startedOn = calendar.nextTradingDay(today);
    GateRunService.Portfolio p = GateRunService.portfolio();
    long id =
        repo.insert(
            new ShadowRepository.NewAccount(
                c.name().trim(),
                strategy.id(),
                strategy.version(),
                version.parameters().asMap(),
                c.maxHoldSessions(),
                startedOn,
                p.capital(),
                p.maxPositions(),
                p.riskPerTrade(),
                p.maxPosition(),
                p.slippageBps(),
                c.hypothesis().trim(),
                clock.instant()));
    return repo.account(id).orElseThrow();
  }

  /** The holding limit must be one the strategy's own schema allows, when it declares one. */
  static void checkHold(Strategy strategy, int hold) {
    var spec =
        strategy.parameterSchema().specs().stream()
            .filter(s -> s.name().equals("maxHold"))
            .findFirst();
    if (hold < 1) {
      throw new IllegalArgumentException("maxHoldSessions must be at least 1");
    }
    if (spec.isPresent()) {
      BigDecimal h = BigDecimal.valueOf(hold);
      if (h.compareTo(spec.get().min()) < 0 || h.compareTo(spec.get().max()) > 0) {
        throw new IllegalArgumentException(
            "maxHoldSessions "
                + hold
                + " is outside "
                + strategy.id()
                + "'s range "
                + spec.get().min().toPlainString()
                + " to "
                + spec.get().max().toPlainString());
      }
    }
  }

  public boolean deactivate(long id) {
    return repo.deactivate(id);
  }

  /** One account's night: what was booked and what drifted. */
  public record Result(
      long accountId, String name, int tradesBooked, int daysBooked, int drift, String error) {}

  /**
   * Replays every active account that has started on or before {@code asOf} and books the result.
   * One account's failure does not stop the others; it comes back with {@code error} set.
   */
  public List<Result> runAll(LocalDate asOf) {
    return repo.active().stream()
        .filter(a -> !a.startedOn().isAfter(asOf))
        .map(a -> runOne(a, asOf))
        .toList();
  }

  Result runOne(ShadowRepository.Account a, LocalDate asOf) {
    long started = System.nanoTime();
    try {
      Strategy strategy = registry.get(a.strategyId());
      if (!strategy.version().equals(a.strategyVersion())) {
        // The code changed since the account was opened: its results would no longer test the
        // version the hypothesis was written for. Fail closed.
        throw new IllegalStateException(
            "account runs "
                + a.strategyId()
                + "@"
                + a.strategyVersion()
                + " but the code is now @"
                + strategy.version()
                + "; open a new account for the new version");
      }
      ForwardRun run =
          gate.forward(
              new ForwardRequest(
                  a.strategyId(), a.params(), a.maxHoldSessions(), a.startedOn(), asOf));
      ShadowBooking.Plan plan =
          ShadowBooking.reconcile(
              repo.trades(a.id()), repo.equity(a.id()), run.trades(), run.days());
      long elapsedMs = (System.nanoTime() - started) / 1_000_000;
      tx.executeWithoutResult(s ->
          repo.book(
              a.id(),
              run.to(),
              plan,
              new ShadowRepository.ForwardRunSummary(
                  run.trades().size(),
                  run.openAtEnd(),
                  run.finalEquity(),
                  run.shareFailures(),
                  elapsedMs),
              clock.instant()));
      if (!plan.drift().isEmpty()) {
        log.warn(
            "shadow account {} ({}): {} booked row(s) now replay differently; see shadow_drift",
            a.id(),
            a.name(),
            plan.drift().size());
      }
      return new Result(
          a.id(),
          a.name(),
          plan.newTrades().size(),
          plan.newDays().size(),
          plan.drift().size(),
          null);
    } catch (RuntimeException e) {
      log.warn("shadow account {} ({}) failed: {}", a.id(), a.name(), e.toString());
      return new Result(a.id(), a.name(), 0, 0, 0, e.getMessage());
    }
  }
}
