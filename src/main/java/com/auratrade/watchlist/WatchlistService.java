package com.auratrade.watchlist;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.screener.ScreenerService;
import com.auratrade.selection.DiscoveryRankingService;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Adds, removes and shows watchlist items. Read-only towards trading. */
public class WatchlistService {

  /** Enough for a personal list, and keeps one read of the whole list cheap. */
  public static final int MAX_ITEMS = 200;

  public static final int MAX_NOTE = 500;

  /** Where the owner added the share from. */
  public enum Source {
    RADAR,
    STOCK_PAGE,
    OTHER
  }

  public record View(
      long accountId,
      String accountName,
      String source,
      LocalDate session,
      int count,
      int maxItems,
      Instant asOf,
      List<WatchlistView.Row> items) {}

  /** No paper account has this id. */
  public static class UnknownAccount extends IllegalArgumentException {
    UnknownAccount(long id) {
      super("no paper account has the id " + id);
    }
  }

  /** No active share has this symbol. */
  public static class UnknownShare extends IllegalArgumentException {
    UnknownShare(String symbol) {
      super("no active NSE share has the symbol " + symbol);
    }
  }

  /** The share is already on the list. */
  public static class AlreadyListed extends IllegalStateException {
    AlreadyListed(String symbol) {
      super(symbol + " is already on the watchlist");
    }
  }

  /** The list is full. */
  public static class Full extends IllegalStateException {
    Full() {
      super("the watchlist holds at most " + MAX_ITEMS + " shares; remove one first");
    }
  }

  private final WatchlistRepository repo;
  private final PaperRepository accounts;
  private final CandleSeriesReader reader;
  private final ScreenerService screener;
  private final OpportunityDiscoveryService discovery;
  private final DiscoveryRankingService rankings;
  private final LiveQuoteCache quotes;
  private final Clock clock;
  private final com.auratrade.paperbroker.PaperTestMarkers markers;

  public WatchlistService(
      WatchlistRepository repo,
      PaperRepository accounts,
      CandleSeriesReader reader,
      ScreenerService screener,
      OpportunityDiscoveryService discovery,
      DiscoveryRankingService rankings,
      LiveQuoteCache quotes,
      Clock clock,
      com.auratrade.paperbroker.PaperTestMarkers markers) {
    this.markers = markers;
    this.repo = repo;
    this.accounts = accounts;
    this.reader = reader;
    this.screener = screener;
    this.discovery = discovery;
    this.rankings = rankings;
    this.quotes = quotes;
    this.clock = clock;
  }

  /**
   * Adds a share with its latest stored close and the radar's view as they are now.
   *
   * @throws UnknownShare when no active share has the symbol
   * @throws AlreadyListed when it is already on the list
   * @throws Full when the list has {@link #MAX_ITEMS} shares
   */
  public WatchlistView.Row add(long accountId, String symbol, Source from, String note) {
    return markers.guarded(accountId, () -> add(accountId, symbol, from, note, "OWNER"));
  }

  /** As {@link #add(long, String, Source, String)}, recorded as added by the account itself. */
  WatchlistView.Row addAutomatically(long accountId, String symbol, String note) {
    return markers.guarded(accountId, () -> add(accountId, symbol, Source.RADAR, note, "AUTO"));
  }

  private WatchlistView.Row add(
      long accountId, String symbol, Source from, String note, String addedBy) {
    String key = normalise(symbol);
    String cleanNote = note == null || note.isBlank() ? null : note.strip();
    if (cleanNote != null && cleanNote.length() > MAX_NOTE) {
      throw new IllegalArgumentException("note is longer than " + MAX_NOTE + " characters");
    }
    WatchlistRepository.Watchlist list = list(accountId);
    long id = reader.shareId(key, screener.series()).orElseThrow(() -> new UnknownShare(key));
    if (repo.count(list.id()) >= MAX_ITEMS) {
      throw new Full();
    }
    String source = discovery.source();
    Optional<Series> latest =
        reader
            .latestDate(source, Interval.DAY)
            .flatMap(asOf -> series(source, asOf, 1, List.of(id)).values().stream().findFirst());
    WatchlistView.Radar radar = radar(key, id);
    WatchlistRepository.Item item =
        new WatchlistRepository.Item(
            id,
            key,
            clock.instant(),
            addedBy,
            (from == null ? Source.OTHER : from).name(),
            latest
                .map(s -> WatchlistView.date(s.candles().get(s.candles().size() - 1)))
                .orElse(null),
            latest.map(s -> s.candles().get(s.candles().size() - 1).close()).orElse(null),
            radar.score(),
            radar.tags(),
            cleanNote);
    if (!repo.add(list.id(), item)) {
      throw new AlreadyListed(key);
    }
    return WatchlistView.row(
        item,
        latest.map(Series::name).orElse(null),
        latest.map(Series::candles).orElse(List.of()),
        radar,
        WatchlistView.Live.UNAVAILABLE);
  }

  /** False when the share was not on the list. */
  public boolean remove(long accountId, long instrumentId) {
    return markers.guarded(accountId, () -> repo.remove(list(accountId).id(), instrumentId));
  }

  public View view(long accountId) {
    String accountName = account(accountId).name();
    WatchlistRepository.Watchlist list = list(accountId);
    List<WatchlistRepository.Item> items = repo.items(list.id());
    String source = discovery.source();
    Optional<LocalDate> asOf = reader.latestDate(source, Interval.DAY);
    List<Long> ids = items.stream().map(WatchlistRepository.Item::instrumentId).toList();
    Map<Long, Series> bars =
        asOf.isEmpty() || ids.isEmpty()
            ? Map.of()
            : series(source, asOf.get(), lookback(items, asOf.get()), ids);
    Map<Long, LiveQuoteCache.Quote> live =
        quotes.quotes(ids).stream()
            .collect(Collectors.toMap(LiveQuoteCache.Quote::instrumentId, Function.identity()));
    List<WatchlistView.Row> rows =
        items.stream()
            .map(item -> {
              Series s = bars.get(item.instrumentId());
              return WatchlistView.row(
                  item,
                  s == null ? null : s.name(),
                  s == null ? List.of() : s.candles(),
                  radar(item.symbol(), item.instrumentId()),
                  live(live.get(item.instrumentId())));
            })
            .toList();
    return new View(
        accountId,
        accountName,
        source,
        asOf.orElse(null),
        rows.size(),
        MAX_ITEMS,
        clock.instant(),
        rows);
  }

  private PaperRepository.Account account(long accountId) {
    return accounts.account(accountId).orElseThrow(() -> new UnknownAccount(accountId));
  }

  private WatchlistRepository.Watchlist list(long accountId) {
    account(accountId);
    return repo.forAccount(accountId, clock.instant());
  }

  /** Bars back to the earliest "added" session: calendar days always cover trading sessions. */
  private static int lookback(List<WatchlistRepository.Item> items, LocalDate asOf) {
    long days =
        items.stream()
            .map(WatchlistRepository.Item::addedSession)
            .filter(d -> d != null && !d.isAfter(asOf))
            .mapToLong(d -> ChronoUnit.DAYS.between(d, asOf))
            .max()
            .orElse(0);
    return (int) Math.min(Math.max(days + 2, 2), 3000);
  }

  private Map<Long, Series> series(String source, LocalDate asOf, int lookback, List<Long> ids) {
    Map<Long, Series> found = new HashMap<>();
    reader.forEachInstrument(
        source, Interval.DAY, asOf, lookback, ids, s -> found.put(s.instrumentId(), s));
    return found;
  }

  /** The radar's latest stored view of this share; NONE when it was not scored or is ambiguous. */
  private WatchlistView.Radar radar(String symbol, long instrumentId) {
    DiscoveryRankingService.RankLookup lookup;
    try {
      lookup =
          rankings.rank(symbol, Optional.empty(), OpportunityDiscoveryService.DEFAULT_MIN_SCORE);
    } catch (IllegalStateException ambiguous) {
      return WatchlistView.Radar.NONE;
    }
    DiscoveryRankingService.SessionRank latest = lookup.latest();
    if (latest == null
        || !latest.ranked()
        || lookup.instrumentId() == null
        || lookup.instrumentId() != instrumentId) {
      return WatchlistView.Radar.NONE;
    }
    BigDecimal score = latest.score();
    return new WatchlistView.Radar(
        latest.asOf(),
        score,
        latest.patterns() == null ? List.of() : latest.patterns(),
        latest.discoveryRank(),
        latest.discoveryRank() != null);
  }

  /** Feed prices are doubles (ADR 0066); shown only, never booked. */
  private static WatchlistView.Live live(LiveQuoteCache.Quote q) {
    if (q == null) {
      return WatchlistView.Live.UNAVAILABLE;
    }
    return new WatchlistView.Live(
        BigDecimal.valueOf(q.lastPrice()), q.stale() ? "STALE" : "LIVE", q.eventTime());
  }

  private static String normalise(String symbol) {
    if (symbol == null || symbol.isBlank()) {
      throw new IllegalArgumentException("symbol is required");
    }
    String key = symbol.strip().toUpperCase(Locale.ROOT);
    if (!key.matches("[A-Z0-9&_.-]{1,30}")) {
      throw new IllegalArgumentException("not a valid NSE symbol: " + symbol);
    }
    return key;
  }
}
