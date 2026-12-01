package com.auratrade.paperbroker;

import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.LiveQuoteCache.Quote;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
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

  public PaperLiveValuationService(PaperRepository repository, LiveQuoteCache quotes, Clock clock) {
    this.repository = repository;
    this.quotes = quotes;
    this.clock = clock;
  }

  public PortfolioValuation value(long accountId) {
    List<PaperRepository.Position> positions = repository.positions(accountId);
    List<Quote> observed =
        quotes.quotes(
            positions.stream().map(PaperRepository.Position::instrumentId).toList());
    Map<Long, Quote> byInstrument =
        observed.stream().collect(Collectors.toMap(Quote::instrumentId, Function.identity()));

    List<PositionValuation> rows =
        positions.stream()
            .map(
                position -> {
                  Quote quote = byInstrument.get(position.instrumentId());
                  String freshness =
                      quote == null ? "UNAVAILABLE" : quote.stale() ? "STALE" : "LIVE";
                  BigDecimal entry = position.entryPrice();
                  BigDecimal invested =
                      entry
                          .multiply(BigDecimal.valueOf(position.quantity()))
                          .add(position.entryCosts());
                  BigDecimal ltp =
                      quote == null ? null : BigDecimal.valueOf(quote.lastPrice());
                  BigDecimal marketValue =
                      "LIVE".equals(freshness)
                          ? ltp.multiply(BigDecimal.valueOf(position.quantity()))
                          : null;
                  BigDecimal pnl = marketValue == null ? null : marketValue.subtract(invested);
                  BigDecimal returnPct =
                      pnl == null || invested.signum() <= 0
                          ? null
                          : pnl
                              .multiply(BigDecimal.valueOf(100))
                              .divide(invested, 4, RoundingMode.HALF_UP);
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
                      returnPct,
                      quote == null ? null : quote.eventTime(),
                      quote == null ? null : quote.receivedAt(),
                      quote == null ? null : quote.ageMs(),
                      quote == null ? null : quote.cumulativeVolume(),
                      freshness);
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
        clock.instant(),
        rows.size(),
        (int) rows.stream().filter(row -> "LIVE".equals(row.freshness())).count(),
        totalInvested,
        totalMarketValue,
        totalPnl,
        rows);
  }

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
      String freshness) {}
}
