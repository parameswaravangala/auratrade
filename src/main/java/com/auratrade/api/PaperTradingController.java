package com.auratrade.api;

import com.auratrade.paperbroker.AccountAccess;
import com.auratrade.paperbroker.AccountCloning;
import com.auratrade.paperbroker.AccountLifecycle;
import com.auratrade.paperbroker.AccountSettings;
import com.auratrade.paperbroker.AccountSettingsService;
import com.auratrade.paperbroker.DecisionBrief;
import com.auratrade.paperbroker.DecisionBriefService;
import com.auratrade.paperbroker.HoldingSuggestionService;
import com.auratrade.paperbroker.PaperActivityHealth;
import com.auratrade.paperbroker.PaperLiveValuationService;
import com.auratrade.paperbroker.PaperPerformance;
import com.auratrade.paperbroker.PaperPerformanceService;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.paperbroker.PaperTradingService;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.security.CurrentUser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Paper trading API (ADR 0024). Every profile since sign-in exists (ADR 0079): each account-scoped
 * call goes through {@link AccountAccess} (owner: every account; account user: only accounts they
 * hold; anything else 404). The UI is meant to use these endpoints.
 */
@RestController
@RequestMapping("/api/v1/paper")
class PaperTradingController {

  private final PaperTradingService paper;
  private final PaperRepository repo;
  private final PaperLiveValuationService liveValuation;
  private final DecisionBriefService briefs;
  private final HoldingSuggestionService suggestions;
  private final PaperPerformanceService performance;
  private final AccountAccess access;
  private final AutonomySwitches switches;
  private final AuditLog auditLog;
  private final AccountLifecycle lifecycle;
  private final AccountSettingsService settingsService;
  private final AccountCloning cloning;
  private final PaperActivityHealth activityHealth;
  private final PaperScopeGuard scopeGuard;

  PaperTradingController(
      PaperTradingService paper,
      PaperRepository repo,
      PaperLiveValuationService liveValuation,
      DecisionBriefService briefs,
      HoldingSuggestionService suggestions,
      PaperPerformanceService performance,
      AccountAccess access,
      AutonomySwitches switches,
      AuditLog auditLog,
      AccountLifecycle lifecycle,
      AccountSettingsService settingsService,
      AccountCloning cloning,
      PaperActivityHealth activityHealth,
      PaperScopeGuard scopeGuard) {
    this.scopeGuard = scopeGuard;
    this.activityHealth = activityHealth;
    this.cloning = cloning;
    this.settingsService = settingsService;
    this.auditLog = auditLog;
    this.lifecycle = lifecycle;
    this.paper = paper;
    this.repo = repo;
    this.liveValuation = liveValuation;
    this.briefs = briefs;
    this.suggestions = suggestions;
    this.performance = performance;
    this.access = access;
    this.switches = switches;
  }

  /** Percentages are entered as percent: riskPct 1 means 1% of equity per trade. */
  record OpenAccount(
      String name,
      String screen,
      BigDecimal capital,
      Integer maxPositions,
      BigDecimal riskPct,
      BigDecimal maxPositionPct,
      BigDecimal atrMultiple,
      Integer maxHold,
      Boolean regime,
      Integer slippageBps,
      String goLiveCriteria,
      LocalDate startOn) {}

  /** Defaults are the relative-strength settings that held up out of sample (ADR 0023). */
  @PostMapping("/accounts")
  @ResponseStatus(HttpStatus.CREATED)
  Account open(@RequestBody OpenAccount r) {
    scopeGuard.refuseWhileScoped("opening an account");
    return paper.open(
        new Account(
            0,
            r.name(),
            r.screen() == null ? "relative-strength-leaders" : r.screen(),
            r.capital() == null ? new BigDecimal("1000000") : r.capital(),
            r.capital() == null ? new BigDecimal("1000000") : r.capital(),
            r.maxPositions() == null ? 10 : r.maxPositions(),
            (r.riskPct() == null ? BigDecimal.ONE : r.riskPct()).movePointLeft(2),
            (r.maxPositionPct() == null ? BigDecimal.valueOf(20) : r.maxPositionPct())
                .movePointLeft(2),
            r.atrMultiple() == null ? BigDecimal.valueOf(3) : r.atrMultiple(),
            r.maxHold() == null ? 120 : r.maxHold(),
            r.regime() == null || r.regime(),
            r.slippageBps() == null ? 5 : r.slippageBps(),
            r.goLiveCriteria(),
            r.startOn() == null ? paper.latestCandleDate() : r.startOn(),
            true,
            "ACTIVE"));
  }

  @GetMapping("/accounts")
  List<Account> accounts() {
    return access.visible(repo.accounts());
  }

  record AccountView(
      Account account,
      List<PaperRepository.Position> positions,
      List<PaperRepository.Order> proposed,
      List<PaperRepository.EquityPoint> equity) {}

  @GetMapping("/accounts/{id}")
  AccountView account(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    return new AccountView(
        repo.account(id).orElseThrow(() -> new IllegalArgumentException("no account " + id)),
        repo.positions(id),
        repo.orders(id, "PROPOSED", 100),
        repo.equity(id));
  }

  /** Read-only tick-marked holdings; incomplete or stale quotes never produce aggregate P&L. */
  @GetMapping("/accounts/{id}/live-valuation")
  PaperLiveValuationService.PortfolioValuation liveValuation(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    repo.account(id).orElseThrow(() -> new IllegalArgumentException("no account " + id));
    return liveValuation.value(id);
  }

  /**
   * The morning brief: batch totals if every proposal is approved, order size against traded value,
   * and distance to stop per holding (B-045, B-052). Read-only; estimates from the signal-day
   * close.
   */
  @GetMapping("/accounts/{id}/decision-brief")
  DecisionBrief.Brief decisionBrief(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    return briefs.brief(id);
  }

  /** Add, hold, reduce, exit or review, per holding, from news, price and limits. Read-only. */
  @GetMapping("/accounts/{id}/suggestions")
  HoldingSuggestionService.View suggestions(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    return suggestions.view(id);
  }

  /** Equity against Nifty 50, drawdowns, trade statistics and go-live progress (B-046). */
  @GetMapping("/accounts/{id}/performance")
  PaperPerformance.Performance performance(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    return performance.performance(id);
  }

  @GetMapping("/accounts/{id}/orders")
  List<PaperRepository.Order> orders(
      @PathVariable long id,
      @RequestParam(required = false) String status,
      @RequestParam(defaultValue = "100") int limit) {
    access.require(id, AccountAccess.Action.VIEW);
    return repo.orders(id, status, Math.min(limit, 500));
  }

  @GetMapping("/accounts/{id}/trades")
  List<PaperLiveValuationService.ClosedTradeValuation> trades(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    return liveValuation.history(id);
  }

  /** Point-in-time entry evidence for BUY proposals, linked to closed trades when available. */
  @GetMapping("/accounts/{id}/signal-snapshots")
  List<PaperRepository.SignalSnapshot> signalSnapshots(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    return repo.signalSnapshots(id);
  }

  /**
   * What a manual paper BUY would be (ADR 0081): suggested size, ATR stop, fill date, blockers and
   * warnings. Changes nothing.
   */
  @GetMapping("/accounts/{id}/manual-buy")
  PaperTradingService.ManualBuyPreview manualBuyPreview(
      @PathVariable long id, @RequestParam(required = false) String symbol) {
    access.require(id, AccountAccess.Action.VIEW);
    if (symbol == null || symbol.isBlank()) {
      throw new IllegalArgumentException("say which symbol");
    }
    return paper.previewManualBuy(id, symbol);
  }

  /**
   * A manual paper BUY by the holder or the owner: approved at once, fills at the next open. Paper
   * only. The buyer is the signed-in user (ADR 0079); a "by" in the body is ignored.
   */
  record ManualBuy(String symbol, Long quantity, BigDecimal limitPrice, String note) {}

  @PostMapping(path = "/accounts/{id}/manual-buy", consumes = MediaType.APPLICATION_JSON_VALUE)
  PaperRepository.Order manualBuy(@PathVariable long id, @RequestBody ManualBuy b) {
    access.require(id, AccountAccess.Action.DECIDE);
    scopeGuard.refuseWhileScoped("manual buy");
    if (b == null || b.quantity() == null) {
      throw new IllegalArgumentException("say how many shares");
    }
    return paper.placeManualBuy(
        id, b.symbol(), b.quantity(), b.limitPrice(), CurrentUser.username(), b.note());
  }

  /**
   * @param quantity optional, BUY only: 1 up to the proposed quantity
   * @param limitPrice optional: most to pay on a BUY, least to accept on a SELL
   */
  record Decision(String note, Long quantity, BigDecimal limitPrice, Long strategyRunId) {}

  @GetMapping("/orders/{id}/strategy-plans")
  List<PaperTradingService.PlanChoice> strategyPlans(@PathVariable long id) {
    access.requireOrder(id, AccountAccess.Action.DECIDE);
    return paper.strategyChoices(id);
  }

  @PostMapping("/orders/{id}/approve")
  PaperRepository.Order approve(@PathVariable long id, @RequestBody Decision d) {
    access.requireOrder(id, AccountAccess.Action.DECIDE);
    scopeGuard.refuseOutsideScope(
        orderAccount(id), () -> paper.paperTestEligible(orderAccount(id)), "decision");
    return paper.decide(
        id,
        true,
        CurrentUser.username(),
        d.note(),
        d.quantity(),
        d.limitPrice(),
        d.strategyRunId());
  }

  @PostMapping("/orders/{id}/reject")
  PaperRepository.Order reject(@PathVariable long id, @RequestBody Decision d) {
    access.requireOrder(id, AccountAccess.Action.DECIDE);
    scopeGuard.refuseOutsideScope(
        orderAccount(id), () -> paper.paperTestEligible(orderAccount(id)), "decision");
    return paper.decide(
        id,
        false,
        CurrentUser.username(),
        d.note(),
        d.quantity(),
        d.limitPrice(),
        d.strategyRunId());
  }

  record BulkDecision(List<Long> orderIds, boolean approve, String note) {}

  /** Same decision for several orders, each on its own; always 200 with one outcome per order. */
  @PostMapping("/orders/decide")
  List<PaperTradingService.Outcome> decideAll(@RequestBody BulkDecision d) {
    if (d.orderIds() != null) {
      d.orderIds().forEach(o -> access.requireOrder(o, AccountAccess.Action.DECIDE));
      d.orderIds()
          .forEach(o ->
              scopeGuard.refuseOutsideScope(
                  orderAccount(o), () -> paper.paperTestEligible(orderAccount(o)), "decision"));
    }
    return paper.decideAll(d.orderIds(), d.approve(), CurrentUser.username(), d.note());
  }

  /** Possible corporate actions on held positions, newest first; status OPEN or RESOLVED. */
  @GetMapping("/accounts/{id}/reviews")
  List<PaperRepository.Review> reviews(
      @PathVariable long id, @RequestParam(required = false) String status) {
    access.require(id, AccountAccess.Action.VIEW);
    return repo.reviews(id, status);
  }

  /**
   * @param resolution NO_CORPORATE_ACTION or ADJUSTED
   * @param factor shares multiplier for ADJUSTED (2 for a 1:1 bonus or a 1:2 split), else null
   */
  record Resolve(String note, String resolution, BigDecimal factor) {}

  @PostMapping("/reviews/{id}/resolve")
  PaperRepository.Review resolve(@PathVariable long id, @RequestBody Resolve r) {
    access.requireReview(id, AccountAccess.Action.DECIDE);
    scopeGuard.refuseOutsideScope(
        reviewAccount(id), () -> paper.paperTestEligible(reviewAccount(id)), "review");
    return paper.resolveReview(id, r.resolution(), r.factor(), CurrentUser.username(), r.note());
  }

  /** Dev: process one session for one account now, for example to start on the latest data. */
  @PostMapping("/accounts/{id}/process")
  PaperTradingService.SessionResult process(
      @PathVariable long id, @RequestParam LocalDate session) {
    access.require(id, AccountAccess.Action.EDIT);
    scopeGuard.refuseOutsideScope(id, () -> paper.paperTestEligible(id), "processing");
    return paper.process(id, session);
  }

  /**
   * Everything recorded about this account in the audit log (ADR 0079), newest first, including
   * what the owner did on it, so its holder sees it.
   */
  @GetMapping("/accounts/{id}/history")
  List<AuditLog.Entry> history(
      @PathVariable long id, @RequestParam(defaultValue = "50") int limit) {
    access.require(id, AccountAccess.Action.VIEW);
    return auditLog.recent(limit, id, null);
  }

  record SessionActivity(
      LocalDate session,
      List<AuditLog.Entry> events,
      List<PaperRepository.Order> orders,
      List<PaperRepository.Order> linkedOrders,
      PaperActivityHealth.Status health) {}

  @GetMapping("/accounts/{id}/activity")
  SessionActivity activity(@PathVariable long id, @RequestParam(required = false) String session) {
    access.require(id, AccountAccess.Action.VIEW);
    LocalDate date;
    try {
      if (session == null) {
        throw new IllegalArgumentException("Specify the session as YYYY-MM-DD");
      }
      date = LocalDate.parse(session);
    } catch (java.time.format.DateTimeParseException invalid) {
      throw new IllegalArgumentException("Specify the session as YYYY-MM-DD", invalid);
    }
    List<AuditLog.Entry> events = auditLog.paperActivity(id, date);
    List<Long> linkedIds =
        events.stream()
            .filter(event -> "PAPER_EVALUATED".equals(event.action()))
            .map(event -> event.details().get("entryOrders"))
            .filter(List.class::isInstance)
            .flatMap(value -> ((List<?>) value).stream())
            .filter(Number.class::isInstance)
            .map(value -> ((Number) value).longValue())
            .distinct()
            .toList();
    return new SessionActivity(
        date,
        events,
        repo.activityOrders(id, date),
        repo.linkedActivityOrders(id, date, linkedIds),
        activityHealth.read(id));
  }

  /** Current settings version, every version, and the screens an account may run. */
  record SettingsView(
      int currentVersion,
      List<AccountSettings.Version> versions,
      List<com.auratrade.screener.ScreenerService.ScreenInfo> screens) {}

  /** Settings versions (ADR 0079 slice 5), oldest first. */
  @GetMapping("/accounts/{id}/settings")
  SettingsView settings(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    List<AccountSettings.Version> versions = settingsService.versions(id);
    return new SettingsView(
        versions.isEmpty() ? 0 : versions.getLast().version(), versions, settingsService.screens());
  }

  /**
   * A new settings version for this account only, effective from the next trading session. A reason
   * is required. Changing trading settings restarts the go-live clock.
   */
  @PostMapping("/accounts/{id}/settings")
  AccountSettings.Version editSettings(
      @PathVariable long id, @RequestBody AccountSettingsService.Edit body) {
    access.require(id, AccountAccess.Action.EDIT);
    scopeGuard.refuseOutsideScope(id, () -> paper.paperTestEligible(id), "settings change");
    return settingsService.edit(id, body, CurrentUser.username());
  }

  /**
   * Owner only: a new account from this one's current settings with some changed, for a
   * side-by-side comparison (ADR 0079 slice 6).
   */
  @PostMapping("/accounts/{id}/clone")
  @ResponseStatus(HttpStatus.CREATED)
  Account cloneAccount(@PathVariable long id, @RequestBody AccountCloning.Request body) {
    access.require(id, AccountAccess.Action.VIEW);
    scopeGuard.refuseWhileScoped("cloning an account");
    return cloning.cloneAccount(id, body, CurrentUser.username());
  }

  record SetStatus(String status, String note) {}

  /**
   * Pause, resume or close the account (ADR 0079 slice 4): ACTIVE, PAUSED or CLOSING; the paper job
   * makes a closing account CLOSED once nothing is held. 409 for a transition that is not allowed.
   */
  @PostMapping("/accounts/{id}/status")
  Account setStatus(@PathVariable long id, @RequestBody SetStatus body) {
    access.require(id, AccountAccess.Action.EDIT);
    if (body == null) {
      throw new IllegalArgumentException("say the status");
    }
    // Pausing is always allowed (safety); any other change on an account outside the scope is not.
    if (!"PAUSED".equals(body.status())) {
      scopeGuard.refuseOutsideScope(id, () -> paper.paperTestEligible(id), "status change");
    }
    return lifecycle.change(
        id, body.status(), CurrentUser.username(), CurrentUser.require().id(), body.note());
  }

  /** Status changes, newest first. */
  @GetMapping("/accounts/{id}/status-events")
  List<PaperRepository.StatusEvent> statusEvents(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    return repo.statusEvents(id);
  }

  /**
   * This account's autonomy (ADR 0076, 0079): its own switch, the platform switch, and the result.
   */
  record AccountAutonomy(boolean platformEnabled, boolean accountEnabled, boolean autonomous) {}

  record SetAutonomy(Boolean enabled, String note) {}

  @GetMapping("/accounts/{id}/autonomy")
  AccountAutonomy autonomy(@PathVariable long id) {
    access.require(id, AccountAccess.Action.VIEW);
    return autonomyOf(id);
  }

  /**
   * The holder (or the owner) turns this account's autonomy on or off. Refused (409) while the
   * platform switch is off: account switches are locked off then.
   */
  @PostMapping("/accounts/{id}/autonomy")
  AccountAutonomy setAutonomy(@PathVariable long id, @RequestBody SetAutonomy body) {
    access.require(id, AccountAccess.Action.AUTONOMY);
    if (body == null || body.enabled() == null) {
      throw new IllegalArgumentException("say enabled true or false");
    }
    // Turning autonomy off is always allowed; turning it on is refused while the scope is on.
    if (body.enabled()) {
      scopeGuard.refuseWhileScoped("turning autonomy on");
    }
    switches.setAccount(id, body.enabled(), CurrentUser.username(), body.note());
    return autonomyOf(id);
  }

  private long orderAccount(long orderId) {
    return repo.order(orderId).orElseThrow().accountId();
  }

  private long reviewAccount(long reviewId) {
    return repo.review(reviewId).orElseThrow().accountId();
  }

  private AccountAutonomy autonomyOf(long id) {
    AutonomySwitches.Switch own = switches.accounts().get(id);
    return new AccountAutonomy(
        switches.master().enabled(), own != null && own.enabled(), switches.isAutonomous(id));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail conflict(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }
}
