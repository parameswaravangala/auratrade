package com.auratrade.paperbroker;

import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.Order;
import com.auratrade.paperbroker.PaperRepository.Position;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads what {@link DecisionBrief} needs: the account, its holdings, proposals and recent bars. */
public class DecisionBriefService {

  private final PaperRepository repo;
  private final CandleSeriesReader reader;
  private final MarketDataProvider provider;
  private final CostModel costs;

  public DecisionBriefService(
      PaperRepository repo,
      CandleSeriesReader reader,
      MarketDataProvider provider,
      CostModel costs) {
    this.repo = repo;
    this.reader = reader;
    this.provider = provider;
    this.costs = costs;
  }

  public DecisionBrief.Brief brief(long accountId) {
    Account account =
        repo.account(accountId)
            .orElseThrow(() -> new IllegalArgumentException("no account " + accountId));
    List<Position> positions = repo.positions(accountId);
    // Approved orders have not filled yet, so they still change cash and slots at the next open.
    List<Order> proposed = new ArrayList<>(repo.orders(accountId, "APPROVED", 100));
    proposed.addAll(repo.orders(accountId, "PROPOSED", 100));
    String source = provider.name();
    LocalDate asOf = reader.latestDate(source, Interval.DAY).orElse(null);
    Map<Long, DecisionBrief.Market> market = new HashMap<>();
    Set<Long> ids = new LinkedHashSet<>();
    positions.forEach(p -> ids.add(p.instrumentId()));
    proposed.forEach(o -> ids.add(o.instrumentId()));
    if (asOf != null && !ids.isEmpty()) {
      reader.forEachInstrument(
          source,
          Interval.DAY,
          asOf,
          DecisionBrief.LIQUIDITY_SESSIONS,
          new ArrayList<>(ids),
          s -> market.put(s.instrumentId(), DecisionBrief.market(s.candles())));
    }
    return DecisionBrief.compute(account, positions, proposed, market, costs, asOf);
  }
}
