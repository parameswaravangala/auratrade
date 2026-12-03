package com.auratrade.api;

import com.auratrade.backtest.GateRunService.ForwardDay;
import com.auratrade.backtest.GateRunService.ForwardTrade;
import com.auratrade.shadow.ShadowAccountService;
import com.auratrade.shadow.ShadowRepository;
import com.auratrade.shadow.ShadowRepository.Account;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Shadow paper accounts (ADR 0074), dev profile only like the rest of the paper API until sign-in.
 * Research-only forward tests: no orders and no approvals. Replays run in the {@code shadow-paper}
 * job; run it by hand with {@code POST /dev/jobs/shadow-paper/run}.
 */
@RestController
@Profile("dev")
@RequestMapping("/dev/shadow/accounts")
class ShadowAccountsDevController {

  private final ShadowAccountService shadows;
  private final ShadowRepository repo;

  ShadowAccountsDevController(ShadowAccountService shadows, ShadowRepository repo) {
    this.shadows = shadows;
    this.repo = repo;
  }

  record CreateRequest(
      String name,
      String strategyId,
      Map<String, BigDecimal> params,
      Integer maxHoldSessions,
      String hypothesis) {}

  /** One account with its booked results so far. */
  record Summary(
      Account account,
      int trades,
      int winners,
      BigDecimal netPnl,
      BigDecimal latestEquity,
      BigDecimal returnPct,
      int drift,
      ShadowRepository.Run lastRun) {}

  record Detail(
      Summary summary,
      List<ForwardTrade> trades,
      List<ForwardDay> equity,
      List<ShadowRepository.Drift> drift,
      List<ShadowRepository.Run> runs) {}

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  Account create(@RequestBody CreateRequest r) {
    if (r.maxHoldSessions() == null) {
      throw new IllegalArgumentException("maxHoldSessions is required");
    }
    return shadows.create(
        new ShadowAccountService.Create(
            r.name(), r.strategyId(), r.params(), r.maxHoldSessions(), r.hypothesis()));
  }

  @GetMapping
  List<Summary> list() {
    return repo.accounts().stream().map(this::summary).toList();
  }

  @GetMapping("/{id}")
  Detail detail(@PathVariable long id) {
    Account a =
        repo.account(id).orElseThrow(() -> new IllegalArgumentException("no shadow account " + id));
    return new Detail(
        summary(a), repo.trades(id), repo.equity(id), repo.drift(id), repo.runs(id, 30));
  }

  @PostMapping("/{id}/deactivate")
  Map<String, Boolean> deactivate(@PathVariable long id) {
    return Map.of("deactivated", shadows.deactivate(id));
  }

  private Summary summary(Account a) {
    List<ForwardTrade> trades = repo.trades(a.id());
    List<ForwardDay> equity = repo.equity(a.id());
    BigDecimal net =
        trades.stream().map(ForwardTrade::netPnl).reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal latest = equity.isEmpty() ? a.initialCapital() : equity.getLast().equity();
    BigDecimal returnPct =
        latest
            .subtract(a.initialCapital())
            .multiply(BigDecimal.valueOf(100))
            .divide(a.initialCapital(), 2, RoundingMode.HALF_UP);
    List<ShadowRepository.Run> runs = repo.runs(a.id(), 1);
    return new Summary(
        a,
        trades.size(),
        (int) trades.stream().filter(t -> t.netPnl().signum() > 0).count(),
        net,
        latest,
        returnPct,
        repo.drift(a.id()).size(),
        runs.isEmpty() ? null : runs.getFirst());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(DuplicateKeyException.class)
  ProblemDetail duplicate(DuplicateKeyException e) {
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.CONFLICT, "a shadow account with that name already exists");
  }
}
