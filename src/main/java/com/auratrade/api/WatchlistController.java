package com.auratrade.api;

import com.auratrade.paperbroker.AccountAccess;
import com.auratrade.watchlist.WatchlistService;
import com.auratrade.watchlist.WatchlistView;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Each paper account's watchlist (ADR 0075), behind {@link AccountAccess} like the rest of the
 * paper API (ADR 0079).
 */
@RestController
@RequestMapping("/api/v1/paper/accounts/{accountId}/watchlist")
class WatchlistController {

  private final WatchlistService watchlists;
  private final AccountAccess access;
  private final com.auratrade.paperbroker.PaperScopeGuard scopeGuard;
  private final com.auratrade.paperbroker.PaperTradingService paper;

  WatchlistController(
      WatchlistService watchlists,
      AccountAccess access,
      com.auratrade.paperbroker.PaperScopeGuard scopeGuard,
      com.auratrade.paperbroker.PaperTradingService paper) {
    this.scopeGuard = scopeGuard;
    this.paper = paper;
    this.watchlists = watchlists;
    this.access = access;
  }

  record AddItem(String symbol, WatchlistService.Source from, String note) {}

  @GetMapping
  WatchlistService.View view(@PathVariable long accountId) {
    access.require(accountId, AccountAccess.Action.VIEW);
    return watchlists.view(accountId);
  }

  @PostMapping("/items")
  @ResponseStatus(HttpStatus.CREATED)
  WatchlistView.Row add(@PathVariable long accountId, @RequestBody AddItem body) {
    access.require(accountId, AccountAccess.Action.EDIT);
    scopeGuard.refuseOutsideScope(
        accountId, () -> paper.paperTestEligible(accountId), "watchlist add");
    return watchlists.add(accountId, body.symbol(), body.from(), body.note());
  }

  @DeleteMapping("/items/{instrumentId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void remove(@PathVariable long accountId, @PathVariable long instrumentId) {
    access.require(accountId, AccountAccess.Action.EDIT);
    scopeGuard.refuseOutsideScope(
        accountId, () -> paper.paperTestEligible(accountId), "watchlist remove");
    if (!watchlists.remove(accountId, instrumentId)) {
      throw new NotListed();
    }
  }

  static class NotListed extends RuntimeException {
    NotListed() {
      super("that share is not on this account's watchlist");
    }
  }

  @ExceptionHandler({WatchlistService.UnknownAccount.class, WatchlistService.UnknownShare.class})
  ProblemDetail notFound(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
  }

  @ExceptionHandler(NotListed.class)
  ProblemDetail notListed(NotListed e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
  }

  @ExceptionHandler({WatchlistService.AlreadyListed.class, WatchlistService.Full.class})
  ProblemDetail conflict(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  /** OM-27: a watchlist add outside the paper-test scope is a conflict, not a server error. */
  @ExceptionHandler(com.auratrade.paperbroker.PaperScopeGuard.PaperScopeRefusedException.class)
  ProblemDetail scopeRefused(RuntimeException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }
}
