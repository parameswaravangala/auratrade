package com.auratrade.watchlist;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.selection.DiscoveryRankingRepository;
import com.auratrade.selection.DiscoveryScorer;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Keeps an autonomous account's watchlist current from the radar (ADR 0076): after each stored
 * discovery session it adds shares that newly qualify (at most {@link #MAX_ADDS} a session, best
 * first) and drops shares it added itself once they have been off the radar for {@link
 * #DROP_AFTER_SESSIONS} sessions. It never removes a share the owner added.
 */
public class WatchlistAutoUpdate {

  public static final int MAX_ADDS = 10;
  public static final int DROP_AFTER_SESSIONS = 10;

  /** What one account's update did. */
  public record Result(long accountId, int added, int dropped, String note) {}

  private final WatchlistService watchlists;
  private final WatchlistRepository repo;
  private final PaperRepository accounts;
  private final AutonomySwitches autonomy;
  private final DiscoveryRankingRepository rankings;
  private final OpportunityDiscoveryService discovery;
  private final TradingCalendar calendar;
  private final Clock clock;

  public WatchlistAutoUpdate(
      WatchlistService watchlists,
      WatchlistRepository repo,
      PaperRepository accounts,
      AutonomySwitches autonomy,
      DiscoveryRankingRepository rankings,
      OpportunityDiscoveryService discovery,
      TradingCalendar calendar,
      Clock clock) {
    this.watchlists = watchlists;
    this.repo = repo;
    this.accounts = accounts;
    this.autonomy = autonomy;
    this.rankings = rankings;
    this.discovery = discovery;
    this.calendar = calendar;
    this.clock = clock;
  }

  /** Updates every active autonomous account for {@code session}; others are left alone. */
  public List<Result> updateAll(LocalDate session) {
    return accounts.accounts().stream()
        .filter(PaperRepository.Account::active)
        .filter(a -> autonomy.isAutonomous(a.id()))
        .map(a -> update(a.id(), session))
        .toList();
  }

  Result update(long accountId, LocalDate session) {
    String source = discovery.source();
    if (rankings.run(session, source).isEmpty()) {
      return new Result(accountId, 0, 0, "no stored radar for " + session);
    }
    var min = OpportunityDiscoveryService.DEFAULT_MIN_SCORE;
    List<DiscoveryScorer.Result> today = rankings.qualified(session, source, min, 500);
    LocalDate previous = calendar.previousTradingDay(session);
    Set<Long> yesterday =
        rankings.run(previous, source).isPresent()
            ? rankings.qualified(previous, source, min, 500).stream()
                .map(DiscoveryScorer.Result::instrumentId)
                .collect(Collectors.toSet())
            : Set.of();
    long listId = repo.forAccount(accountId, clock.instant()).id();
    List<WatchlistRepository.Item> items = repo.items(listId);
    Set<Long> listed =
        items.stream().map(WatchlistRepository.Item::instrumentId).collect(Collectors.toSet());

    int added = 0;
    for (DiscoveryScorer.Result r : today) {
      if (added >= MAX_ADDS) {
        break;
      }
      if (yesterday.contains(r.instrumentId()) || listed.contains(r.instrumentId())) {
        continue;
      }
      try {
        watchlists.addAutomatically(
            accountId,
            r.symbol(),
            "new on the radar " + session + " (score " + r.discoveryScore() + ")");
        added++;
      } catch (WatchlistService.Full full) {
        break;
      } catch (IllegalArgumentException | IllegalStateException skipped) {
        // ambiguous or no longer active symbol, or listed meanwhile: leave it
      }
    }

    int dropped = 0;
    for (WatchlistRepository.Item item : items) {
      if (!"AUTO".equals(item.addedBy())) {
        continue;
      }
      Optional<LocalDate> last = rankings.lastQualified(item.instrumentId(), source, min, session);
      int sessionsOff =
          last.map(d -> calendar.tradingDaysBetween(d, session).size() - 1)
              .orElse(Integer.MAX_VALUE);
      if (sessionsOff >= DROP_AFTER_SESSIONS && repo.remove(listId, item.instrumentId())) {
        dropped++;
      }
    }
    return new Result(accountId, added, dropped, null);
  }
}
