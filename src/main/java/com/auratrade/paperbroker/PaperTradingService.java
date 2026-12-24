package com.auratrade.paperbroker;

import com.auratrade.backtest.CostModel;
import com.auratrade.backtest.SignalFeatures;
import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.Order;
import com.auratrade.paperbroker.PaperRepository.Position;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.security.CurrentUser;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.screener.Screen;
import com.auratrade.screener.ScreenerService;
import com.auratrade.strategy.PlanExecutor;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Paper trading with human approval (ADR 0024, ADR 0005). Code proposes; a person decides; nothing
 * executes without an approval made before the next session's open. Money is BigDecimal.
 *
 * <p>Processing session D for an account, in one transaction: (1) PROPOSED orders for D expire; (2)
 * APPROVED orders for D fill at D's open plus or minus slippage with published costs, sells first,
 * or become UNFILLED with a reason; (3) held positions (except those entered today) count a
 * session; a low at or below the stop, or reaching the holding limit, proposes a SELL for the next
 * session; (4) if the regime allows, the account's screen runs as of D and BUYs are proposed for
 * free slots, sized like the backtest; (5) equity is recorded at D's close.
 *
 * <p>Unlike the backtest there is no intraday stop order: a breach is seen at the close and the
 * exit is proposed for the next open, which is usually a worse price.
 */
public class PaperTradingService {

  private static final Logger log = LoggerFactory.getLogger(PaperTradingService.class);
  private static final int ATR_PERIOD = 14;
  private static final int REGIME_AVERAGE = 200;
  private static final int HISTORY = 260;
  private static final String EXCHANGE = "NSE";

  /** What processing one session did, for logs and the job detail. */
  public record SessionResult(
      long accountId,
      LocalDate session,
      int expired,
      int filled,
      int unfilled,
      int exitsProposed,
      int entriesProposed,
      int reviewsOpened,
      BigDecimal equity,
      String note) {}

  private final PaperRepository repo;
  private final CandleSeriesReader reader;
  private final MarketDataProvider provider;
  private final ScreenerService screener;
  private final TradingCalendar calendar;
  private final TransactionTemplate tx;
  private final JdbcClient jdbc;
  private final Clock clock;
  private final CostModel costs;

  private final AuditLog audit;
  private final RadarEntries radar;
  private final PaperPlanSelection plans;
  private final PaperScopeGuard scopeGuard;
  private final PaperTestMarkers markers;

  PaperTradingService(
      PaperRepository repo,
      CandleSeriesReader reader,
      MarketDataProvider provider,
      ScreenerService screener,
      TradingCalendar calendar,
      TransactionTemplate tx,
      JdbcClient jdbc,
      Clock clock,
      CostModel costs,
      AuditLog audit) {
    this(
        repo,
        reader,
        provider,
        screener,
        calendar,
        tx,
        jdbc,
        clock,
        costs,
        audit,
        RadarEntries.NONE,
        new PaperScopeGuard(PaperTestScope.OFF));
  }

  PaperTradingService(
      PaperRepository repo,
      CandleSeriesReader reader,
      MarketDataProvider provider,
      ScreenerService screener,
      TradingCalendar calendar,
      TransactionTemplate tx,
      JdbcClient jdbc,
      Clock clock,
      CostModel costs,
      AuditLog audit,
      RadarEntries radar) {
    this(
        repo,
        reader,
        provider,
        screener,
        calendar,
        tx,
        jdbc,
        clock,
        costs,
        audit,
        radar,
        new PaperScopeGuard(PaperTestScope.OFF));
  }

  PaperTradingService(
      PaperRepository repo,
      CandleSeriesReader reader,
      MarketDataProvider provider,
      ScreenerService screener,
      TradingCalendar calendar,
      TransactionTemplate tx,
      JdbcClient jdbc,
      Clock clock,
      CostModel costs,
      AuditLog audit,
      RadarEntries radar,
      PaperScopeGuard scopeGuard) {
    this.scopeGuard = scopeGuard;
    this.radar = radar;
    this.plans =
        new PaperPlanSelection(jdbc, tools.jackson.databind.json.JsonMapper.builder().build());
    this.audit = audit;
    this.repo = repo;
    this.reader = reader;
    this.provider = provider;
    this.screener = screener;
    this.calendar = calendar;
    this.tx = tx;
    this.jdbc = jdbc;
    this.clock = clock;
    this.costs = costs;
    this.markers = new PaperTestMarkers(repo, scopeGuard, tx, audit, clock);
  }

  // ---- accounts

  /**
   * Opens an account. The go-live criteria must be written now, before the run starts (ADR 0005).
   */
  public Account open(Account a) {
    // OM-27: no new account is opened while the paper-test scope is on, at any boundary.
    if (scopeGuard.scoped()) {
      throw new PaperScopeGuard.PaperScopeRefusedException(
          "opening accounts is not allowed while the paper-test scope is on (OM-27)");
    }
    if (a.goLiveCriteria() == null || a.goLiveCriteria().isBlank()) {
      throw new IllegalArgumentException(
          "write the criteria for ever going live before the paper run starts (ADR 0005)");
    }
    if (!RadarEntries.isRadar(a.screen())
        && screener.definitions().stream().noneMatch(s -> s.name().equals(a.screen()))) {
      throw new IllegalArgumentException("unknown screen '" + a.screen() + "'");
    }
    long id = repo.insertAccount(a, clock.instant());
    audit.record(
        CurrentUser.get().map(u -> u.getUsername()).orElse("system"),
        "ACCOUNT_OPENED",
        "PAPER_ACCOUNT",
        id,
        id,
        AuditLog.details("name", a.name(), "screen", a.screen(), "capital", a.initialCapital()));
    return repo.account(id).orElseThrow();
  }

  // ---- decisions

  /**
   * Approves or rejects a PROPOSED order. Allowed only before 09:15 IST on the order's fill date.
   *
   * @throws IllegalStateException if the window has closed or the order is not PROPOSED
   */
  public Order decide(long orderId, boolean approve, String by, String note) {
    return decide(orderId, approve, by, note, null, null);
  }

  /**
   * As {@link #decide(long, boolean, String, String)}, approving with edits recorded next to the
   * proposal.
   *
   * @param quantity a BUY may be approved for 1 up to the proposed quantity, never more, so the
   *     risk sizing is an upper bound; a SELL always closes the whole position; null keeps it
   * @param limitPrice the worst acceptable fill: at most this for a BUY, at least this for a SELL;
   *     a session limit requires a qualifying live trade after slippage; null for an opening fill
   */
  public Order decide(
      long orderId, boolean approve, String by, String note, Long quantity, BigDecimal limitPrice) {
    return decide(orderId, approve, by, note, quantity, limitPrice, null);
  }

  public Order decide(
      long orderId,
      boolean approve,
      String by,
      String note,
      Long quantity,
      BigDecimal limitPrice,
      Long strategyRunId) {
    if (strategyRunId != null && (!approve || limitPrice != null || AUTONOMOUS.equals(by))) {
      throw new IllegalArgumentException(
          "select a strategy plan only for an explicit approval without a separate limit");
    }
    Order o =
        repo.order(orderId).orElseThrow(() -> new IllegalArgumentException("no order " + orderId));
    Instant now = clock.instant();
    scopeCheck(o.accountId(), null, now);
    scopeGuard.checkDecision(o.accountId(), by, now);
    boolean approvingLiveLimit =
        approve
            && limitPrice != null
            && o.fillDate().equals(now.atZone(MarketZones.IST).toLocalDate())
            && calendar.isWithinSession(now)
            && !calendar.isSpecialSession(o.fillDate());
    if (!now.isBefore(o.decideBy()) && !approvingLiveLimit) {
      throw new IllegalStateException(
          "decision window closed at " + o.fillDate() + " 09:15 IST; the order will expire");
    }
    if (by == null || by.isBlank()) {
      throw new IllegalArgumentException("say who decided");
    }
    if (!approve && (quantity != null || limitPrice != null)) {
      throw new IllegalArgumentException("a rejection takes no quantity or limit price");
    }
    if (quantity != null) {
      if (!o.side().equals("BUY")) {
        throw new IllegalArgumentException("a SELL closes the whole position; quantity is fixed");
      }
      if (quantity < 1 || quantity > o.quantity()) {
        throw new IllegalArgumentException(
            "quantity must be 1 to " + o.quantity() + " (the proposed, risk-sized quantity)");
      }
    }
    if (limitPrice != null && limitPrice.signum() <= 0) {
      throw new IllegalArgumentException("limit price must be positive");
    }
    return tx.execute(status -> {
      boolean automatic = approve && AUTONOMOUS.equals(by);
      // The master fence precedes the account row lock, as it does in setAccount(true).
      boolean masterEnabled = !automatic || AutonomySwitches.lockMasterForDecision(jdbc);
      String accountStatus = repo.lockStatus(o.accountId()).orElse("CLOSED");
      // OM-27: re-check under the account lock, so a revocation that committed first refuses this.
      markers.requireLocked(o.accountId(), o.fillDate());
      scopeGuard.checkDecision(o.accountId(), by, clock.instant());
      if (accountStatus.equals("CLOSED")) {
        throw new IllegalStateException("the account is closed; its orders are read-only");
      }
      if (approve && o.side().equals("BUY") && !accountStatus.equals("ACTIVE")) {
        throw new IllegalStateException(
            "the account is " + accountStatus + "; it takes no new positions");
      }
      if (approve && o.side().equals("BUY") && holdsHistoricalExposure(o.accountId())) {
        throw new IllegalStateException(EXPOSURE_BLOCK);
      }
      if (approve && !mappedForScope(o.accountId(), o.instrumentId())) {
        throw new IllegalStateException(MAPPING_BLOCK);
      }
      if (automatic
          && (!automaticAllowed(o.accountId(), accountStatus, masterEnabled)
              || ("BUY".equals(o.side())
                  && !AccountExecutionPolicy.legacyEntries(jdbc, o.accountId())))) {
        throw new IllegalStateException(
            "automatic approval is disabled by account policy or switches");
      }
      var selection = strategyRunId == null ? null : requireSelectablePlan(o, strategyRunId, now);
      Long approvedQuantity = quantity;
      if (selection != null) {
        long max = PaperPlanSelection.maxShares(o, selection.plan());
        if (max < 1 || (quantity != null && quantity > max)) {
          throw new IllegalArgumentException(
              "the authorized plan exceeds the proposed size or risk");
        }
        approvedQuantity = quantity == null ? max : quantity;
      }
      if (!repo.decide(
          orderId,
          "PROPOSED",
          approve ? "APPROVED" : "REJECTED",
          now,
          by,
          note,
          approvedQuantity,
          limitPrice)) {
        throw new IllegalStateException(
            "order " + orderId + " is " + o.status() + ", not PROPOSED");
      }
      if (approve && limitPrice != null) {
        repo.armSessionLimit(orderId);
      }
      if (selection != null) {
        plans.bind(
            orderId, selection, o.fillDate(), lastEntrySession(o.fillDate(), selection.plan()));
      }
      audit.record(
          by,
          approve ? "ORDER_APPROVED" : "ORDER_REJECTED",
          "PAPER_ORDER",
          orderId,
          o.accountId(),
          AuditLog.details(
              "symbol",
              o.symbol(),
              "side",
              o.side(),
              "proposedQuantity",
              o.quantity(),
              "approvedQuantity",
              approvedQuantity,
              "limitPrice",
              limitPrice,
              "strategyRunId",
              strategyRunId,
              "strategy",
              selection == null ? null : selection.strategyId(),
              "strategyVersion",
              selection == null ? null : selection.strategyVersion(),
              "entryRule",
              selection == null ? null : selection.plan().entry().type().name(),
              "conditionPrice",
              selection == null ? null : selection.plan().entry().trigger(),
              "entryCap",
              selection == null ? null : selection.plan().entry().maxPrice(),
              "plannedStop",
              selection == null ? null : selection.plan().stop(),
              "fillDate",
              o.fillDate().toString(),
              "note",
              note));
      return repo.order(orderId).orElseThrow();
    });
  }

  public record PlanChoice(
      long runId,
      String strategy,
      String version,
      String entryRule,
      BigDecimal entry,
      BigDecimal entryCap,
      BigDecimal stop,
      List<BigDecimal> targets,
      BigDecimal invalidation,
      int holdSessions,
      LocalDate lastEntrySession,
      long maxShares) {}

  /** Plans from the order's own signal session and provider, with authorization size limits. */
  public List<PlanChoice> strategyChoices(long orderId) {
    Order order = repo.order(orderId).orElseThrow();
    Instant now = clock.instant();
    if (!"PROPOSED".equals(order.status())
        || !"BUY".equals(order.side())
        || !now.isBefore(order.decideBy())
        || !calendar.covers(order.fillDate().getYear())
        || !calendar.isTradingDay(order.fillDate())
        || calendar.isSpecialSession(order.fillDate())) {
      return List.of();
    }
    var out = new ArrayList<PlanChoice>();
    for (long run :
        plans.recentRuns(order.instrumentId(), order.signalDate(), provider.name(), now)) {
      try {
        var selection = requireSelectablePlan(order, run, now);
        TradePlan plan = selection.plan();
        long max = PaperPlanSelection.maxShares(order, plan);
        if (max > 0) {
          out.add(
              new PlanChoice(
                  run,
                  selection.strategyId(),
                  selection.strategyVersion(),
                  plan.entry().type().name(),
                  plan.entry().trigger(),
                  plan.entry().maxPrice(),
                  plan.stop(),
                  plan.targets().stream().map(plan::targetPrice).toList(),
                  plan.invalidation() instanceof TradePlan.Invalidation.CloseBelow close
                      ? close.level()
                      : null,
                  plan.maxHoldSessions(),
                  lastEntrySession(order.fillDate(), plan),
                  max));
        }
      } catch (IllegalArgumentException | CalendarNotCoveredException unsupported) {
        // An invalid or uncovered plan is unavailable for authorization.
      }
    }
    return List.copyOf(out);
  }

  private PaperPlanSelection.Selected requireSelectablePlan(Order order, long runId, Instant now) {
    if (!"BUY".equals(order.side())
        || !calendar.covers(order.fillDate().getYear())
        || !calendar.isTradingDay(order.fillDate())
        || calendar.isSpecialSession(order.fillDate())) {
      throw new IllegalArgumentException(
          "strategy authorization requires a regular-session paper entry");
    }
    return plans
        .lookup(runId, order.instrumentId())
        .filter(p -> p.provider().equals(provider.name()))
        .filter(p -> p.signalDate().equals(order.signalDate()))
        .filter(p -> !p.completedAt().isAfter(now))
        .filter(p -> calendar.nextTradingDay(p.signalDate()).equals(order.fillDate()))
        .orElseThrow(() ->
            new IllegalArgumentException("no matching completed swing evaluation for this order"));
  }

  private LocalDate lastEntrySession(LocalDate first, TradePlan plan) {
    if (plan.entry().type() == TradePlan.EntryType.NEXT_OPEN) {
      return first;
    }
    int sessions = plan.entry().validSessions();
    if (sessions > 252) {
      throw new IllegalArgumentException("strategy entry approval exceeds one year");
    }
    LocalDate last = first;
    for (int i = 1; i < sessions; i++) {
      last = calendar.nextTradingDay(last);
    }
    return last;
  }

  // ---- manual buys (ADR 0081)

  /** Reason recorded on an order the owner placed by hand, not proposed by the strategy. */
  public static final String MANUAL = "MANUAL";

  /**
   * What a manual paper BUY of {@code symbol} would be, sized by the account's own rules: risk per
   * trade against an ATR stop, the position cap and the cash not already committed to approved
   * buys. {@code blockers} stop the order; {@code warnings} (for example the regime filter) do not.
   * Prices are the signal-session close; the order fills at the next open.
   */
  public record ManualBuyPreview(
      long accountId,
      String accountName,
      String symbol,
      LocalDate signalDate,
      LocalDate fillDate,
      Instant decideBy,
      BigDecimal referencePrice,
      BigDecimal atr,
      BigDecimal atrMultiple,
      BigDecimal stopPrice,
      long suggestedQuantity,
      long byRisk,
      long byPositionCap,
      long byCash,
      BigDecimal equity,
      BigDecimal cashAvailable,
      int freeSlots,
      BigDecimal estimatedValue,
      BigDecimal riskAmount,
      List<String> blockers,
      List<String> warnings) {

    public boolean allowed() {
      return blockers.isEmpty();
    }
  }

  public ManualBuyPreview previewManualBuy(long accountId, String symbol) {
    Account a =
        repo.account(accountId)
            .orElseThrow(() -> new IllegalArgumentException("no paper account " + accountId));
    String sym = symbol == null ? "" : symbol.strip().toUpperCase(java.util.Locale.ROOT);
    List<String> blockers = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    String source = provider.name();
    LocalDate d = latestCandleDate();
    LocalDate fill = manualFillDate();
    if (!a.acceptsEntries()) {
      blockers.add("account " + a.name() + " is " + a.status() + "; it takes no new positions");
    }
    if (a.startedOn().isAfter(fill)) {
      blockers.add("account starts on " + a.startedOn() + ", after the fill date " + fill);
    }
    if (holdsHistoricalExposure(accountId)) {
      blockers.add(EXPOSURE_BLOCK);
    }
    Optional<Long> id = activeShareId(sym);
    if (id.isEmpty()) {
      blockers.add(sym + " is not an active share in " + screener.series());
    }
    Series s = id.map(i -> load(source, d, Set.of(i)).get(i)).orElse(null);
    Candle bar = barOn(s, d);
    Optional<BigDecimal> atr = atr(s);
    if (id.isPresent() && bar == null) {
      blockers.add("no daily bar for " + sym + " on " + d + " (the latest stored session)");
    } else if (id.isPresent() && atr.isEmpty()) {
      blockers.add("not enough history for a " + ATR_PERIOD + "-session ATR stop");
    }

    Map<Long, Position> held = new HashMap<>();
    repo.positions(accountId).forEach(p -> held.put(p.instrumentId(), p));
    List<Order> approvedBuys =
        repo.orders(accountId, "APPROVED", 200).stream()
            .filter(o -> o.side().equals("BUY"))
            .toList();
    if (id.isPresent() && held.containsKey(id.get())) {
      blockers.add(sym + " is already held in " + a.name());
    }
    if (id.isPresent() && repo.hasOpenOrder(accountId, id.get(), fill)) {
      blockers.add(sym + " already has an open order for " + fill);
    }
    int freeSlots = a.maxPositions() - held.size() - approvedBuys.size();
    if (freeSlots <= 0) {
      blockers.add(
          "no free slot: "
              + held.size()
              + " held and "
              + approvedBuys.size()
              + " approved buys of "
              + a.maxPositions());
    }
    BigDecimal committed =
        approvedBuys.stream()
            .map(o ->
                (o.limitPrice() != null ? o.limitPrice() : nz(o.referencePrice()))
                    .multiply(BigDecimal.valueOf(o.quantityToTrade())))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal cashAvailable = a.cash().subtract(committed).setScale(2, RoundingMode.HALF_UP);
    List<PaperRepository.EquityPoint> curve = repo.equity(accountId);
    BigDecimal equity = curve.isEmpty() ? a.cash() : curve.getLast().equity();
    if (calendar.previousTradingDay(fill).isAfter(d)) {
      warnings.add(
          "prices are from "
              + d
              + "; the session before the fill ("
              + calendar.previousTradingDay(fill)
              + ") is not loaded yet");
    }
    if (a.regimeFilter() && !regimeAllows(source, d)) {
      warnings.add(
          "regime filter: Nifty 50 is not above its 200-session average; the strategy would not"
              + " enter now");
    }

    BigDecimal ref = bar == null ? null : bar.close();
    BigDecimal stop = null;
    long byRisk = 0, byCap = 0, byCash = 0, qty = 0;
    if (ref != null && atr.isPresent()) {
      stop = ref.subtract(atr.get().multiply(a.atrMultiple())).setScale(4, RoundingMode.HALF_UP);
      BigDecimal risk = ref.subtract(stop);
      if (stop.signum() <= 0 || risk.signum() <= 0) {
        blockers.add("the ATR stop would be at or below zero");
      } else {
        byRisk = equity.multiply(a.riskPerTrade()).divide(risk, 0, RoundingMode.FLOOR).longValue();
        byCap = equity.multiply(a.maxPosition()).divide(ref, 0, RoundingMode.FLOOR).longValue();
        // The same 1% margin the fill keeps for slippage and costs.
        byCash =
            cashAvailable.signum() <= 0
                ? 0
                : cashAvailable
                    .divide(ref.multiply(new BigDecimal("1.01")), 0, RoundingMode.FLOOR)
                    .longValue();
        qty = Math.max(0, Math.min(byRisk, Math.min(byCap, byCash)));
        if (qty < 1) {
          blockers.add(byCash < 1 ? "not enough uncommitted cash" : "sizes to less than 1 share");
        }
      }
    }
    if (clock.instant().isAfter(PaperRepository.decideBy(fill))) {
      blockers.add("the decision window for " + fill + " has closed");
    }
    return new ManualBuyPreview(
        a.id(),
        a.name(),
        sym,
        d,
        fill,
        PaperRepository.decideBy(fill),
        ref,
        atr.map(x -> x.setScale(4, RoundingMode.HALF_UP)).orElse(null),
        a.atrMultiple(),
        stop,
        qty,
        byRisk,
        byCap,
        byCash,
        equity.setScale(2, RoundingMode.HALF_UP),
        cashAvailable,
        Math.max(0, freeSlots),
        ref == null
            ? null
            : ref.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP),
        ref == null || stop == null
            ? null
            : ref.subtract(stop)
                .multiply(BigDecimal.valueOf(qty))
                .setScale(2, RoundingMode.HALF_UP),
        List.copyOf(blockers),
        List.copyOf(warnings));
  }

  /**
   * Places a manual paper BUY (ADR 0081): an order with reason MANUAL, already approved by {@code
   * by}, filling at the next open like any approved entry, with the ATR stop of the preview. The
   * quantity may be at most the suggested one; a limit price is optional. Paper only: nothing is
   * sent to a broker.
   */
  public Order placeManualBuy(
      long accountId, String symbol, long quantity, BigDecimal limitPrice, String by, String note) {
    if (by == null || by.isBlank()) {
      throw new IllegalArgumentException("say who decided");
    }
    return tx.execute(status -> {
      ManualBuyPreview p = previewManualBuy(accountId, symbol);
      if (!p.allowed()) {
        throw new IllegalStateException(String.join("; ", p.blockers()));
      }
      if (quantity < 1 || quantity > p.suggestedQuantity()) {
        throw new IllegalArgumentException(
            "quantity must be 1 to " + p.suggestedQuantity() + " (the account's sizing rules)");
      }
      long instrumentId = activeShareId(p.symbol()).orElseThrow();
      if (!mappedForScope(accountId, instrumentId)) {
        throw new IllegalStateException(MAPPING_BLOCK);
      }
      long id =
          repo.insertOrder(
              accountId,
              instrumentId,
              p.symbol(),
              "BUY",
              p.suggestedQuantity(),
              MANUAL,
              p.signalDate(),
              p.fillDate(),
              p.stopPrice(),
              null,
              "manual buy by "
                  + by.strip()
                  + "; stop "
                  + p.stopPrice().toPlainString()
                  + " ("
                  + p.atrMultiple().toPlainString()
                  + " x ATR)"
                  + (p.warnings().isEmpty()
                      ? ""
                      : "; acknowledged: " + String.join("; ", p.warnings())),
              p.referencePrice(),
              clock.instant());
      return decide(
          id,
          true,
          by.strip(),
          note,
          quantity == p.suggestedQuantity() ? null : quantity,
          limitPrice);
    });
  }

  // ---- proposals from an outside recommender (the Omega link)

  /** Order reasons of proposals that came from an outside recommendation. */
  public static final String EXTERNAL_ENTRY = "EXTERNAL";

  public static final String EXTERNAL_EXIT = "EXTERNAL_EXIT";

  /** The PROPOSED order, or the reasons why the account does not take it. */
  public record ExternalProposal(Long orderId, List<String> blockers) {}

  /**
   * Proposes a BUY that someone else recommended. The account's own rules size it and may refuse
   * it; the recommended weight can only make it smaller. Anything that is only a warning for a
   * person buying by hand (stale prices, the regime filter) refuses it here. The order is PROPOSED:
   * a person approves it before the open, like every other entry.
   */
  public ExternalProposal proposeExternalEntry(
      long accountId, String symbol, BigDecimal maxWeight, String detail) {
    return tx.execute(status -> {
      repo.lockStatus(accountId).orElseThrow();
      markers.requireLocked(accountId, null);
      ManualBuyPreview p = previewManualBuy(accountId, symbol);
      List<String> blockers = new ArrayList<>(p.blockers());
      blockers.addAll(p.warnings());
      long proposed =
          repo.orders(accountId, "PROPOSED", 200).stream()
              .filter(o -> o.side().equals("BUY"))
              .count();
      if (blockers.isEmpty() && p.freeSlots() - proposed <= 0) {
        blockers.add("no free slot after the proposals already waiting for a decision");
      }
      long quantity = 0;
      if (blockers.isEmpty()) {
        long byWeight =
            p.equity()
                .multiply(maxWeight)
                .divide(p.referencePrice(), 0, RoundingMode.FLOOR)
                .longValue();
        quantity = Math.min(p.suggestedQuantity(), byWeight);
        if (quantity < 1) {
          blockers.add("the recommended weight sizes to less than 1 share");
        } else if (!mappedForScope(accountId, activeShareId(p.symbol()).orElseThrow())) {
          blockers.add(MAPPING_BLOCK);
        }
      }
      if (!blockers.isEmpty()) {
        return new ExternalProposal(null, List.copyOf(blockers));
      }
      long id =
          repo.insertOrder(
              accountId,
              activeShareId(p.symbol()).orElseThrow(),
              p.symbol(),
              "BUY",
              quantity,
              EXTERNAL_ENTRY,
              p.signalDate(),
              p.fillDate(),
              p.stopPrice(),
              null,
              detail,
              p.referencePrice(),
              clock.instant());
      return new ExternalProposal(id, List.of());
    });
  }

  /**
   * Proposes the sale of a holding. Returns the sale already waiting for the same open if there is
   * one, for example the account's own stop. Empty when nothing is held.
   */
  public Optional<Long> proposeExternalExit(long accountId, long instrumentId, String detail) {
    return tx.execute(status -> {
      repo.lockStatus(accountId).orElseThrow();
      markers.requireLocked(accountId, null);
      Position held =
          repo.positions(accountId).stream()
              .filter(p -> p.instrumentId() == instrumentId)
              .findFirst()
              .orElse(null);
      if (held == null) {
        return Optional.empty();
      }
      LocalDate fill = manualFillDate();
      for (String open : List.of("PROPOSED", "APPROVED")) {
        for (Order o : repo.orders(accountId, open, 200)) {
          if (o.instrumentId() == instrumentId
              && o.side().equals("SELL")
              && !o.fillDate().isBefore(fill)) {
            return Optional.of(o.id());
          }
        }
      }
      return Optional.of(
          repo.insertOrder(
              accountId,
              instrumentId,
              held.symbol(),
              "SELL",
              held.quantity(),
              EXTERNAL_EXIT,
              latestCandleDate(),
              fill,
              null,
              null,
              detail,
              null,
              clock.instant()));
    });
  }

  /**
   * Withdraws an order that has not filled. This only ever reduces risk, so no scope refuses it.
   * False when the order has already filled or ended.
   */
  public boolean withdrawExternal(long orderId, String note) {
    return Boolean.TRUE.equals(
        tx.execute(status -> {
          Order seen = repo.order(orderId).orElse(null);
          if (seen == null) {
            return false;
          }
          repo.lockStatus(seen.accountId()).orElseThrow();
          Order o = repo.order(orderId).orElseThrow();
          boolean open = o.status().equals("PROPOSED") || o.status().equals("APPROVED");
          if (!open || !(EXTERNAL_ENTRY.equals(o.reason()) || EXTERNAL_EXIT.equals(o.reason()))) {
            return false;
          }
          repo.markUnfilled(orderId, note);
          audit.record(
              "omega-link",
              "ORDER_WITHDRAWN",
              "PAPER_ORDER",
              orderId,
              o.accountId(),
              AuditLog.details("symbol", o.symbol(), "was", o.status(), "note", note));
          return true;
        }));
  }

  /** Today if it is a trading day and the open has not passed, else the next trading day (IST). */
  LocalDate manualFillDate() {
    var now = clock.instant().atZone(com.auratrade.platform.time.MarketZones.IST);
    LocalDate today = now.toLocalDate();
    return calendar.isTradingDay(today)
            && now.toLocalTime().isBefore(PaperRepository.DECISION_DEADLINE)
        ? today
        : calendar.nextTradingDay(today);
  }

  private static BigDecimal nz(BigDecimal v) {
    return v == null ? BigDecimal.ZERO : v;
  }

  /** The outcome of one order in a bulk decision: the updated order, or why it was refused. */
  public record Outcome(long orderId, boolean ok, Order order, String error) {}

  /** Decides several orders the same way, each on its own: one refusal does not stop the others. */
  public List<Outcome> decideAll(List<Long> orderIds, boolean approve, String by, String note) {
    if (orderIds == null || orderIds.isEmpty()) {
      throw new IllegalArgumentException("no orders given");
    }
    List<Outcome> out = new ArrayList<>();
    for (Long id : new java.util.LinkedHashSet<>(orderIds)) {
      try {
        out.add(new Outcome(id, true, decide(id, approve, by, note), null));
      } catch (IllegalArgumentException | IllegalStateException e) {
        out.add(new Outcome(id, false, null, e.getMessage()));
      }
    }
    return out;
  }

  /** Who is recorded as deciding an order an autonomous account approved itself (ADR 0076). */
  public static final String AUTONOMOUS = "autonomous";

  /** Why new buys stop while an account holds exposure outside the live master (OM-27). */
  static final String EXPOSURE_BLOCK =
      "account holds open exposure outside the live master; no new buys until resolved";

  /**
   * Approves every PROPOSED order of an account that is autonomous (ADR 0076), within the same
   * decision window as a person: an order whose window has closed is left to expire. The caller may
   * check the switches early; each decision also rechecks them transactionally.
   *
   * @return how many orders were approved
   */
  public int autoApprove(long accountId) {
    // OM-27: no autonomous approval runs while the paper-test scope is on, not even as a no-op.
    if (scopeGuard.scoped()) {
      return 0;
    }
    boolean legacy = AccountExecutionPolicy.legacyEntries(jdbc, accountId);
    List<Long> ids =
        repo.orders(accountId, "PROPOSED", 500).stream()
            .filter(o -> legacy || "SELL".equals(o.side()))
            .map(Order::id)
            .toList();
    if (ids.isEmpty()) {
      return 0;
    }
    return (int)
        decideAll(ids, true, AUTONOMOUS, "approved automatically: autonomy switches on").stream()
            .filter(Outcome::ok)
            .count();
  }

  private boolean automaticAllowed(long accountId, String status, boolean masterEnabled) {
    return masterEnabled
        && "ACTIVE".equals(status)
        && AutonomySwitches.accountEnabledForDecision(jdbc, accountId);
  }

  // ---- reviews (possible corporate actions)

  /**
   * Reconciles a possible corporate action, after a person has checked the exchange's records.
   *
   * @param resolution NO_CORPORATE_ACTION: the gap was a real price move; the position's normal
   *     exit rules resume next session. ADJUSTED: a split or bonus; the position becomes {@code
   *     factor} times the shares at entry and stop divided by {@code factor} (for a 1:1 bonus or a
   *     1:2 split, factor 2), so its value and risk are unchanged
   * @throws IllegalArgumentException for bad input, or a factor giving a fractional quantity
   * @throws IllegalStateException if the review is not open or the position is gone
   */
  public PaperRepository.Review resolveReview(
      long reviewId, String resolution, BigDecimal factor, String by, String note) {
    if (by == null || by.isBlank()) {
      throw new IllegalArgumentException("say who reconciled it");
    }
    return tx.execute(status -> {
      var found =
          repo.review(reviewId)
              .orElseThrow(() -> new IllegalArgumentException("no review " + reviewId));
      // OM-27: take the account lock first, then re-check the marker and window under it, then
      // read the review again, so a revocation that committed first is seen.
      repo.lockStatus(found.accountId())
          .orElseThrow(() -> new IllegalArgumentException("no paper account " + found.accountId()));
      markers.requireLocked(found.accountId(), null);
      var r =
          repo.review(reviewId)
              .orElseThrow(() -> new IllegalArgumentException("no review " + reviewId));
      if (!r.status().equals("OPEN")) {
        throw new IllegalStateException("review " + reviewId + " is already resolved");
      }
      switch (resolution == null ? "" : resolution) {
        case "NO_CORPORATE_ACTION" -> {
          if (factor != null) {
            throw new IllegalArgumentException("NO_CORPORATE_ACTION takes no factor");
          }
        }
        case "ADJUSTED" -> {
          if (factor == null || factor.signum() <= 0) {
            throw new IllegalArgumentException("ADJUSTED needs a positive factor");
          }
          Position p =
              repo.positions(r.accountId()).stream()
                  .filter(x -> x.instrumentId() == r.instrumentId())
                  .findFirst()
                  .orElseThrow(() ->
                      new IllegalStateException("no position in " + r.symbol() + " to adjust"));
          BigDecimal qty = factor.multiply(BigDecimal.valueOf(p.quantity()));
          if (qty.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException(
                p.quantity()
                    + " shares x "
                    + factor.toPlainString()
                    + " is not a whole number; fractional entitlements are not modelled");
          }
          repo.adjustPosition(
              r.accountId(),
              r.instrumentId(),
              qty.longValueExact(),
              p.entryPrice().divide(factor, 4, RoundingMode.HALF_UP),
              p.stopPrice().divide(factor, 4, RoundingMode.HALF_UP));
        }
        default ->
            throw new IllegalArgumentException(
                "resolution must be NO_CORPORATE_ACTION or ADJUSTED");
      }
      repo.resolveReview(reviewId, resolution, factor, clock.instant(), by, note);
      audit.record(
          by,
          "REVIEW_RESOLVED",
          "PAPER_REVIEW",
          reviewId,
          r.accountId(),
          AuditLog.details(
              "symbol", r.symbol(), "resolution", resolution, "factor", factor, "note", note));
      return repo.review(reviewId).orElseThrow();
    });
  }

  private record Fill(
      BigDecimal cash, String problem, Long quantity, Long tradeId, BigDecimal netPnl) {
    Fill(BigDecimal cash, String problem) {
      this(cash, problem, null, null, null);
    }
  }

  private Fill bookFill(
      Account a,
      LocalDate d,
      Order o,
      BigDecimal price,
      BigDecimal cash,
      Map<Long, Position> held,
      Map<Long, Integer> holdLimits) {
    return bookFill(a, d, o, price, cash, held, holdLimits, null);
  }

  private Fill bookFill(
      Account a,
      LocalDate d,
      Order o,
      BigDecimal price,
      BigDecimal cash,
      Map<Long, Position> held,
      Map<Long, Integer> holdLimits,
      TradePlan authorizedPlan) {
    long accountId = a.id();
    if (o.side().equals("SELL")) {
      Position p = held.get(o.instrumentId());
      if (p == null) {
        return new Fill(cash, "no position to sell");
      }
      Fill fill = bookSale(a, d, o, p, p.quantity(), price, cash, true);
      held.remove(p.instrumentId());
      return fill;
    }
    if (held.containsKey(o.instrumentId())) {
      return new Fill(cash, "already held");
    }
    long qty = o.quantityToTrade();
    long affordable =
        cash.divide(price.multiply(new BigDecimal("1.01")), 0, RoundingMode.FLOOR).longValue();
    qty = Math.min(qty, affordable);
    if (qty < 1) {
      return new Fill(cash, "not enough cash");
    }
    BigDecimal value = price.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
    BigDecimal cost = costs.buyCost(value);
    cash = cash.subtract(value).subtract(cost);
    Position p =
        new Position(
            accountId,
            o.instrumentId(),
            o.symbol(),
            qty,
            price,
            d,
            cost,
            authorizedPlan == null ? o.stopPrice() : authorizedPlan.stop(),
            0);
    repo.insertPosition(p);
    int holdingLimit =
        authorizedPlan == null
            ? a.maxHoldSessions()
            : Math.min(a.maxHoldSessions(), authorizedPlan.maxHoldSessions());
    repo.setPositionHoldLimit(accountId, o.instrumentId(), holdingLimit);
    holdLimits.put(p.instrumentId(), holdingLimit);
    held.put(p.instrumentId(), p);
    repo.markFilled(o.id(), price, cost);
    return new Fill(cash, null, qty, null, null);
  }

  private Fill bookSale(
      Account a,
      LocalDate d,
      Order o,
      Position p,
      long quantity,
      BigDecimal price,
      BigDecimal cash,
      boolean linkSnapshot) {
    // Charge the partial sale and allocate its share of entry costs in paise.
    BigDecimal shares = BigDecimal.valueOf(quantity);
    boolean fullyClosed = quantity == p.quantity();
    BigDecimal entryCosts =
        fullyClosed
            ? p.entryCosts()
            : p.entryCosts()
                .multiply(shares)
                .divide(BigDecimal.valueOf(p.quantity()), 2, RoundingMode.HALF_UP);
    BigDecimal proceeds = price.multiply(shares).setScale(2, RoundingMode.HALF_UP);
    BigDecimal sellCosts = costs.sellCost(proceeds);
    BigDecimal costBasis = p.entryPrice().multiply(shares).setScale(2, RoundingMode.HALF_UP);
    BigDecimal pnl = proceeds.subtract(costBasis).subtract(sellCosts).subtract(entryCosts);
    long tradeId =
        repo.insertTrade(
            a.id(),
            p.instrumentId(),
            new PaperRepository.Trade(
                0,
                p.symbol(),
                quantity,
                p.entryDate(),
                p.entryPrice(),
                d,
                price,
                o.reason(),
                p.sessionsHeld(),
                sellCosts.add(entryCosts),
                pnl),
            clock.instant(),
            linkSnapshot);
    if (fullyClosed) {
      repo.deletePosition(a.id(), p.instrumentId());
    } else {
      repo.reducePosition(
          a.id(), p.instrumentId(), p.quantity() - quantity, p.entryCosts().subtract(entryCosts));
    }
    repo.markFilled(o.id(), price, sellCosts);
    return new Fill(cash.add(proceeds).subtract(sellCosts), null, quantity, tradeId, pnl);
  }

  private static BigDecimal executionPrice(Order order, BigDecimal observed, int slippageBps) {
    int signedBps = order.side().equals("BUY") ? slippageBps : -slippageBps;
    return PaperPlanTriggers.executionPrice(observed, signedBps);
  }

  static boolean satisfiesLimit(Order order, BigDecimal price) {
    return order.limitPrice() == null
        || (order.side().equals("BUY")
            ? price.compareTo(order.limitPrice()) <= 0
            : price.compareTo(order.limitPrice()) >= 0);
  }

  static boolean freshPaperTick(LiveMarketTick tick, Instant now) {
    return tick.eventTime().equals(tick.providerTime())
        && !tick.eventTime().isAfter(tick.receivedAt())
        && !tick.receivedAt().isAfter(now)
        && Duration.between(tick.eventTime(), now).compareTo(Duration.ofSeconds(15)) <= 0;
  }

  /** Books a provider opening snapshot or live limit with the same ledger as the EOD run. */
  boolean fillDuringSession(long orderId, LocalDate d, Candle open, LiveMarketTick tick) {
    return fillDuringSession(orderId, d, null, open, tick);
  }

  /** OM-27: observedKey is the provider key the opening or quote was read under. */
  boolean fillDuringSession(
      long orderId, LocalDate d, String observedKey, Candle open, LiveMarketTick tick) {
    Instant now = clock.instant();
    // OM-27: under the scope, a fill is refused outside the window and for an autonomous approval.
    var scoped = repo.order(orderId).orElse(null);
    if (scoped != null) {
      scopeCheck(scoped.accountId(), d, now);
      if (scopeGuard.scoped() && AUTONOMOUS.equals(scoped.decidedBy())) {
        return false;
      }
    }
    if (!d.equals(now.atZone(MarketZones.IST).toLocalDate())
        || !calendar.isWithinSession(now)
        || calendar.isSpecialSession(d)
        || !d.equals(open.tradingDate())
        || open.open().signum() <= 0
        || open.volume() <= 0) {
      return false;
    }
    return tx.execute(status -> {
      boolean masterEnabled = AutonomySwitches.lockMasterForDecision(jdbc);
      Order candidate = repo.order(orderId).orElse(null);
      if (candidate == null || repo.lockStatus(candidate.accountId()).isEmpty()) {
        return false;
      }
      Order o = repo.order(orderId).orElse(null);
      if (o == null || !"APPROVED".equals(o.status()) || o.decidedAt() == null) {
        return false;
      }
      // OM-27: re-check under the account lock; an autonomous approval is never filled while
      // scoped.
      markers.requireLocked(o.accountId(), d);
      if (!mappedForScope(o.accountId(), o.instrumentId(), observedKey)) {
        log.warn(
            "account {}: order {} not filled in session, no current provider mapping",
            o.accountId(),
            o.id());
        return false;
      }
      // OM-27: a tick read under another key than the one the fill is for is never used; the
      // order waits for a tick under its current key.
      if (tick != null && observedKey != null && !observedKey.equals(tick.providerKey())) {
        return false;
      }
      if (scopeGuard.scoped() && AUTONOMOUS.equals(o.decidedBy())) {
        return false;
      }
      var authorization = plans.authorization(o.id()).orElse(null);
      if (authorization == null ? !d.equals(o.fillDate()) : !authorization.permits(d)) {
        return false;
      }
      var selected =
          authorization == null
              ? null
              : plans
                  .lookup(authorization.runId(), o.instrumentId())
                  .filter(plan -> plan.provider().equals(provider.name()))
                  .orElse(null);
      if (authorization != null && selected == null) {
        return false;
      }
      TradePlan managed = selected == null ? null : selected.plan();
      LocalDate prior = calendar.previousTradingDay(d);
      if (repo.lastProcessed(o.accountId()).filter(prior::equals).isEmpty()) {
        return false;
      }
      if ((managed == null && o.sessionLimit() != (tick != null))
          || (tick != null
              && (tick.instrumentId() != o.instrumentId()
                  || !freshPaperTick(tick, clock.instant())
                  || !tick.eventTime().isAfter(o.decidedAt())
                  || !calendar.isWithinSession(tick.eventTime())
                  || !d.equals(tick.eventTime().atZone(MarketZones.IST).toLocalDate())))
          || (tick == null && !o.decidedAt().isBefore(PaperRepository.decideBy(d)))) {
        return false;
      }

      Account stored = repo.account(o.accountId()).orElseThrow();
      boolean buy = o.side().equals("BUY");
      if (AUTONOMOUS.equals(o.decidedBy())
          && !automaticAllowed(stored.id(), stored.status(), masterEnabled)) {
        return false;
      }
      if (!stored.active()
          || (buy
              ? !stored.acceptsEntries()
              : !Set.of("ACTIVE", "CLOSING").contains(stored.status()))) {
        return false;
      }
      // Risk-increasing fills stop while exposure is historical; exits and sells continue.
      if (buy && holdsHistoricalExposure(stored.id())) {
        return false;
      }
      Account a =
          repo.settingsFor(stored.id(), d).map(v -> v.settings().applyTo(stored)).orElse(stored);
      if (repo.openReview(a.id(), o.instrumentId()).isPresent()) {
        return false;
      }
      Series history = load(provider.name(), prior, Set.of(o.instrumentId())).get(o.instrumentId());
      Candle previous = barOn(history, prior);
      if (previous == null
          || previous.close().signum() <= 0
          || CorporateActionGuard.check(previous.close(), open.open()).isPresent()) {
        return false;
      }

      BigDecimal observed = tick == null ? open.open() : BigDecimal.valueOf(tick.lastPrice());
      BigDecimal price =
          managed == null
              ? executionPrice(o, observed, a.slippageBps())
              : PaperPlanTriggers.entry(
                      managed.entry(),
                      tick == null
                          ? PaperPlanTriggers.Observation.SESSION_OPEN
                          : PaperPlanTriggers.Observation.LIVE_TRADE,
                      observed,
                      a.slippageBps())
                  .orElse(null);
      if (price == null
          || !satisfiesLimit(o, price)
          || (managed != null && price.compareTo(managed.stop()) <= 0)) {
        return false;
      }
      Map<Long, Position> held = new HashMap<>();
      repo.positions(a.id()).forEach(p -> held.put(p.instrumentId(), p));
      if (buy && held.size() >= a.maxPositions()) {
        return false;
      }
      if (managed != null && !withinStrategySizing(a, o, managed, prior)) {
        return false;
      }
      Fill fill = bookFill(a, d, o, price, a.cash(), held, new HashMap<>(), managed);
      if (fill.problem() != null) {
        return false;
      }
      repo.updateCash(a.id(), fill.cash());
      Instant observedAt =
          tick == null ? (managed == null ? now : PaperRepository.decideBy(d)) : tick.eventTime();
      String basis =
          managed == null
              ? (tick == null ? "SESSION_OPEN_SNAPSHOT" : "LIVE_LIMIT_TRADE")
              : tick == null ? "STRATEGY_ENTRY_OPEN" : "STRATEGY_ENTRY_TRADE";
      if (managed != null) {
        repo.recordStrategyEntry(o.id(), d, managed.stop());
        plans.recordEntry(o.id(), a.id(), o.instrumentId(), fill.quantity());
        recordPriceTrigger(
            o.id(),
            a.id(),
            o.symbol(),
            "BUY",
            selected,
            basis,
            observedAt,
            observed,
            managed.entry().type() == TradePlan.EntryType.BUY_STOP
                ? managed.entry().trigger()
                : managed.entry().maxPrice());
      }
      repo.recordLiveFill(o.id(), now, observedAt, basis);
      audit.record(
          "paper-execution",
          "ORDER_FILLED",
          "PAPER_ORDER",
          o.id(),
          a.id(),
          AuditLog.details(
              "symbol",
              o.symbol(),
              "basis",
              basis,
              "observedAt",
              observedAt.toString(),
              "observation",
              observed,
              "provider",
              provider.name(),
              "providerKey",
              tick == null ? null : tick.providerKey(),
              "strategy",
              selected == null ? null : selected.strategyId(),
              "strategyVersion",
              selected == null ? null : selected.strategyVersion(),
              "strategyRunId",
              selected == null ? null : selected.runId(),
              "conditionPrice",
              managed == null ? null : managed.entry().trigger(),
              "price",
              price,
              "side",
              o.side(),
              "quantity",
              fill.quantity(),
              "tradeId",
              fill.tradeId(),
              "netPnl",
              fill.netPnl()));
      return true;
    });
  }

  private boolean withinStrategySizing(Account a, Order order, TradePlan plan, LocalDate prior) {
    BigDecimal equity = repo.equityAt(a.id(), prior).orElse(BigDecimal.ZERO);
    BigDecimal quantity = BigDecimal.valueOf(order.quantityToTrade());
    return plan.entry().maxPrice().multiply(quantity).compareTo(equity.multiply(a.maxPosition()))
            <= 0
        && plan.maxRiskPerShare().multiply(quantity).compareTo(equity.multiply(a.riskPerTrade()))
            <= 0;
  }

  List<PaperPlanSelection.WatchedPosition> watchedPlanPositions(LocalDate date) {
    return plans.watch(provider.name(), date);
  }

  /** Executes only exits authorized by a live position's immutable plan under its account lock. */
  void fillStrategyExits(
      long entryOrderId, LocalDate d, String providerKey, Candle open, LiveMarketTick tick) {
    Instant now = clock.instant();
    if (!d.equals(now.atZone(MarketZones.IST).toLocalDate())
        || !calendar.isWithinSession(now)
        || calendar.isSpecialSession(d)
        || !d.equals(open.tradingDate())
        || open.open().signum() <= 0
        || open.volume() <= 0) {
      return;
    }
    tx.executeWithoutResult(status -> {
      boolean masterEnabled = AutonomySwitches.lockMasterForDecision(jdbc);
      Order first = repo.order(entryOrderId).orElse(null);
      if (first == null || repo.lockStatus(first.accountId()).isEmpty()) {
        return;
      }
      // OM-27: under the account lock, re-check the marker and window, then re-read the entry.
      markers.requireLocked(first.accountId(), d);
      Order entry = repo.order(entryOrderId).orElse(null);
      if (entry == null || entry.accountId() != first.accountId()) {
        return;
      }
      // OM-27: the provider mapping is checked under the same account lock, after the marker.
      if (!mappedForScope(entry.accountId(), entry.instrumentId(), providerKey)) {
        log.warn(
            "account {}: strategy exit for order {} not filled, no current provider mapping",
            entry.accountId(),
            entryOrderId);
        return;
      }
      Account stored = repo.account(entry.accountId()).orElseThrow();
      if (!stored.active()
          || !Set.of("ACTIVE", "CLOSING").contains(stored.status())
          || (AUTONOMOUS.equals(entry.decidedBy())
              && !automaticAllowed(stored.id(), stored.status(), masterEnabled))) {
        return;
      }
      long instrument = entry.instrumentId();
      LocalDate prior = calendar.previousTradingDay(d);
      if (repo.lastProcessed(stored.id()).filter(prior::equals).isEmpty()
          || repo.openReview(stored.id(), instrument).isPresent()) {
        return;
      }
      var position = plans.position(stored.id(), instrument).orElse(null);
      if (position == null || position.entryOrderId() != entryOrderId) {
        return;
      }
      Instant observedAt = tick == null ? PaperRepository.decideBy(d) : tick.eventTime();
      if (!observedAt.isAfter(position.entryObservedAt())
          || (tick != null
              && (tick.instrumentId() != instrument
                  || !providerKey.equals(tick.providerKey())
                  || !freshPaperTick(tick, clock.instant())
                  || !calendar.isWithinSession(observedAt)
                  || !d.equals(observedAt.atZone(MarketZones.IST).toLocalDate())))) {
        return;
      }
      var selected =
          plans
              .lookup(position.runId(), instrument)
              .filter(plan -> plan.provider().equals(provider.name()))
              .orElse(null);
      if (selected == null) {
        return;
      }
      Series history = load(provider.name(), prior, Set.of(instrument)).get(instrument);
      Candle previous = barOn(history, prior);
      if (previous == null
          || previous.close().signum() <= 0
          || CorporateActionGuard.check(previous.close(), open.open()).isPresent()) {
        return;
      }
      Account a =
          repo.settingsFor(stored.id(), d).map(v -> v.settings().applyTo(stored)).orElse(stored);
      Position p =
          repo.positions(a.id()).stream()
              .filter(row -> row.instrumentId() == instrument)
              .findFirst()
              .orElseThrow();
      applyStrategyExits(a, d, p, entry, position, selected, providerKey, open, tick, observedAt);
    });
  }

  private void recordManagedClose(
      Account a,
      Position p,
      PaperPlanSelection.ManagedPosition managed,
      Series series,
      Candle bar) {
    LocalDate day = bar.tradingDate();
    Instant close = day.atTime(TradingCalendar.SESSION_CLOSE).atZone(MarketZones.IST).toInstant();
    Instant now = clock.instant();
    LocalDate priorDay = calendar.previousTradingDay(day);
    if (bar.volume() <= 0
        || bar.close().signum() <= 0
        || calendar.isSpecialSession(day)
        || now.isBefore(close)
        || series.candles().stream().noneMatch(candle -> candle.tradingDate().equals(priorDay))
        || !close.isAfter(managed.entryObservedAt())) {
      return;
    }
    var selected =
        plans
            .lookup(managed.runId(), p.instrumentId())
            .filter(plan -> plan.provider().equals(provider.name()))
            .orElse(null);
    if (selected == null) {
      return;
    }
    TradePlan plan = selected.plan();
    if (PaperPlanTriggers.invalidatedOnClose(plan.invalidation(), bar.close())
        && plans.recordInvalidation(managed.entryOrderId(), day, bar.close())) {
      var condition = (TradePlan.Invalidation.CloseBelow) plan.invalidation();
      audit.record(
          "paper-strategy",
          "PAPER_TRIGGERED",
          "PAPER_ORDER",
          managed.entryOrderId(),
          a.id(),
          AuditLog.details(
              "symbol",
              p.symbol(),
              "side",
              "SELL",
              "strategy",
              selected.strategyId(),
              "strategyVersion",
              selected.strategyVersion(),
              "reason",
              condition.reason(),
              "provider",
              selected.provider(),
              "observedAt",
              close.toString(),
              "observation",
              bar.close(),
              "conditionPrice",
              condition.level(),
              "basis",
              "COMPLETED_DAILY_CLOSE"));
    }
    if (!(plan.trailing() instanceof TradePlan.TrailingRule.None)) {
      var candles = series.candles();
      int index =
          java.util.stream.IntStream.range(0, candles.size())
              .filter(i -> candles.get(i).tradingDate().equals(p.entryDate()))
              .findFirst()
              .orElse(-1);
      if (index >= 0) {
        var bars =
            candles.stream()
                .map(candle ->
                    new PlanExecutor.Bar(
                        candle.tradingDate(),
                        candle.open(),
                        candle.high(),
                        candle.low(),
                        candle.close()))
                .toList();
        var stop =
            PlanExecutor.trailingStopAfterClose(plan, bars, index, p.entryPrice(), p.stopPrice());
        if (stop.compareTo(p.stopPrice()) > 0) {
          repo.raisePositionStop(a.id(), p.instrumentId(), stop);
        }
      }
    }
  }

  private void applyStrategyExits(
      Account account,
      LocalDate d,
      Position p,
      Order entry,
      PaperPlanSelection.ManagedPosition managed,
      PaperPlanSelection.Selected selected,
      String providerKey,
      Candle open,
      LiveMarketTick tick,
      Instant observedAt) {
    BigDecimal observed = tick == null ? open.open() : BigDecimal.valueOf(tick.lastPrice());
    var observation =
        tick == null
            ? PaperPlanTriggers.Observation.SESSION_OPEN
            : PaperPlanTriggers.Observation.LIVE_TRADE;
    if (managed.invalidationDate() != null && managed.invalidationDate().isBefore(d)) {
      // A confirmed close authorizes the first eligible opening after that session.
      if (tick == null
          && selected.plan().invalidation()
              instanceof TradePlan.Invalidation.CloseBelow condition) {
        var exit =
            new PaperPlanTriggers.Exit(
                PlanExecutor.ExitReason.INVALIDATED,
                condition.level(),
                PaperPlanTriggers.executionPrice(observed, -account.slippageBps()),
                p.quantity());
        Fill filled =
            bookStrategyExit(
                account,
                d,
                p,
                entry,
                selected,
                providerKey,
                observedAt,
                observed,
                exit,
                "INVALIDATED",
                account.cash(),
                managed.invalidationDate(),
                managed.invalidationClose());
        repo.updateCash(account.id(), filled.cash());
      }
      return;
    }
    var stop =
        PaperPlanTriggers.stop(
            p.stopPrice(), observation, observed, account.slippageBps(), p.quantity());
    if (stop.isPresent()) {
      Fill filled =
          bookStrategyExit(
              account,
              d,
              p,
              entry,
              selected,
              providerKey,
              observedAt,
              observed,
              stop.get(),
              "STOP",
              account.cash(),
              null,
              null);
      repo.updateCash(account.id(), filled.cash());
      return;
    }
    Set<String> booked = new HashSet<>(plans.bookedExitRules(entry.id()));
    BigDecimal cash = account.cash();
    for (int index = 0; index < selected.plan().targets().size() && p != null; index++) {
      String rule = "TARGET_" + index;
      if (booked.contains(rule)) {
        continue;
      }
      var target =
          PaperPlanTriggers.target(
              selected.plan(),
              index,
              observation,
              observed,
              account.slippageBps(),
              managed.entryQuantity(),
              p.quantity());
      if (target.isPresent()) {
        Fill filled =
            bookStrategyExit(
                account,
                d,
                p,
                entry,
                selected,
                providerKey,
                observedAt,
                observed,
                target.get(),
                rule,
                cash,
                null,
                null);
        cash = filled.cash();
        long instrument = p.instrumentId();
        p =
            repo.positions(account.id()).stream()
                .filter(row -> row.instrumentId() == instrument)
                .findFirst()
                .orElse(null);
      }
    }
    if (cash.compareTo(account.cash()) != 0) {
      repo.updateCash(account.id(), cash);
    }
  }

  private Fill bookStrategyExit(
      Account a,
      LocalDate d,
      Position p,
      Order entry,
      PaperPlanSelection.Selected selected,
      String providerKey,
      Instant observedAt,
      BigDecimal observed,
      PaperPlanTriggers.Exit exit,
      String rule,
      BigDecimal cash,
      LocalDate signalSession,
      BigDecimal signalClose) {
    Instant bookedAt = clock.instant();
    String reason = exit.reason().name();
    long orderId =
        repo.insertOrder(
            a.id(),
            p.instrumentId(),
            p.symbol(),
            "SELL",
            exit.quantity(),
            reason,
            signalSession == null ? d : signalSession,
            d,
            null,
            null,
            "Exit authorized by paper entry " + entry.id(),
            exit.conditionPrice(),
            bookedAt);
    if (!repo.decide(
        orderId,
        "PROPOSED",
        "APPROVED",
        bookedAt,
        "paper-strategy",
        "Authorized by entry " + entry.id())) {
      throw new IllegalStateException("could not approve already authorized strategy exit");
    }
    Order order = repo.order(orderId).orElseThrow();
    Fill fill = bookSale(a, d, order, p, exit.quantity(), exit.fillPrice(), cash, false);
    String basis = "STRATEGY_" + reason;
    repo.recordLiveFill(orderId, bookedAt, observedAt, basis);
    if (exit.reason() != PlanExecutor.ExitReason.INVALIDATED) {
      recordPriceTrigger(
          orderId,
          a.id(),
          p.symbol(),
          "SELL",
          selected,
          basis,
          observedAt,
          observed,
          exit.conditionPrice());
    }
    plans.recordExit(
        entry.id(),
        rule,
        orderId,
        fill.tradeId(),
        providerKey,
        observedAt,
        observed,
        exit.conditionPrice());
    audit.record(
        "paper-strategy",
        "ORDER_FILLED",
        "PAPER_ORDER",
        orderId,
        a.id(),
        AuditLog.details(
            "symbol",
            p.symbol(),
            "side",
            "SELL",
            "basis",
            basis,
            "entryOrderId",
            entry.id(),
            "strategyRunId",
            selected.runId(),
            "strategy",
            selected.strategyId(),
            "strategyVersion",
            selected.strategyVersion(),
            "provider",
            selected.provider(),
            "providerKey",
            providerKey,
            "reason",
            reason,
            "conditionPrice",
            exit.conditionPrice(),
            "observedAt",
            observedAt.toString(),
            "observation",
            observed,
            "price",
            exit.fillPrice(),
            "signalSession",
            signalSession == null ? null : signalSession.toString(),
            "signalClose",
            signalClose,
            "quantity",
            fill.quantity(),
            "tradeId",
            fill.tradeId(),
            "netPnl",
            fill.netPnl()));
    return fill;
  }

  private void recordPriceTrigger(
      long order,
      long account,
      String symbol,
      String side,
      PaperPlanSelection.Selected plan,
      String basis,
      Instant observedAt,
      BigDecimal price,
      BigDecimal condition) {
    audit.record(
        "paper-strategy",
        "PAPER_TRIGGERED",
        "PAPER_ORDER",
        order,
        account,
        AuditLog.details(
            "symbol",
            symbol,
            "side",
            side,
            "strategy",
            plan.strategyId(),
            "strategyVersion",
            plan.strategyVersion(),
            "strategyRunId",
            plan.runId(),
            "basis",
            basis,
            "provider",
            plan.provider(),
            "observedAt",
            observedAt.toString(),
            "observation",
            price,
            "conditionPrice",
            condition));
  }

  // ---- daily processing

  /** Processes session {@code d} for one account, in one transaction. */
  public SessionResult process(long accountId, LocalDate d) {
    scopeCheck(accountId, d, clock.instant());
    return tx.execute(status -> processInTx(accountId, d));
  }

  private SessionResult processInTx(long accountId, LocalDate d) {
    boolean masterEnabled = AutonomySwitches.lockMasterForDecision(jdbc);
    repo.lockStatus(accountId).orElseThrow();
    // OM-27: re-check the marker and window under the account lock before any effect.
    markers.requireLocked(accountId, d);
    Account stored = repo.account(accountId).orElseThrow();
    // ADR 0079 slice 5: the settings version effective on this session, not the latest edit.
    Account a =
        repo.settingsFor(accountId, d).map(v -> v.settings().applyTo(stored)).orElse(stored);
    // Alert only (PR 248 review): exposure on an instrument outside the live master gets no
    // protective exit and no approved sell. Nothing is closed here; the owner resolves each case.
    var historical = repo.historicalExposure(accountId);
    if (!historical.isEmpty()) {
      log.error(
          "Paper account {} holds {} open position or order(s) on instruments outside the live"
              + " master, unmanaged until resolved: {}. See docs/runbooks/historical-paper-exposure.md",
          accountId,
          historical.size(),
          historical);
      // Durable and visible to the owner: new entries stop until the exposure is resolved.
      audit.record(
          "paper-job",
          "PAPER_HISTORICAL_EXPOSURE",
          "PAPER_ACCOUNT",
          accountId,
          accountId,
          AuditLog.details(
              "session",
              d.toString(),
              "exposures",
              historical.size(),
              "entriesBlocked",
              true,
              "reason",
              "open position or order outside the live master"));
    }
    Map<Long, Integer> holdLimits = repo.positionHoldLimits(accountId);
    String source = provider.name();
    LocalDate next = calendar.nextTradingDay(d);
    BigDecimal cash = a.cash();

    // 1. Undecided orders for today expire.
    int expired = 0;
    for (Order o : repo.ordersToFill(accountId, d, "PROPOSED")) {
      if (!repo.isLive(o.instrumentId())) continue; // historical scope: no automatic processing
      if (repo.decide(o.id(), "PROPOSED", "EXPIRED", null, null, "not decided before the open")) {
        expired++;
      }
    }

    // 2. Approved orders for today fill at today's open (sells first).
    List<Order> approved = repo.ordersToFill(accountId, d, "APPROVED");
    if (scopeGuard.scoped()) {
      // OM-27: under the scope an autonomous approval is never filled; a human decision is needed.
      approved = approved.stream().filter(o -> !AUTONOMOUS.equals(o.decidedBy())).toList();
    }
    Map<Long, Position> held = new HashMap<>();
    repo.positions(accountId).forEach(p -> held.put(p.instrumentId(), p));
    Set<Long> ids = new HashSet<>(held.keySet());
    approved.forEach(o -> ids.add(o.instrumentId()));
    Map<Long, Series> series = load(source, d, ids);
    int filled = 0;
    int unfilled = 0;
    int reviews = 0;
    for (Order o : approved) {
      if (!repo.isLive(o.instrumentId())) continue; // historical scope: never filled here
      if (!mappedForScope(accountId, o.instrumentId())) {
        log.warn("account {}: order {} not filled, no current provider mapping", accountId, o.id());
        repo.markUnfilled(o.id(), "no current provider mapping for this share");
        unfilled++;
        continue;
      }
      if ("BUY".equals(o.side()) && !historical.isEmpty()) {
        repo.markUnfilled(o.id(), "open exposure outside the live master: no new buys");
        unfilled++;
        continue;
      }
      var authorization = plans.authorization(o.id()).orElse(null);
      if (authorization != null) {
        if (!d.isBefore(authorization.lastSession())) {
          repo.markUnfilled(
              o.id(), "strategy entry window ended without a verified qualifying price");
          unfilled++;
        }
        continue;
      }
      if ((AUTONOMOUS.equals(o.decidedBy())
              && !automaticAllowed(accountId, stored.status(), masterEnabled))
          || ("BUY".equals(o.side()) && !stored.acceptsEntries())
          || !stored.active()) {
        repo.markUnfilled(o.id(), "account status or autonomy no longer permits execution");
        unfilled++;
        continue;
      }
      if (o.sessionLimit()) {
        repo.markUnfilled(o.id(), "no qualifying live limit fill before session close");
        unfilled++;
        continue;
      }
      Candle bar = barOn(series.get(o.instrumentId()), d);
      if (bar == null) {
        repo.markUnfilled(o.id(), "no candle on " + d + " (holiday, suspension or missing data)");
        unfilled++;
        continue;
      }
      // Fail closed: never trade at an open that may be a split or bonus (prices are unadjusted).
      var gap =
          CorporateActionGuard.check(previousClose(series.get(o.instrumentId()), d), bar.open());
      if (gap.isPresent()) {
        repo.markUnfilled(o.id(), "possible corporate action at the open: " + gap.get().describe());
        unfilled++;
        if (held.containsKey(o.instrumentId())
            && openReview(accountId, held.get(o.instrumentId()), d, gap.get())) {
          reviews++;
        }
        continue;
      }
      BigDecimal price = executionPrice(o, bar.open(), a.slippageBps());
      Fill result =
          satisfiesLimit(o, price)
              ? bookFill(a, d, o, price, cash, held, holdLimits)
              : new Fill(cash, beyondLimit(price, o));
      cash = result.cash();
      if (result.problem() == null) {
        filled++;
        audit.record(
            "paper-execution",
            "ORDER_FILLED",
            "PAPER_ORDER",
            o.id(),
            accountId,
            AuditLog.details(
                "symbol",
                o.symbol(),
                "side",
                o.side(),
                "price",
                price,
                "basis",
                "EOD_OPEN_RECONCILIATION",
                "fillDate",
                d.toString(),
                "quantity",
                result.quantity(),
                "tradeId",
                result.tradeId(),
                "netPnl",
                result.netPnl()));
      } else {
        repo.markUnfilled(o.id(), result.problem());
        unfilled++;
      }
    }

    // 3. Exits for positions held before today; a closing account exits every holding (ADR 0079).
    boolean closing = "CLOSING".equals(a.status());
    int exits = 0;
    List<Long> exitOrderIds = new ArrayList<>();
    for (Position p : new ArrayList<>(held.values())) {
      if (!repo.isLive(p.instrumentId())) continue; // historical scope: no automatic exit (alerted)
      if (!mappedForScope(accountId, p.instrumentId())) {
        log.warn(
            "account {}: position in instrument {} left open, no current provider mapping",
            accountId,
            p.instrumentId());
        continue;
      }
      boolean heldBefore = p.entryDate().isBefore(d);
      var strategyPosition = plans.position(accountId, p.instrumentId()).orElse(null);
      if (!heldBefore && !closing && strategyPosition == null) {
        continue;
      }
      Candle bar = barOn(series.get(p.instrumentId()), d);
      if (bar == null) {
        continue;
      }
      // A position under review gets no automatic exit until a person reconciles it.
      if (repo.openReview(accountId, p.instrumentId()).isPresent()) {
        continue;
      }
      var gap =
          CorporateActionGuard.check(previousClose(series.get(p.instrumentId()), d), bar.open());
      if (gap.isPresent()) {
        if (openReview(accountId, p, d, gap.get())) {
          reviews++;
        }
        continue;
      }
      // A position keeps the holding limit it was bought under (ADR 0079 slice 5).
      int limit = holdLimits.getOrDefault(p.instrumentId(), a.maxHoldSessions());
      int sessions = heldBefore ? p.sessionsHeld() + 1 : p.sessionsHeld();
      if (heldBefore) {
        repo.setSessionsHeld(accountId, p.instrumentId(), sessions);
      }
      if (strategyPosition != null && !closing) {
        recordManagedClose(a, p, strategyPosition, series.get(p.instrumentId()), bar);
      }
      String reason = null;
      if (strategyPosition == null && heldBefore && bar.low().compareTo(p.stopPrice()) <= 0) {
        reason = "STOP";
      } else if (heldBefore && sessions >= limit) {
        reason = "TIME";
      } else if (closing) {
        reason = "CLOSE";
      }
      if (reason != null
          && mappedForScope(accountId, p.instrumentId())
          && !repo.hasOpenOrder(accountId, p.instrumentId(), next)) {
        long exitOrderId =
            repo.insertOrder(
                accountId,
                p.instrumentId(),
                p.symbol(),
                "SELL",
                p.quantity(),
                reason,
                d,
                next,
                null,
                null,
                reason.equals("STOP")
                    ? "Low "
                        + bar.low().toPlainString()
                        + " reached the stop "
                        + p.stopPrice().toPlainString()
                    : reason.equals("CLOSE")
                        ? "Account closing: every holding is sold"
                        : "Held " + sessions + " sessions (limit " + limit + ")",
                bar.close(),
                clock.instant());
        exitOrderIds.add(exitOrderId);
        exits++;
      }
    }

    // Mark to market at today's close.
    BigDecimal equity = cash;
    for (Position p : held.values()) {
      Candle last = lastOnOrBefore(series.get(p.instrumentId()), d);
      // Under review: keep the pre-gap close, so an unadjusted split books no drawdown.
      var review = repo.openReview(accountId, p.instrumentId());
      BigDecimal mark =
          review.isPresent()
              ? review.get().previousClose()
              : last == null ? p.entryPrice() : last.close();
      equity = equity.add(mark.multiply(BigDecimal.valueOf(p.quantity())));
    }

    // 4. Entry proposals.
    int entries = 0;
    String note = null;
    Integer evaluated = null;
    Integer matched = null;
    Map<String, Integer> skipped = null;
    int shortlisted = 0;
    List<Long> entryOrderIds = new ArrayList<>();
    List<Map<String, Object>> candidateDecisions = new ArrayList<>();
    if (!a.acceptsEntries()) {
      note = "account " + a.status().toLowerCase(java.util.Locale.ROOT) + ": no new entries";
    } else if (!historical.isEmpty()) {
      note = "open exposure outside the live master: no new entries until resolved";
    } else if (!AccountExecutionPolicy.legacyEntries(jdbc, accountId)) {
      note = "recommendation preview policy: legacy entry generation disabled";
    } else if (a.regimeFilter() && !regimeAllows(source, d)) {
      note = "regime filter: Nifty 50 not above its 200-session average; no new entries";
    } else {
      // Approved buys for the next open (manual ones included, ADR 0081) also take a slot.
      int pendingBuys =
          (int)
              java.util.stream.Stream.concat(
                      repo.orders(accountId, "PROPOSED", 100).stream(),
                      repo.orders(accountId, "APPROVED", 100).stream())
                  .filter(o -> o.side().equals("BUY") && o.fillDate().equals(next))
                  .count();
      int slots = a.maxPositions() - held.size() - pendingBuys;
      List<EntryCandidate> picks = List.of();
      if (slots > 0) {
        if (RadarEntries.isRadar(a.screen())) {
          // The Radar's newest ranking for this very session; never an older one (fail closed).
          var ranked = radar.top(d, ScreenerService.MAX_SHORTLIST);
          if (ranked.isEmpty()) {
            note = "the Radar ranking for " + d + " is not stored yet; no new entries";
          } else {
            var ranking = ranked.get();
            evaluated = ranking.evaluated();
            matched = ranking.qualified();
            skipped = ranking.skipped();
            picks =
                ranking.shortlist().stream()
                    .map(c ->
                        new EntryCandidate(
                            c.instrumentId(),
                            c.symbol(),
                            c.score(),
                            "Radar #"
                                + c.rank()
                                + ", score "
                                + c.score().stripTrailingZeros().toPlainString()
                                + (c.tags().isEmpty() ? "" : ": " + String.join(", ", c.tags()))))
                    .toList();
          }
        } else {
          var result = screener.run(a.screen(), Optional.of(d), ScreenerService.MAX_SHORTLIST);
          evaluated = result.evaluated();
          matched = result.matched();
          skipped = result.skipped();
          List<EntryCandidate> fromScreen = new java.util.ArrayList<>();
          for (Screen.Hit h : result.shortlist()) {
            activeShareId(h.symbol())
                .ifPresent(id ->
                    fromScreen.add(new EntryCandidate(id, h.symbol(), h.score(), h.reason())));
          }
          picks = fromScreen;
        }
        shortlisted = picks.size();
      } else {
        note = "No position slots are available";
      }
      if (slots > 0 && !picks.isEmpty()) {
        Map<String, Long> symbolIds = new HashMap<>();
        picks.forEach(p -> symbolIds.put(p.symbol(), p.instrumentId()));
        Map<Long, Series> candidates = load(source, d, new HashSet<>(symbolIds.values()));
        Series benchmark =
            reader.index(source, Interval.DAY, screener.benchmark(), d, HISTORY).orElse(null);
        Integer benchmarkIndex =
            benchmark == null || !d.equals(benchmark.lastDate())
                ? null
                : benchmark.candles().size() - 1;
        for (EntryCandidate h : picks) {
          if (!mappedForScope(accountId, h.instrumentId())) {
            candidateDecisions.add(candidateDecision(h, "NO_PROVIDER_MAPPING", null));
            continue;
          }
          if (slots <= 0) {
            candidateDecisions.add(candidateDecision(h, "NO_POSITION_SLOT", null));
            continue;
          }
          long id = h.instrumentId();
          if (held.containsKey(id) || repo.hasOpenOrder(accountId, id, next)) {
            candidateDecisions.add(candidateDecision(h, "EXISTING_POSITION_OR_ORDER", null));
            continue;
          }
          Series s = candidates.get(id);
          Candle bar = barOn(s, d);
          Optional<BigDecimal> atr = atr(s);
          if (bar == null || atr.isEmpty()) {
            candidateDecisions.add(candidateDecision(h, "PRICE_OR_ATR_UNAVAILABLE", null));
            continue;
          }
          BigDecimal estimate = bar.close();
          BigDecimal stop =
              estimate
                  .subtract(atr.get().multiply(a.atrMultiple()))
                  .setScale(4, RoundingMode.HALF_UP);
          BigDecimal risk = estimate.subtract(stop);
          if (stop.signum() <= 0 || risk.signum() <= 0) {
            candidateDecisions.add(candidateDecision(h, "INVALID_RISK_LEVEL", null));
            continue;
          }
          long byRisk =
              equity.multiply(a.riskPerTrade()).divide(risk, 0, RoundingMode.FLOOR).longValue();
          long byCap =
              equity.multiply(a.maxPosition()).divide(estimate, 0, RoundingMode.FLOOR).longValue();
          long qty = Math.min(byRisk, byCap);
          if (qty < 1) {
            candidateDecisions.add(candidateDecision(h, "SIZE_BELOW_ONE_SHARE", null));
            continue;
          }
          long orderId =
              repo.insertOrder(
                  accountId,
                  id,
                  h.symbol(),
                  "BUY",
                  qty,
                  "ENTRY",
                  d,
                  next,
                  stop,
                  h.score(),
                  h.reason()
                      + "; stop "
                      + stop.toPlainString()
                      + " ("
                      + a.atrMultiple().toPlainString()
                      + " x ATR)",
                  estimate,
                  clock.instant());
          if (s != null && !s.candles().isEmpty()) {
            SignalFeatures snapshot =
                SignalFeatures.capture(
                    s, s.candles().size() - 1, benchmark, benchmarkIndex, h.score());
            repo.insertSignalSnapshot(orderId, accountId, id, d, next, snapshot, clock.instant());
          }
          entries++;
          entryOrderIds.add(orderId);
          candidateDecisions.add(candidateDecision(h, "PROPOSED", orderId));
          slots--;
        }
      }
    }

    // 5. Record the evaluation alongside the proposals and ledger changes.
    audit.record(
        "paper-evaluation",
        "PAPER_EVALUATED",
        "PAPER_ACCOUNT",
        accountId,
        accountId,
        AuditLog.details(
            "session",
            d.toString(),
            "orderSession",
            next.toString(),
            "strategy",
            a.screen(),
            "horizon",
            "SWING",
            "dataSource",
            source,
            "evaluated",
            evaluated,
            "matched",
            matched,
            "shortlisted",
            shortlisted,
            "skipped",
            skipped,
            "entryOrders",
            entryOrderIds,
            "exitOrders",
            exitOrderIds,
            "exitProposals",
            exits,
            "candidates",
            candidateDecisions,
            "reason",
            note != null
                ? note
                : entries == 0 ? "No entry order met the account conditions" : null));
    repo.updateCash(accountId, cash.setScale(2, RoundingMode.HALF_UP));
    BigDecimal eq = equity.setScale(2, RoundingMode.HALF_UP);
    repo.upsertEquity(
        accountId,
        new PaperRepository.EquityPoint(
            d, cash.setScale(2, RoundingMode.HALF_UP), eq, held.size()));
    if (closing && AccountLifecycle.closeIfDone(repo, audit, clock, accountId)) {
      note = "account closed: nothing held and no open orders";
    }
    var r =
        new SessionResult(
            accountId, d, expired, filled, unfilled, exits, entries, reviews, eq, note);
    log.info("Paper session {}: {}", d, r);
    return r;
  }

  // ---- helpers

  /** A share to consider for an entry, from the account's screen or the Radar. */
  private record EntryCandidate(
      long instrumentId, String symbol, BigDecimal score, String reason) {}

  private static Map<String, Object> candidateDecision(
      EntryCandidate candidate, String outcome, Long orderId) {
    return AuditLog.details(
        "instrumentId",
        candidate.instrumentId(),
        "symbol",
        candidate.symbol(),
        "score",
        candidate.score(),
        "outcome",
        outcome,
        "orderId",
        orderId);
  }

  /**
   * True when this account takes its entries from the Radar on session {@code d} and that session's
   * ranking is not stored yet: the job then waits rather than process the session without it.
   */
  public boolean waitingForRadar(long accountId, LocalDate d) {
    Account stored = repo.account(accountId).orElseThrow();
    Account a =
        repo.settingsFor(accountId, d).map(v -> v.settings().applyTo(stored)).orElse(stored);
    return AccountExecutionPolicy.legacyEntries(jdbc, accountId)
        && RadarEntries.isRadar(a.screen())
        && a.acceptsEntries()
        && radar.top(d, 1).isEmpty();
  }

  /** Whether the account exists (runtime eligibility for the paper-test scope, OM-27). */
  public boolean accountExists(long accountId) {
    return repo.account(accountId).isPresent();
  }

  /** Whether a reset operation holds the account (ADR 0090): outside messages wait. */
  public boolean heldByReset(long accountId) {
    return repo.heldAccounts().contains(accountId);
  }

  /** Whether {@code issuedAt} is not after the account's last reset, so it may not act any more. */
  public boolean predatesReset(long accountId, Instant issuedAt) {
    return repo.lastResetAt(accountId).map(reset -> !issuedAt.isAfter(reset)).orElse(false);
  }

  /** Whether the account carries the dedicated paper-test marker (OM-27). */
  public boolean paperTestEligible(long accountId) {
    return repo.paperTestEligible(accountId);
  }

  /** OM-27: the scope check plus the dedicated-account marker, at every scoped mutation. */
  private void scopeCheck(long accountId, LocalDate session, Instant now) {
    scopeGuard.checkSession(accountId, session, now);
    if (scopeGuard.scoped() && !repo.paperTestEligible(accountId)) {
      throw new PaperScopeGuard.PaperScopeRefusedException(
          "account " + accountId + " has no paper-test eligibility marker (OM-27)");
    }
  }

  /** The first session some active account has not processed yet, if any. */
  public Optional<LocalDate> earliestOwed() {
    Set<Long> held = repo.heldAccounts();
    return repo.accounts().stream()
        .filter(Account::active)
        .filter(a -> !held.contains(a.id()))
        .map(a ->
            repo.lastProcessed(a.id())
                .map(calendar::nextTradingDay)
                .filter(n -> n.isAfter(a.startedOn()))
                .orElse(a.startedOn()))
        .min(LocalDate::compareTo);
  }

  private static String beyondLimit(BigDecimal price, Order o) {
    return "open with slippage "
        + price.toPlainString()
        + (o.side().equals("BUY") ? " above" : " below")
        + " the limit "
        + o.limitPrice().toPlainString();
  }

  private Map<Long, Series> load(String source, LocalDate d, Set<Long> ids) {
    Map<Long, Series> out = new HashMap<>();
    if (!ids.isEmpty()) {
      reader.forEachInstrument(
          source,
          Interval.DAY,
          d,
          HISTORY,
          new ArrayList<>(ids),
          s -> out.put(s.instrumentId(), s));
    }
    return out;
  }

  /** Close of the bar before {@code d}'s bar, or null without one. */
  private static BigDecimal previousClose(Series s, LocalDate d) {
    if (s == null || s.candles().size() < 2 || barOn(s, d) == null) {
      return null;
    }
    return s.candles().get(s.candles().size() - 2).close();
  }

  /** Opens a review for a held position unless one is open; returns whether it opened one. */
  private boolean openReview(
      long accountId, Position p, LocalDate d, CorporateActionGuard.Evidence e) {
    if (repo.openReview(accountId, p.instrumentId()).isPresent()) {
      return false;
    }
    repo.insertReview(
        accountId,
        p.instrumentId(),
        p.symbol(),
        d,
        e.previousClose(),
        e.open(),
        e.gap(),
        e.nearestRatio(),
        "Possible split or bonus on "
            + d
            + ": "
            + e.describe()
            + ". No automatic exit until reconciled; check the exchange's corporate actions.",
        clock.instant());
    log.warn("Paper account {}: {} {} under review: {}", accountId, p.symbol(), d, e.describe());
    return true;
  }

  private static Candle barOn(Series s, LocalDate d) {
    if (s == null || s.candles().isEmpty()) {
      return null;
    }
    Candle last = s.candles().get(s.candles().size() - 1);
    return last.tradingDate().equals(d) ? last : null;
  }

  private static Candle lastOnOrBefore(Series s, LocalDate d) {
    return s == null || s.candles().isEmpty() ? null : s.candles().get(s.candles().size() - 1);
  }

  private static Optional<BigDecimal> atr(Series s) {
    if (s == null || s.candles().size() < ATR_PERIOD + 1) {
      return Optional.empty();
    }
    List<Candle> c = s.candles().subList(s.candles().size() - ATR_PERIOD - 1, s.candles().size());
    return Indicators.atr(
        c.stream().map(Candle::high).toList(),
        c.stream().map(Candle::low).toList(),
        c.stream().map(Candle::close).toList(),
        ATR_PERIOD);
  }

  /**
   * Whether the account's own market filter, if it uses one, allows new entries on the last bar.
   */
  boolean marketAllowsEntries(Account a) {
    String source = provider.name();
    return !a.regimeFilter()
        || reader.latestDate(source, Interval.DAY).map(d -> regimeAllows(source, d)).orElse(false);
  }

  /** Nifty 50 above its 200-session average on {@code d}; false without enough history. */
  private boolean regimeAllows(String source, LocalDate d) {
    return reader
        .index(source, Interval.DAY, screener.benchmark(), d, REGIME_AVERAGE)
        .filter(b -> b.candles().size() == REGIME_AVERAGE && d.equals(b.lastDate()))
        .map(b -> {
          List<BigDecimal> closes = b.candles().stream().map(Candle::close).toList();
          return closes
                  .get(closes.size() - 1)
                  .compareTo(Indicators.sma(closes, REGIME_AVERAGE).orElseThrow())
              > 0;
        })
        .orElse(false);
  }

  /** Open positions or orders outside the live master; the one predicate every buy path uses. */
  /** OM-27: the share the scoped account would act on must have a current provider mapping. */
  static final String MAPPING_BLOCK =
      "share has no current provider mapping; the scoped account cannot act on it";

  private boolean mappedForScope(long accountId, long instrumentId) {
    if (!scopeGuard.scoped() || !repo.paperTestEligible(accountId)) {
      return true;
    }
    return repo.hasProviderMapping(instrumentId, provider.name());
  }

  /**
   * OM-27: a fill is made only with the key the price was observed under, and only while that key
   * is still the share's current key. A replacement during the provider fetch, a blank key, or no
   * observed key at all fails closed for a scoped, eligible account. The check runs under the
   * account lock and the mapping's row lock (see PaperRepository.currentProviderKey).
   */
  private boolean mappedForScope(long accountId, long instrumentId, String observedKey) {
    if (!scopeGuard.scoped() || !repo.paperTestEligible(accountId)) {
      return true;
    }
    if (observedKey == null || observedKey.isBlank()) {
      return false;
    }
    return repo.currentProviderKey(instrumentId, provider.name())
        .filter(observedKey::equals)
        .isPresent();
  }

  private boolean holdsHistoricalExposure(long accountId) {
    return !repo.historicalExposure(accountId).isEmpty();
  }

  private Optional<Long> activeShareId(String symbol) {
    return jdbc
        .sql(
            """
            select i.id from instrument_live i
            where i.exchange = :exchange and i.trading_symbol = :symbol and i.isin is not null
              and i.series in (:series)
              and i.last_seen_on = (select max(last_seen_on) from instrument_live where exchange = :exchange)
            """)
        .param("exchange", EXCHANGE)
        .param("symbol", symbol)
        .param("series", screener.series())
        .query(Long.class)
        .list()
        .stream()
        .findFirst();
  }

  /** Accounts to process on {@code d}: active, started on or before it, not processed yet. */
  public List<Account> due(LocalDate d) {
    Set<Long> held = repo.heldAccounts();
    return repo.accounts().stream()
        .filter(Account::active)
        .filter(a -> !held.contains(a.id()))
        .filter(a -> !a.startedOn().isAfter(d))
        .filter(a -> repo.lastProcessed(a.id()).map(last -> last.isBefore(d)).orElse(true))
        .toList();
  }

  public LocalDate latestCandleDate() {
    return reader
        .latestDate(provider.name(), Interval.DAY)
        .orElseThrow(() -> new IllegalStateException("no candles yet"));
  }
}
