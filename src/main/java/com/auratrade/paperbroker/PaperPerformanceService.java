package com.auratrade.paperbroker;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.EquityPoint;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.screener.ScreenerService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads what {@link PaperPerformance} needs: the ledger and Nifty 50 closes for the period. */
public class PaperPerformanceService {

  /** Orders read for the decided-before-open criterion; far above a year of daily proposals. */
  private static final int ORDER_LIMIT = 5000;

  private final PaperRepository repo;
  private final CandleSeriesReader reader;
  private final MarketDataProvider provider;
  private final ScreenerService screener;
  private final Clock clock;

  public PaperPerformanceService(
      PaperRepository repo,
      CandleSeriesReader reader,
      MarketDataProvider provider,
      ScreenerService screener,
      Clock clock) {
    this.repo = repo;
    this.reader = reader;
    this.provider = provider;
    this.screener = screener;
    this.clock = clock;
  }

  public PaperPerformance.Performance performance(long accountId) {
    Account account =
        repo.account(accountId)
            .orElseThrow(() -> new IllegalArgumentException("no account " + accountId));
    List<EquityPoint> equity = repo.equity(accountId);
    LocalDate today = LocalDate.now(clock.withZone(MarketZones.IST));
    LocalDate asOf = equity.isEmpty() ? today : equity.getLast().date();
    // Calendar days bound the sessions; a few extra reach the close before the start date.
    int lookback = (int) ChronoUnit.DAYS.between(account.startedOn(), asOf) + 10;
    Map<LocalDate, BigDecimal> nifty = new HashMap<>();
    reader
        .index(provider.name(), Interval.DAY, screener.benchmark(), asOf, lookback)
        .ifPresent(s -> {
          for (Candle c : s.candles()) {
            nifty.put(c.tradingDate(), c.close());
          }
        });
    return PaperPerformance.computeVersioned(
        account,
        equity,
        repo.trades(accountId),
        repo.orders(accountId, null, ORDER_LIMIT),
        nifty,
        today,
        PaperPerformance.Thresholds.STANDARD,
        repo.settingsVersions(accountId).stream()
            .map(v -> new PaperPerformance.VersionStart(v.version(), v.effectiveFrom(), v.reason()))
            .toList());
  }
}
