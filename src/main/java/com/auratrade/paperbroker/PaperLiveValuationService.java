package com.auratrade.paperbroker;

import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.LiveQuoteCache.Quote;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Read-only mark-to-market view; never changes paper cash, fills, stops or durable EOD equity. */
@Component
public final class PaperLiveValuationService {
  private final PaperRepository repository;
  private final LiveQuoteCache quotes;
  private final Clock clock;
  private final CandleSeriesReader candles;
  private final MarketDataProvider provider;
  private final TradingCalendar calendar;

  public PaperLiveValuationService(
      PaperRepository repository,
      LiveQuoteCache quotes,
      Clock clock,
      CandleSeriesReader candles,
      MarketDataProvider provider,
      TradingCalendar calendar) {
    this.repository = repository;
    this.quotes = quotes;
    this.clock = clock;
    this.candles = candles;
    this.provider = provider;
    this.calendar = calendar;
  }

  public PortfolioValuation value(long accountId) {
    Instant now = clock.instant();
    var local = now.atZone(MarketZones.IST);
    LocalDate today = local.toLocalDate();
    var session =
        valuationSession(today, !local.toLocalTime().isBefore(TradingCalendar.SESSION_OPEN));
    List<PaperRepository.Position> positions = repository.positions(accountId);
    List<Long> instruments =
        positions.stream().map(PaperRepository.Position::instrumentId).toList();
    List<Quote> observed = quotes.quotes(instruments);
    Map<Long, Quote> byInstrument =
        observed.stream().collect(Collectors.toMap(Quote::instrumentId, Function.identity()));
    Map<Long, List<Candle>> closeBars = new HashMap<>();
    candles.forEachInstrument(
        provider.name(),
        Interval.DAY,
        today,
        2,
        instruments,
        series -> closeBars.put(series.instrumentId(), series.candles()));
    Map<Long, PaperRepository.Review> reviews =
        positions.isEmpty()
            ? Map.of()
            : repository.reviews(accountId, "OPEN").stream()
                .collect(
                    Collectors.toMap(PaperRepository.Review::instrumentId, Function.identity()));

    Map<Long, PaperRepository.PositionPlan> plans =
        positions.isEmpty()
            ? Map.of()
            : repository.positionPlans(accountId).stream()
                .collect(
                    Collectors.toMap(
                        PaperRepository.PositionPlan::instrumentId, Function.identity()));

    List<PositionValuation> rows =
        positions.stream()
            .map(position -> {
              Quote quote = byInstrument.get(position.instrumentId());
              String freshness =
                  quote == null
                      ? "UNAVAILABLE"
                      : isLive(quote, local.toLocalDate(), now) ? "LIVE" : "STALE";
              var review = reviews.get(position.instrumentId());
              var plan = plans.get(position.instrumentId());
              boolean live = "LIVE".equals(freshness) && review == null;
              BigDecimal entry = position.entryPrice();
              BigDecimal quantity = BigDecimal.valueOf(position.quantity());
              BigDecimal invested = notional(entry, quantity).add(position.entryCosts());
              BigDecimal ltp = quote == null ? null : BigDecimal.valueOf(quote.lastPrice());
              BigDecimal marketValue = live ? notional(ltp, quantity) : null;
              BigDecimal pnl = marketValue == null ? null : marketValue.subtract(invested);
              List<Candle> history = closeBars.getOrDefault(position.instrumentId(), List.of());
              Candle close = history.isEmpty() ? null : history.getLast();
              if (close != null && close.tradingDate().isBefore(position.entryDate())) {
                close = null;
              }
              BigDecimal mark =
                  review != null
                      ? review.previousClose()
                      : live ? ltp : close == null ? null : close.close();
              String basis =
                  review != null
                      ? "CORPORATE_ACTION_REVIEW"
                      : live ? "LIVE" : close != null ? "LAST_CLOSE" : "UNAVAILABLE";
              BigDecimal currentValue = mark == null ? null : notional(mark, quantity);
              BigDecimal totalPnl = currentValue == null ? null : currentValue.subtract(invested);
              LocalDate markSession =
                  live ? today : review == null && close != null ? close.tradingDate() : null;
              boolean enteredToday =
                  session.date() != null && session.date().equals(position.entryDate());
              BigDecimal dayBasis =
                  enteredToday
                      ? invested
                      : history.stream()
                          .filter(bar -> bar.tradingDate().equals(session.previous()))
                          .map(Candle::close)
                          .findFirst()
                          .map(price -> notional(price, quantity))
                          .orElse(null);
              BigDecimal dayPnl =
                  dayBasis == null
                          || currentValue == null
                          || !java.util.Objects.equals(markSession, session.date())
                      ? null
                      : currentValue.subtract(dayBasis);
              return new PositionValuation(
                  position.instrumentId(),
                  position.symbol(),
                  position.quantity(),
                  entry,
                  invested,
                  position.stopPrice(),
                  position.entryDate(),
                  position.sessionsHeld(),
                  ltp,
                  marketValue,
                  pnl,
                  percent(pnl, invested),
                  quote == null ? null : quote.eventTime(),
                  quote == null ? null : quote.receivedAt(),
                  quote == null ? null : quote.ageMs(),
                  quote == null ? null : quote.cumulativeVolume(),
                  review != null && quote != null ? "STALE" : freshness,
                  mark,
                  basis,
                  markSession,
                  currentValue,
                  dayPnl,
                  percent(dayPnl, dayBasis),
                  totalPnl,
                  percent(totalPnl, invested),
                  plan == null ? null : plan.entryReference(),
                  plan == null ? null : plan.entryLimit(),
                  plan == null ? null : plan.entryFilledAt(),
                  plan == null ? null : plan.exitReference(),
                  plan == null ? null : plan.exitLimit(),
                  plan == null ? null : plan.exitStatus(),
                  plan == null ? null : plan.strategyTarget());
            })
            .toList();

    boolean complete =
        !rows.isEmpty() && rows.stream().allMatch(row -> "LIVE".equals(row.freshness()));
    BigDecimal totalInvested =
        rows.stream()
            .map(PositionValuation::investedValue)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal totalMarketValue =
        complete
            ? rows.stream()
                .map(PositionValuation::marketValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
            : null;
    BigDecimal totalPnl =
        complete
            ? rows.stream()
                .map(PositionValuation::unrealisedPnl)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
            : null;
    String status =
        rows.isEmpty()
            ? "NO_POSITIONS"
            : complete
                ? "LIVE"
                : rows.stream().anyMatch(row -> "LIVE".equals(row.freshness()))
                    ? "PARTIAL"
                    : "UNAVAILABLE";

    return new PortfolioValuation(
        accountId,
        status,
        now,
        rows.size(),
        (int) rows.stream().filter(row -> "LIVE".equals(row.freshness())).count(),
        totalInvested,
        totalMarketValue,
        totalPnl,
        rows);
  }

  private record ValuationSession(LocalDate date, LocalDate previous) {}

  private ValuationSession valuationSession(LocalDate today, boolean afterOpen) {
    try {
      LocalDate date =
          afterOpen && calendar.isTradingDay(today) ? today : calendar.previousTradingDay(today);
      return new ValuationSession(date, calendar.previousTradingDay(date));
    } catch (CalendarNotCoveredException unavailable) {
      return new ValuationSession(null, null);
    }
  }

  private boolean isLive(Quote quote, LocalDate today, Instant now) {
    return calendar.covers(today.getYear())
        && !quote.stale()
        && quote.eventTime().equals(quote.providerTime())
        && !quote.eventTime().isAfter(quote.receivedAt())
        && !quote.receivedAt().isAfter(now)
        && Duration.between(quote.eventTime(), now).compareTo(Duration.ofSeconds(30)) <= 0
        && quote.eventTime().atZone(MarketZones.IST).toLocalDate().equals(today)
        && calendar.isWithinSession(now)
        && calendar.isWithinSession(quote.eventTime());
  }

  private static BigDecimal notional(BigDecimal price, BigDecimal quantity) {
    return price.multiply(quantity).setScale(2, RoundingMode.HALF_UP);
  }

  private static BigDecimal percent(BigDecimal pnl, BigDecimal basis) {
    return pnl == null || basis == null || basis.signum() <= 0
        ? null
        : pnl.movePointRight(2).divide(basis, 4, RoundingMode.HALF_UP);
  }

  public List<ClosedTradeValuation> history(long accountId) {
    List<PaperRepository.Trade> trades = repository.trades(accountId);
    if (trades.isEmpty()) {
      return List.of();
    }
    Map<Long, PaperRepository.ClosedTradeEvidence> evidence =
        repository.closedTradeEvidence(accountId, provider.name()).stream()
            .collect(
                Collectors.toMap(
                    PaperRepository.ClosedTradeEvidence::tradeId, Function.identity()));
    return trades.stream().map(trade -> closedTrade(trade, evidence.get(trade.id()))).toList();
  }

  private ClosedTradeValuation closedTrade(
      PaperRepository.Trade trade, PaperRepository.ClosedTradeEvidence evidence) {
    BigDecimal quantity = BigDecimal.valueOf(trade.quantity());
    BigDecimal entryCosts = evidence == null ? null : evidence.entryCosts();
    BigDecimal entryBasis =
        entryCosts == null ? null : notional(trade.entryPrice(), quantity).add(entryCosts);
    BigDecimal dayPnl = null;
    BigDecimal dayBasis = null;
    if (trade.entryDate().equals(trade.exitDate())) {
      dayPnl = trade.netPnl();
      dayBasis = entryBasis;
    } else if (evidence != null
        && evidence.lastClose() != null
        && evidence.exitCosts() != null
        && isPriorSession(evidence.lastCloseSession(), trade.exitDate())) {
      dayBasis = notional(evidence.lastClose(), quantity);
      dayPnl =
          notional(trade.exitPrice(), quantity).subtract(dayBasis).subtract(evidence.exitCosts());
    }
    return new ClosedTradeValuation(
        trade.id(),
        trade.symbol(),
        trade.quantity(),
        trade.entryDate(),
        trade.entryPrice(),
        trade.exitDate(),
        trade.exitPrice(),
        trade.exitReason(),
        trade.sessionsHeld(),
        trade.costs(),
        trade.netPnl(),
        percent(trade.netPnl(), entryBasis),
        dayPnl,
        percent(dayPnl, dayBasis),
        evidence == null ? null : evidence.entryReference(),
        evidence == null ? null : evidence.entryLimit(),
        evidence == null ? null : evidence.entryStop(),
        evidence == null ? null : evidence.entryFilledAt(),
        evidence == null ? null : evidence.exitReference(),
        evidence == null ? null : evidence.exitLimit(),
        evidence == null ? null : evidence.exitFilledAt());
  }

  private boolean isPriorSession(LocalDate prior, LocalDate date) {
    try {
      return calendar.previousTradingDay(date).equals(prior);
    } catch (CalendarNotCoveredException unavailable) {
      return false;
    }
  }

  public record ClosedTradeValuation(
      long id,
      String symbol,
      long quantity,
      LocalDate entryDate,
      BigDecimal entryPrice,
      LocalDate exitDate,
      BigDecimal exitPrice,
      String exitReason,
      int sessionsHeld,
      BigDecimal costs,
      BigDecimal netPnl,
      BigDecimal totalReturnPct,
      BigDecimal exitDayPnl,
      BigDecimal exitDayReturnPct,
      BigDecimal proposedEntryReference,
      BigDecimal approvedEntryLimit,
      BigDecimal plannedStop,
      Instant entryFilledAt,
      BigDecimal proposedExitReference,
      BigDecimal approvedExitLimit,
      Instant exitFilledAt) {}

  public record PortfolioValuation(
      long accountId,
      String status,
      Instant asOf,
      int positions,
      int freshQuotes,
      BigDecimal investedValue,
      BigDecimal marketValue,
      BigDecimal unrealisedPnl,
      List<PositionValuation> holdings) {}

  public record PositionValuation(
      long instrumentId,
      String symbol,
      long quantity,
      BigDecimal entryPrice,
      BigDecimal investedValue,
      BigDecimal stopPrice,
      java.time.LocalDate entryDate,
      int sessionsHeld,
      BigDecimal lastPrice,
      BigDecimal marketValue,
      BigDecimal unrealisedPnl,
      BigDecimal returnPct,
      Instant exchangeTime,
      Instant receivedAt,
      Long quoteAgeMs,
      Long cumulativeVolume,
      String freshness,
      BigDecimal markPrice,
      String markBasis,
      LocalDate markSession,
      BigDecimal currentValue,
      BigDecimal dayPnl,
      BigDecimal dayReturnPct,
      BigDecimal totalPnl,
      BigDecimal totalReturnPct,
      BigDecimal proposedEntryReference,
      BigDecimal approvedEntryLimit,
      Instant entryFilledAt,
      BigDecimal proposedExitReference,
      BigDecimal approvedExitLimit,
      String exitStatus,
      BigDecimal strategyTarget) {}
}
