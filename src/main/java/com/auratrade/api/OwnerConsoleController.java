package com.auratrade.api;

import com.auratrade.paperbroker.AccountAccess;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.security.AppUser;
import com.auratrade.platform.security.CurrentUser;
import com.auratrade.platform.security.UserAccounts;
import com.auratrade.watchlist.WatchlistRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The owner's console (ADR 0076): every paper account at a glance and the autonomy switches. Owners
 * only (ADR 0079, security config), because it can let accounts trade on their own.
 */
@RestController
@RequestMapping("/api/v1/owner")
class OwnerConsoleController {

  private final PaperRepository paper;
  private final AutonomySwitches switches;
  private final WatchlistRepository watchlists;
  private final AccountAccess access;
  private final UserAccounts users;
  private final AuditLog auditLog;
  private final com.auratrade.shadow.ShadowRepository shadows;
  private final com.auratrade.paperbroker.AccountReset resets;
  private final com.auratrade.paperbroker.PaperScopeGuard scopeGuard;

  OwnerConsoleController(
      PaperRepository paper,
      AutonomySwitches switches,
      WatchlistRepository watchlists,
      AccountAccess access,
      UserAccounts users,
      AuditLog auditLog,
      com.auratrade.shadow.ShadowRepository shadows,
      com.auratrade.paperbroker.AccountReset resets,
      com.auratrade.paperbroker.PaperScopeGuard scopeGuard) {
    this.scopeGuard = scopeGuard;
    this.resets = resets;
    this.auditLog = auditLog;
    this.shadows = shadows;
    this.paper = paper;
    this.switches = switches;
    this.watchlists = watchlists;
    this.access = access;
    this.users = users;
  }

  /** One account on the console. Equity is the last end-of-day valuation, not live. */
  record AccountRow(
      long id,
      String name,
      String screen,
      boolean active,
      String status,
      LocalDate startedOn,
      BigDecimal initialCapital,
      BigDecimal cash,
      BigDecimal equity,
      LocalDate equitySession,
      BigDecimal returnPct,
      int positions,
      int maxPositions,
      int proposed,
      int approvedWaiting,
      int watchlist,
      boolean autonomySwitch,
      boolean autonomous,
      Long holderUserId,
      String holderUsername,
      Long clonedFrom) {}

  /**
   * A shadow account (ADR 0074), read-only here: research forward tests that trade without approval
   * and never place orders. Equity is the last booked session.
   */
  record ShadowRow(
      long id,
      String name,
      String strategyId,
      String strategyVersion,
      LocalDate startedOn,
      boolean active,
      BigDecimal initialCapital,
      BigDecimal equity,
      LocalDate equitySession,
      BigDecimal returnPct,
      int trades,
      int drift,
      String hypothesis) {}

  record Console(
      AutonomySwitches.Switch master, List<AccountRow> accounts, List<ShadowRow> shadowAccounts) {}

  record SetSwitch(Boolean enabled, String note) {}

  @GetMapping("/accounts")
  Console accounts() {
    AutonomySwitches.Switch master = switches.master();
    Map<Long, AutonomySwitches.Switch> own = switches.accounts();
    Map<Long, Long> holders = access.holders();
    Map<Long, String> names =
        users.all().stream().collect(Collectors.toMap(AppUser::id, AppUser::username));
    Map<Long, Long> clones = paper.clonedFrom();
    List<AccountRow> rows =
        paper.accounts().stream()
            .map(a ->
                row(
                    a,
                    master,
                    own,
                    holders.get(a.id()),
                    names.get(holders.get(a.id())),
                    clones.get(a.id())))
            .toList();
    return new Console(master, rows, shadowRows());
  }

  private List<ShadowRow> shadowRows() {
    return shadows.accounts().stream()
        .map(s -> {
          var days = shadows.equity(s.id());
          var last = days.isEmpty() ? null : days.get(days.size() - 1);
          BigDecimal equity = last == null ? s.initialCapital() : last.equity();
          return new ShadowRow(
              s.id(),
              s.name(),
              s.strategyId(),
              s.strategyVersion(),
              s.startedOn(),
              s.active(),
              s.initialCapital(),
              equity,
              last == null ? null : last.date(),
              equity
                  .subtract(s.initialCapital())
                  .multiply(BigDecimal.valueOf(100))
                  .divide(s.initialCapital(), 2, RoundingMode.HALF_UP),
              shadows.trades(s.id()).size(),
              shadows.drift(s.id()).size(),
              s.hypothesis());
        })
        .toList();
  }

  /** The audit log (ADR 0079), newest first; optionally one account or one actor. */
  @GetMapping("/audit")
  List<AuditLog.Entry> audit(
      @RequestParam(defaultValue = "100") int limit,
      @RequestParam(required = false) Long accountId,
      @RequestParam(required = false) String actor) {
    return auditLog.recent(limit, accountId, actor == null || actor.isBlank() ? null : actor);
  }

  @GetMapping("/autonomy/events")
  List<AutonomySwitches.Event> events() {
    return switches.events(100);
  }

  @PostMapping("/autonomy")
  AutonomySwitches.Switch setMaster(@RequestBody SetSwitch body) {
    if (required(body)) {
      scopeGuard.refuseWhileScoped("turning the master autonomy switch on");
    }
    return switches.setMaster(required(body), CurrentUser.username(), body.note());
  }

  @PostMapping("/accounts/{id}/autonomy")
  AutonomySwitches.Switch setAccount(@PathVariable long id, @RequestBody SetSwitch body) {
    if (required(body)) {
      scopeGuard.refuseWhileScoped("turning autonomy on");
    }
    return switches.setAccount(id, required(body), CurrentUser.username(), body.note());
  }

  private AccountRow row(
      Account a,
      AutonomySwitches.Switch master,
      Map<Long, AutonomySwitches.Switch> own,
      Long holderId,
      String holderName,
      Long clonedFrom) {
    List<PaperRepository.EquityPoint> curve = paper.equity(a.id());
    PaperRepository.EquityPoint last = curve.isEmpty() ? null : curve.get(curve.size() - 1);
    BigDecimal equity = last == null ? a.cash() : last.equity();
    BigDecimal returnPct =
        equity
            .subtract(a.initialCapital())
            .multiply(BigDecimal.valueOf(100))
            .divide(a.initialCapital(), 2, RoundingMode.HALF_UP);
    boolean accountOn = own.containsKey(a.id()) && own.get(a.id()).enabled();
    return new AccountRow(
        a.id(),
        a.name(),
        a.screen(),
        a.active(),
        a.status(),
        a.startedOn(),
        a.initialCapital(),
        a.cash(),
        equity,
        last == null ? null : last.date(),
        returnPct,
        paper.positions(a.id()).size(),
        a.maxPositions(),
        paper.orders(a.id(), "PROPOSED", 500).size(),
        paper.orders(a.id(), "APPROVED", 500).size(),
        watchlists.countForAccount(a.id()),
        accountOn,
        accountOn && master.enabled(),
        holderId,
        holderName,
        clonedFrom);
  }

  private static boolean required(SetSwitch body) {
    if (body == null || body.enabled() == null) {
      throw new IllegalArgumentException("say whether the switch is on: {\"enabled\": true}");
    }
    return body.enabled();
  }

  /** Account switches are locked off while the platform switch is off. */
  record ResetRequest(String reason) {}

  /**
   * Resets an account's portfolio (ADR 0085): its orders, positions, trades and equity are archived
   * and removed, cash returns to the initial capital, and it starts again from today's session (or
   * the next one). 409 while the paper job runs or for a CLOSING or CLOSED account.
   */
  @PostMapping("/accounts/{id}/reset")
  com.auratrade.paperbroker.AccountReset.Reset reset(
      @PathVariable long id, @RequestBody ResetRequest body) {
    scopeGuard.refuseWhileScoped("account reset");
    return resets.reset(
        id,
        body == null ? null : body.reason(),
        CurrentUser.username(),
        CurrentUser.require().id());
  }

  /** OM-27: the owner's note for a paper-test grant or revocation (required, non-blank). */
  record PaperTestNote(String note) {}

  /**
   * OM-27: grants the dedicated paper-test eligibility marker to an account (owner only, audited).
   * The marker is required by every scoped path; nothing is granted by default.
   */
  @PostMapping("/accounts/{id}/paper-test/grant")
  java.util.Map<String, Object> grantPaperTest(
      @PathVariable long id, @RequestBody PaperTestNote body) {
    String note = requiredNote(body);
    if (paper.account(id).isEmpty()) {
      throw new IllegalArgumentException("no paper account " + id);
    }
    paper.grantPaperTest(id, CurrentUser.username(), note);
    auditLog.record(
        CurrentUser.username(),
        "PAPER_TEST_GRANTED",
        "paper_account",
        id,
        id,
        java.util.Map.of("note", note));
    return java.util.Map.of("accountId", id, "eligible", paper.paperTestEligible(id));
  }

  /**
   * OM-27: revokes the paper-test marker. This is also the abort: every scoped path refuses the
   * account at once, and the job refuses before its lease. Owner only, audited.
   */
  @PostMapping("/accounts/{id}/paper-test/revoke")
  java.util.Map<String, Object> revokePaperTest(
      @PathVariable long id, @RequestBody PaperTestNote body) {
    String note = requiredNote(body);
    paper.revokePaperTest(id, CurrentUser.username(), note);
    auditLog.record(
        CurrentUser.username(),
        "PAPER_TEST_REVOKED",
        "paper_account",
        id,
        id,
        java.util.Map.of("note", note));
    return java.util.Map.of("accountId", id, "eligible", paper.paperTestEligible(id));
  }

  private static String requiredNote(PaperTestNote body) {
    if (body == null || body.note() == null || body.note().isBlank()) {
      throw new IllegalArgumentException("say why (note is required)");
    }
    return body.note().strip();
  }

  /** Earlier resets of an account, newest first, without the archived rows. */
  @GetMapping("/accounts/{id}/resets")
  List<com.auratrade.paperbroker.AccountReset.Reset> resets(@PathVariable long id) {
    return resets.resets(id);
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail conflict(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    HttpStatus status =
        e.getMessage() != null && e.getMessage().startsWith("no paper account")
            ? HttpStatus.NOT_FOUND
            : HttpStatus.BAD_REQUEST;
    return ProblemDetail.forStatusAndDetail(status, e.getMessage());
  }
}
