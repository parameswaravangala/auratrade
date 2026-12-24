package com.auratrade.paperbroker;

import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.HoldingAdvice.Action;
import com.auratrade.paperbroker.HoldingAdvice.Advice;
import com.auratrade.paperbroker.HoldingAdvice.Holding;
import com.auratrade.paperbroker.HoldingAdvice.Portfolio;
import com.auratrade.paperbroker.HoldingAdvice.Story;
import com.auratrade.paperbroker.PaperLiveValuationService.PositionValuation;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.Order;
import com.auratrade.paperbroker.PaperRepository.Position;
import com.auratrade.platform.news.CorrectedNews;
import com.auratrade.platform.notifications.NotificationKind;
import com.auratrade.platform.notifications.Notifications;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.MathContext;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Suggestions for the shares an account holds: news by company, today's price and the account's own
 * cash, risk and size limits ({@link HoldingAdvice}). It reads; the only things it writes are the
 * record of a changed suggestion and a warning. It never creates an order.
 */
public class HoldingSuggestionService {
  /** Long enough to carry news over a weekend with a holiday. */
  private static final Duration NEWS_WINDOW = Duration.ofDays(4);

  private static final int BARS = DecisionBrief.LIQUIDITY_SESSIONS + 1;

  public record Suggestion(
      long instrumentId,
      String symbol,
      String action,
      long quantity,
      long held,
      BigDecimal price,
      boolean live,
      BigDecimal dayChange,
      String reason,
      String headline,
      String link,
      String source,
      Instant newsAt) {}

  /**
   * @param newsReceivedAt when news by company last arrived, or null if it never has
   */
  public record View(
      long accountId, Instant asOf, Instant newsReceivedAt, List<Suggestion> suggestions) {}

  private final JdbcClient jdbc;
  private final PaperRepository repo;
  private final PaperLiveValuationService valuations;
  private final PaperTradingService trading;
  private final LiveQuoteCache quotes;
  private final CandleSeriesReader candles;
  private final MarketDataProvider provider;
  private final TradingCalendar calendar;
  private final CostModel costs;
  private final Notifications notifications;
  private final TransactionTemplate tx;
  private final Clock clock;

  HoldingSuggestionService(
      JdbcClient jdbc,
      PaperRepository repo,
      PaperLiveValuationService valuations,
      PaperTradingService trading,
      LiveQuoteCache quotes,
      CandleSeriesReader candles,
      MarketDataProvider provider,
      TradingCalendar calendar,
      CostModel costs,
      Notifications notifications,
      TransactionTemplate tx,
      Clock clock) {
    this.jdbc = jdbc;
    this.repo = repo;
    this.valuations = valuations;
    this.trading = trading;
    this.quotes = quotes;
    this.candles = candles;
    this.provider = provider;
    this.calendar = calendar;
    this.costs = costs;
    this.notifications = notifications;
    this.tx = tx;
    this.clock = clock;
  }

  public View view(long accountId) {
    Account account =
        repo.account(accountId)
            .orElseThrow(() -> new IllegalArgumentException("no account " + accountId));
    Instant now = clock.instant();
    Instant received =
        jdbc.sql("select max(received_at) from omega_share_news")
            .query((rs, n) -> rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant())
            .list()
            .getFirst();
    return new View(accountId, now, received, suggest(account, now));
  }

  private List<Suggestion> suggest(Account account, Instant now) {
    List<Position> positions = repo.positions(account.id());
    if (positions.isEmpty()) {
      return List.of();
    }
    List<Long> ids = positions.stream().map(Position::instrumentId).toList();
    Map<Long, PositionValuation> values =
        valuations.value(account.id()).holdings().stream()
            .collect(Collectors.toMap(PositionValuation::instrumentId, Function.identity()));
    Map<Long, LiveQuoteCache.Quote> live =
        quotes.quotes(ids).stream()
            .collect(Collectors.toMap(LiveQuoteCache.Quote::instrumentId, Function.identity()));
    Map<Long, List<Candle>> bars = new HashMap<>();
    LocalDate today = LocalDate.ofInstant(now, MarketZones.IST);
    candles.forEachInstrument(
        provider.name(),
        Interval.DAY,
        today,
        BARS,
        ids,
        s -> bars.put(s.instrumentId(), s.candles()));
    List<Order> waiting = new ArrayList<>(repo.orders(account.id(), "APPROVED", 100));
    waiting.addAll(repo.orders(account.id(), "PROPOSED", 100));
    Map<Long, Instant> acted = lastFills(account.id());
    Map<String, List<Story>> stories =
        stories(positions.stream().map(Position::symbol).toList(), now);
    Portfolio portfolio = portfolio(account, positions, values, waiting);
    List<Suggestion> out = new ArrayList<>();
    for (Position p : positions) {
      PositionValuation v = values.get(p.instrumentId());
      if (v == null) {
        continue; // sold between the two reads
      }
      boolean isLive = "LIVE".equals(v.markBasis());
      List<Candle> history = bars.getOrDefault(p.instrumentId(), List.of());
      BigDecimal before = previousClose(history, today);
      BigDecimal change =
          !isLive || before == null || before.signum() <= 0
              ? null
              : v.markPrice().divide(before, MathContext.DECIMAL64).subtract(BigDecimal.ONE);
      var breach =
          StopAlerts.breach(
              new StopAlerts.Held(
                  account.id(),
                  account.name(),
                  null,
                  p.instrumentId(),
                  p.symbol(),
                  p.stopPrice(),
                  p.entryDate()),
              live.get(p.instrumentId()),
              history.isEmpty() ? null : history.getLast(),
              day -> calendar.covers(day.getYear()) && calendar.isTradingDay(day));
      Advice advice =
          HoldingAdvice.advise(
              portfolio,
              new Holding(
                  p,
                  v.markPrice(),
                  isLive,
                  change,
                  HoldingAdvice.usualMove(history),
                  DecisionBrief.market(history).avgTradedValue(),
                  breach.map(StopAlerts.Breach::text).orElse(null),
                  "CORPORATE_ACTION_REVIEW".equals(v.markBasis()),
                  waitingSide(waiting, p.instrumentId()),
                  acted.get(p.instrumentId()),
                  stories.getOrDefault(p.symbol(), List.of())),
              costs);
      Story s = advice.story();
      out.add(
          new Suggestion(
              p.instrumentId(),
              p.symbol(),
              advice.action().name(),
              advice.quantity(),
              p.quantity(),
              v.markPrice(),
              isLive,
              change,
              advice.reason(),
              s == null ? null : s.headline(),
              s == null ? null : s.link(),
              s == null ? null : s.source(),
              s == null ? null : s.at()));
    }
    return out;
  }

  private Portfolio portfolio(
      Account account,
      List<Position> positions,
      Map<Long, PositionValuation> values,
      List<Order> waiting) {
    BigDecimal equity = account.cash();
    for (Position p : positions) {
      PositionValuation v = values.get(p.instrumentId());
      if (v == null || v.currentValue() == null) {
        equity = null;
        break;
      }
      equity = equity.add(v.currentValue());
    }
    BigDecimal free = account.cash();
    for (Order o : waiting) {
      BigDecimal price = o.limitPrice() != null ? o.limitPrice() : o.referencePrice();
      if ("BUY".equals(o.side())) {
        // Without a price the order's cost is unknown, so nothing counts as free.
        free =
            price == null
                ? BigDecimal.ZERO
                : free.subtract(price.multiply(BigDecimal.valueOf(o.quantityToTrade())));
      }
    }
    String blocked =
        !account.acceptsEntries()
            ? "the account is not taking new entries."
            : !trading.marketAllowsEntries(account)
                ? "the account's market filter is not allowing new entries now."
                : null;
    return new Portfolio(account, equity, free, blocked);
  }

  private static BigDecimal previousClose(List<Candle> bars, LocalDate today) {
    for (int i = bars.size() - 1; i >= 0; i--) {
      if (bars.get(i).tradingDate().isBefore(today)) {
        return bars.get(i).close();
      }
    }
    return null;
  }

  /** The side of this share's waiting order; a sale comes first. */
  private static String waitingSide(List<Order> waiting, long instrument) {
    List<String> sides =
        waiting.stream().filter(o -> o.instrumentId() == instrument).map(Order::side).toList();
    return sides.contains("SELL") ? "SELL" : sides.isEmpty() ? null : "BUY";
  }

  private Map<Long, Instant> lastFills(long accountId) {
    Map<Long, Instant> out = new HashMap<>();
    jdbc.sql(
            """
            select instrument_id, max(filled_at) from paper_order
            where account_id = :account and status = 'FILLED' and filled_at is not null
            group by instrument_id
            """)
        .param("account", accountId)
        .query(rs -> {
          out.put(rs.getLong(1), rs.getTimestamp(2).toInstant());
        });
    return out;
  }

  private Map<String, List<Story>> stories(List<String> symbols, Instant now) {
    return jdbc
        .sql(
            """
            select symbol, at, headline, link, source, effect, grave from omega_share_news n
            where symbol in (:symbols) and at > :since and at <= :now and
            """
                + CorrectedNews.NOT_CORRECTED)
        .param("symbols", symbols)
        .param("since", Timestamp.from(now.minus(NEWS_WINDOW)))
        .param("now", Timestamp.from(now))
        .query((rs, n) ->
            new Story(
                rs.getString(1),
                rs.getTimestamp(2).toInstant(),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6),
                rs.getBoolean(7)))
        .list()
        .stream()
        .collect(Collectors.groupingBy(Story::symbol));
  }

  /**
   * Records every suggestion that differs from the last one for that holding, and warns when a
   * holding newly looks at risk. Returns how many were recorded.
   */
  int record() {
    int changed = 0;
    for (Account account : repo.accounts()) {
      if (!account.active() || repo.heldAccounts().contains(account.id())) {
        continue;
      }
      for (Suggestion s : suggest(account, clock.instant())) {
        if (Boolean.TRUE.equals(tx.execute(t -> recordOne(account, s)))) {
          changed++;
        }
      }
    }
    return changed;
  }

  private boolean recordOne(Account account, Suggestion s) {
    String last =
        jdbc.sql(
                """
                select action from holding_suggestion
                where account_id = :a and instrument_id = :i and made_at >= :entered
                order by id desc limit 1
                """)
            .param("a", account.id())
            .param("i", s.instrumentId())
            .param("entered", Timestamp.from(enteredAt(account.id(), s.instrumentId())))
            .query(String.class)
            .optional()
            .orElse(null);
    if (s.action().equals(last)) {
      return false;
    }
    jdbc.sql(
            """
            insert into holding_suggestion (account_id, instrument_id, symbol, action, quantity,
                held, price, reason, headline, made_at)
            values (:a, :i, :symbol, :action, :quantity, :held, :price, :reason, :headline, :t)
            """)
        .param("a", account.id())
        .param("i", s.instrumentId())
        .param("symbol", s.symbol())
        .param("action", s.action())
        .param("quantity", s.quantity())
        .param("held", s.held())
        .param("price", s.price())
        .param("reason", s.reason())
        .param("headline", s.headline())
        .param("t", Timestamp.from(clock.instant()))
        .update();
    boolean stop = s.action().equals(Action.EXIT.name()) && s.headline() == null;
    boolean risk = s.action().equals(Action.REDUCE.name()) || s.action().equals(Action.EXIT.name());
    if (risk && !stop) { // StopAlerts already tells people about a stop
      String message =
          s.symbol()
              + " in "
              + account.name()
              + ": "
              + s.reason()
              + (s.headline() == null ? "" : " \"" + s.headline() + "\"");
      for (long user : recipients(account.id())) {
        notifications.notify(user, NotificationKind.HOLDING_AT_RISK, message, "/v2/opportunities");
      }
    }
    return true;
  }

  /**
   * The start of the day this holding was bought: an earlier holding's suggestions do not count.
   */
  private Instant enteredAt(long account, long instrument) {
    return repo.positions(account).stream()
        .filter(p -> p.instrumentId() == instrument)
        .map(p -> p.entryDate().atStartOfDay(MarketZones.IST).toInstant())
        .findFirst()
        .orElse(Instant.EPOCH);
  }

  /** The account's holder, or the owners when the platform holds it. */
  private List<Long> recipients(long account) {
    Long holder =
        jdbc.sql("select holder_user_id from paper_account where id = :a")
            .param("a", account)
            .query((rs, n) -> rs.getObject(1, Long.class))
            .list()
            .getFirst();
    return holder != null
        ? List.of(holder)
        : jdbc.sql("select id from app_user where role = 'OWNER' and status = 'ACTIVE' order by id")
            .query(Long.class)
            .list();
  }
}
