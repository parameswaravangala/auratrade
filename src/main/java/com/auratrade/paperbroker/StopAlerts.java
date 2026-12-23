package com.auratrade.paperbroker;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.notifications.NotificationKind;
import com.auratrade.platform.notifications.Notifications;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells people when a held paper share trades at or below its stop, once per account, share and
 * session. It only writes the notification: the paper job still proposes the sale after the close.
 */
class StopAlerts {

  private static final DateTimeFormatter WHEN =
      DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH).withZone(MarketZones.IST);
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

  record Held(
      long accountId,
      String account,
      Long holder,
      long instrumentId,
      String symbol,
      BigDecimal stop,
      LocalDate entered) {}

  /** The price that reached the stop, its session and how to say it. */
  record Breach(LocalDate session, BigDecimal price, String text) {}

  private final JdbcClient jdbc;
  private final PaperRepository repo;
  private final LiveQuoteCache quotes;
  private final CandleSeriesReader candles;
  private final MarketDataProvider provider;
  private final TradingCalendar calendar;
  private final Notifications notifications;
  private final TransactionTemplate tx;
  private final Clock clock;

  StopAlerts(
      JdbcClient jdbc,
      PaperRepository repo,
      LiveQuoteCache quotes,
      CandleSeriesReader candles,
      MarketDataProvider provider,
      TradingCalendar calendar,
      Notifications notifications,
      TransactionTemplate tx,
      Clock clock) {
    this.jdbc = jdbc;
    this.repo = repo;
    this.quotes = quotes;
    this.candles = candles;
    this.provider = provider;
    this.calendar = calendar;
    this.notifications = notifications;
    this.tx = tx;
    this.clock = clock;
  }

  /** Checks every holding of the active accounts; returns how many alerts were written. */
  int check() {
    List<Held> held = held();
    if (held.isEmpty()) {
      return 0;
    }
    List<Long> ids = held.stream().map(Held::instrumentId).distinct().toList();
    Map<Long, LiveQuoteCache.Quote> live = new HashMap<>();
    quotes.quotes(ids).forEach(q -> live.put(q.instrumentId(), q));
    Map<Long, Candle> last = new HashMap<>();
    candles.forEachInstrument(
        provider.name(),
        Interval.DAY,
        LocalDate.ofInstant(clock.instant(), MarketZones.IST),
        1,
        ids,
        s -> last.put(s.instrumentId(), s.candles().getLast()));
    int sent = 0;
    for (Held h : held) {
      var breach =
          breach(h, live.get(h.instrumentId()), last.get(h.instrumentId()), this::tradingDay);
      if (breach.isPresent() && Boolean.TRUE.equals(tx.execute(s -> alert(h, breach.get())))) {
        sent++;
      }
    }
    return sent;
  }

  /**
   * The stored daily bar decides for its session (its low, as the paper job does); a live price
   * decides for a newer session. As in the job, the entry session itself does not count.
   */
  static Optional<Breach> breach(
      Held h,
      LiveQuoteCache.Quote quote,
      Candle bar,
      java.util.function.Predicate<LocalDate> tradingDay) {
    if (quote != null) {
      LocalDate session = LocalDate.ofInstant(quote.eventTime(), MarketZones.IST);
      if (session.isAfter(h.entered())
          && (bar == null || session.isAfter(bar.tradingDate()))
          && tradingDay.test(session)) {
        BigDecimal price = BigDecimal.valueOf(quote.lastPrice());
        return price.signum() > 0 && price.compareTo(h.stop()) <= 0
            ? Optional.of(
                new Breach(
                    session,
                    price,
                    "is at " + rupees(price) + " (" + WHEN.format(quote.eventTime()) + " IST)"))
            : Optional.empty();
      }
    }
    if (bar != null
        && bar.tradingDate().isAfter(h.entered())
        && bar.low().compareTo(h.stop()) <= 0) {
      return Optional.of(
          new Breach(
              bar.tradingDate(),
              bar.low(),
              "fell to " + rupees(bar.low()) + " on " + DAY.format(bar.tradingDate())));
    }
    return Optional.empty();
  }

  private boolean alert(Held h, Breach b) {
    int first =
        jdbc.sql(
                """
                insert into paper_stop_alert
                    (account_id, instrument_id, session, price, stop_price, alerted_at)
                values (:a, :i, :s, :p, :stop, :t)
                on conflict do nothing
                """)
            .param("a", h.accountId())
            .param("i", h.instrumentId())
            .param("s", b.session())
            .param("p", b.price())
            .param("stop", h.stop())
            .param("t", Timestamp.from(clock.instant()))
            .update();
    if (first == 0) {
      return false;
    }
    String message =
        h.symbol()
            + " in "
            + h.account()
            + " "
            + b.text()
            + ". Its stop is "
            + rupees(h.stop())
            + ". "
            + (repo.openReview(h.accountId(), h.instrumentId()).isPresent()
                ? "The fall may be a split or bonus, so nothing is sold until you review it."
                : "Check the Decision Desk after the evening run for the sell order.");
    for (long user : recipients(h)) {
      notifications.notify(
          user,
          NotificationKind.HOLDING_BELOW_STOP,
          message,
          "/v2/decision-desk?account=" + h.accountId());
    }
    return true;
  }

  private List<Held> held() {
    return jdbc.sql(
            """
            select a.id, a.name, a.holder_user_id, p.instrument_id, p.symbol, p.stop_price,
                   p.entry_date
            from paper_position p join paper_account a on a.id = p.account_id
            where a.active and a.reset_hold is null
            order by a.id, p.symbol
            """)
        .query((rs, n) ->
            new Held(
                rs.getLong(1),
                rs.getString(2),
                rs.getObject(3, Long.class),
                rs.getLong(4),
                rs.getString(5),
                rs.getBigDecimal(6),
                rs.getObject(7, LocalDate.class)))
        .list();
  }

  /** The account's holder, or the owners when the platform holds it. */
  private List<Long> recipients(Held h) {
    return h.holder() != null
        ? List.of(h.holder())
        : jdbc.sql("select id from app_user where role = 'OWNER' and status = 'ACTIVE' order by id")
            .query(Long.class)
            .list();
  }

  private boolean tradingDay(LocalDate day) {
    return calendar.covers(day.getYear()) && calendar.isTradingDay(day);
  }

  private static String rupees(BigDecimal price) {
    return "\u20b9" + price.setScale(2, RoundingMode.HALF_UP).toPlainString();
  }
}
