package com.auratrade.paperbroker;

import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.EquityPoint;
import com.auratrade.paperbroker.PaperRepository.Order;
import com.auratrade.paperbroker.PaperRepository.Trade;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * How a paper account is doing and how far it is from its go-live criteria (B-046). Pure and
 * I/O-free: code computes, the screen only shows. Returns are for the period so far, not
 * annualised; the go-live comparison with Nifty is decided only once the full period has run.
 */
public final class PaperPerformance {

  /**
   * The thresholds of account 1's written go-live criteria (ADR 0005, 0024). The same five criteria
   * are used for every account until accounts store their own thresholds.
   */
  public record Thresholds(int months, int closedTrades, BigDecimal maxDrawdownPct) {
    public static final Thresholds STANDARD = new Thresholds(12, 50, new BigDecimal("-25"));
  }

  public enum Status {
    MET,
    IN_PROGRESS,
    BEHIND,
    NOT_MET,
    NOT_MEASURED
  }

  public record Criterion(
      String id,
      String title,
      String target,
      String current,
      BigDecimal progressPct,
      Status status) {}

  public record CurvePoint(
      LocalDate date,
      BigDecimal equity,
      BigDecimal accountIndex,
      BigDecimal niftyIndex,
      int positions) {}

  public record ReasonStats(String reason, int trades, BigDecimal netPnl) {}

  public record TradeStats(
      int closed,
      int wins,
      int losses,
      BigDecimal winRatePct,
      BigDecimal averageWin,
      BigDecimal averageLoss,
      BigDecimal expectancy,
      BigDecimal profitFactor,
      BigDecimal netPnl,
      BigDecimal costs,
      BigDecimal averageSessionsHeld,
      List<ReasonStats> byExitReason) {}

  public record Summary(
      LocalDate startedOn,
      LocalDate asOf,
      int sessions,
      BigDecimal initialCapital,
      BigDecimal equity,
      BigDecimal pnl,
      BigDecimal returnPct,
      BigDecimal niftyReturnPct,
      BigDecimal excessPct,
      BigDecimal maxDrawdownPct,
      BigDecimal currentDrawdownPct) {}

  /**
   * @param goLiveFrom the go-live criteria count from here: the start of the current trading
   *     settings (ADR 0079 slice 5); the summary, curve and trades cover the whole account
   * @param versions results per settings version, oldest first; empty when not computed
   */
  public record Performance(
      long accountId,
      Summary summary,
      List<CurvePoint> curve,
      TradeStats trades,
      List<Criterion> criteria,
      boolean eligible,
      LocalDate goLiveFrom,
      List<VersionPerformance> versions) {}

  /** One settings version's window [from, until), until null for the current version. */
  public record VersionPerformance(
      int version,
      LocalDate from,
      LocalDate until,
      String reason,
      int sessions,
      BigDecimal returnPct,
      BigDecimal niftyReturnPct,
      BigDecimal maxDrawdownPct,
      int closedTrades,
      BigDecimal netPnl) {}

  /** A settings version's start, for {@link #computeVersioned}. */
  public record VersionStart(int version, LocalDate from, String reason) {}

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  private PaperPerformance() {}

  /**
   * @param equity the account's equity at each processed session's close, oldest first
   * @param niftyCloses Nifty 50 closes by session; the baseline is the last close on or before the
   *     start date
   * @param orders the account's orders in every status
   * @param today the IST date, for the duration criterion
   */
  public static Performance compute(
      Account account,
      List<EquityPoint> equity,
      List<Trade> trades,
      List<Order> orders,
      Map<LocalDate, BigDecimal> niftyCloses,
      LocalDate today,
      Thresholds thresholds) {
    BigDecimal initial = account.initialCapital();
    NavigableMap<LocalDate, BigDecimal> nifty = new TreeMap<>(niftyCloses);
    var baseEntry = nifty.floorEntry(account.startedOn());
    BigDecimal niftyBase = baseEntry == null ? null : baseEntry.getValue();

    List<CurvePoint> curve = new ArrayList<>();
    if (equity.isEmpty() || equity.getFirst().date().isAfter(account.startedOn())) {
      curve.add(
          new CurvePoint(
              account.startedOn(),
              money(initial),
              HUNDRED.setScale(2),
              index(niftyBase, niftyBase),
              0));
    }
    BigDecimal peak = initial;
    BigDecimal maxDrawdown = BigDecimal.ZERO;
    BigDecimal currentDrawdown = BigDecimal.ZERO;
    for (EquityPoint p : equity) {
      BigDecimal close = nifty.get(p.date());
      curve.add(
          new CurvePoint(
              p.date(),
              money(p.equity()),
              index(p.equity(), initial),
              index(close, niftyBase),
              p.positions()));
      peak = peak.max(p.equity());
      currentDrawdown = pct(p.equity().subtract(peak), peak);
      maxDrawdown = maxDrawdown.min(currentDrawdown);
    }

    LocalDate asOf = equity.isEmpty() ? account.startedOn() : equity.getLast().date();
    BigDecimal last = equity.isEmpty() ? initial : equity.getLast().equity();
    BigDecimal returnPct = pct(last.subtract(initial), initial);
    BigDecimal niftyNow = nifty.floorEntry(asOf) == null ? null : nifty.floorEntry(asOf).getValue();
    BigDecimal niftyReturn =
        niftyBase == null || niftyNow == null ? null : pct(niftyNow.subtract(niftyBase), niftyBase);
    BigDecimal excess = niftyReturn == null ? null : returnPct.subtract(niftyReturn);

    Summary summary =
        new Summary(
            account.startedOn(),
            asOf,
            equity.size(),
            money(initial),
            money(last),
            money(last.subtract(initial)),
            returnPct,
            niftyReturn,
            excess,
            maxDrawdown.setScale(2, RoundingMode.HALF_UP),
            currentDrawdown.setScale(2, RoundingMode.HALF_UP));
    TradeStats stats = tradeStats(trades);
    List<Criterion> criteria = criteria(account, today, summary, stats, orders, thresholds);
    boolean eligible = criteria.stream().allMatch(c -> c.status() == Status.MET);
    return new Performance(
        account.id(),
        summary,
        List.copyOf(curve),
        stats,
        criteria,
        eligible,
        account.startedOn(),
        List.of());
  }

  /**
   * As {@link #compute}, plus results per settings version; the go-live criteria count only from
   * the start of the latest version in effect, so a trading-settings change restarts their clock
   * (ADR 0079 slice 5). Trades and orders belong to the version in effect on their entry or fill
   * date.
   *
   * @param starts every version's start, oldest first; versions starting after the last session are
   *     pending and left out
   */
  public static Performance computeVersioned(
      Account account,
      List<EquityPoint> equity,
      List<Trade> trades,
      List<Order> orders,
      Map<LocalDate, BigDecimal> niftyCloses,
      LocalDate today,
      Thresholds thresholds,
      List<VersionStart> starts) {
    Performance total = compute(account, equity, trades, orders, niftyCloses, today, thresholds);
    LocalDate asOf = total.summary().asOf();
    List<VersionStart> started = starts.stream().filter(s -> !s.from().isAfter(today)).toList();
    // A version replaced on or before the account's start (after a reset, ADR 0085) never
    // traded on this record, so it gets no window.
    List<VersionStart> effective = new ArrayList<>();
    for (int i = 0; i < started.size(); i++) {
      boolean replacedBeforeStart =
          i + 1 < started.size() && !started.get(i + 1).from().isAfter(account.startedOn());
      if (!replacedBeforeStart) {
        effective.add(started.get(i));
      }
    }
    if (effective.size() <= 1) {
      return total;
    }
    List<VersionPerformance> versions = new ArrayList<>();
    Performance current = total;
    for (int i = 0; i < effective.size(); i++) {
      VersionStart s = effective.get(i);
      LocalDate from = s.from().isBefore(account.startedOn()) ? account.startedOn() : s.from();
      LocalDate until = i + 1 < effective.size() ? effective.get(i + 1).from() : null;
      Performance w =
          window(account, equity, trades, orders, niftyCloses, today, thresholds, from, until);
      versions.add(
          new VersionPerformance(
              s.version(),
              from,
              until,
              s.reason(),
              w.summary().sessions(),
              w.summary().returnPct(),
              w.summary().niftyReturnPct(),
              w.summary().maxDrawdownPct(),
              w.trades().closed(),
              w.trades().netPnl()));
      if (until == null) {
        current = w;
      }
    }
    boolean eligible = current.criteria().stream().allMatch(c -> c.status() == Status.MET);
    LocalDate goLiveFrom = current == total ? account.startedOn() : current.summary().startedOn();
    return new Performance(
        total.accountId(),
        total.summary(),
        total.curve(),
        total.trades(),
        current.criteria(),
        eligible,
        goLiveFrom,
        List.copyOf(versions));
  }

  /** The account seen from {@code from} until (excluding) {@code until}. */
  private static Performance window(
      Account account,
      List<EquityPoint> equity,
      List<Trade> trades,
      List<Order> orders,
      Map<LocalDate, BigDecimal> nifty,
      LocalDate today,
      Thresholds th,
      LocalDate from,
      LocalDate until) {
    BigDecimal capital = account.initialCapital();
    for (EquityPoint p : equity) {
      if (p.date().isBefore(from)) {
        capital = p.equity();
      }
    }
    java.util.function.Predicate<LocalDate> in =
        d -> !d.isBefore(from) && (until == null || d.isBefore(until));
    Account sub =
        new Account(
            account.id(),
            account.name(),
            account.screen(),
            capital,
            account.cash(),
            account.maxPositions(),
            account.riskPerTrade(),
            account.maxPosition(),
            account.atrMultiple(),
            account.maxHoldSessions(),
            account.regimeFilter(),
            account.slippageBps(),
            account.goLiveCriteria(),
            from,
            account.active(),
            account.status());
    return compute(
        sub,
        equity.stream().filter(p -> in.test(p.date())).toList(),
        trades.stream().filter(t -> in.test(t.entryDate())).toList(),
        orders.stream().filter(o -> in.test(o.fillDate())).toList(),
        nifty,
        until == null ? today : until,
        th);
  }

  static TradeStats tradeStats(List<Trade> trades) {
    BigDecimal winSum = BigDecimal.ZERO;
    BigDecimal lossSum = BigDecimal.ZERO;
    BigDecimal costs = BigDecimal.ZERO;
    long sessions = 0;
    int wins = 0;
    Map<String, int[]> counts = new TreeMap<>();
    Map<String, BigDecimal> nets = new TreeMap<>();
    for (Trade t : trades) {
      if (t.netPnl().signum() > 0) {
        wins++;
        winSum = winSum.add(t.netPnl());
      } else {
        lossSum = lossSum.add(t.netPnl());
      }
      costs = costs.add(t.costs());
      sessions += t.sessionsHeld();
      counts.computeIfAbsent(t.exitReason(), k -> new int[1])[0]++;
      nets.merge(t.exitReason(), t.netPnl(), BigDecimal::add);
    }
    int n = trades.size();
    int losses = n - wins;
    List<ReasonStats> byReason = new ArrayList<>();
    counts.forEach((r, c) -> byReason.add(new ReasonStats(r, c[0], money(nets.get(r)))));
    BigDecimal net = winSum.add(lossSum);
    return new TradeStats(
        n,
        wins,
        losses,
        n == 0 ? null : pct(BigDecimal.valueOf(wins), BigDecimal.valueOf(n)),
        wins == 0 ? null : money(winSum.divide(BigDecimal.valueOf(wins), 2, RoundingMode.HALF_UP)),
        losses == 0
            ? null
            : money(lossSum.divide(BigDecimal.valueOf(losses), 2, RoundingMode.HALF_UP)),
        n == 0 ? null : money(net.divide(BigDecimal.valueOf(n), 2, RoundingMode.HALF_UP)),
        lossSum.signum() == 0 ? null : winSum.divide(lossSum.abs(), 2, RoundingMode.HALF_UP),
        money(net),
        money(costs),
        n == 0
            ? null
            : BigDecimal.valueOf(sessions).divide(BigDecimal.valueOf(n), 1, RoundingMode.HALF_UP),
        List.copyOf(byReason));
  }

  static List<Criterion> criteria(
      Account account,
      LocalDate today,
      Summary s,
      TradeStats stats,
      List<Order> orders,
      Thresholds th) {
    List<Criterion> out = new ArrayList<>();
    LocalDate due = account.startedOn().plusMonths(th.months());
    boolean finished = !today.isBefore(due);
    long total = ChronoUnit.DAYS.between(account.startedOn(), due);
    long elapsed = Math.max(0, ChronoUnit.DAYS.between(account.startedOn(), today));
    out.add(
        new Criterion(
            "duration",
            "Paper period",
            "at least " + th.months() + " months (until " + due + ")",
            elapsed + " days of " + total,
            progress(BigDecimal.valueOf(elapsed), BigDecimal.valueOf(total)),
            finished ? Status.MET : Status.IN_PROGRESS));
    out.add(
        new Criterion(
            "trades",
            "Closed trades",
            "at least " + th.closedTrades(),
            stats.closed() + " closed",
            progress(BigDecimal.valueOf(stats.closed()), BigDecimal.valueOf(th.closedTrades())),
            stats.closed() >= th.closedTrades() ? Status.MET : Status.IN_PROGRESS));

    Status vsNifty;
    String niftyNow;
    if (s.excessPct() == null) {
      vsNifty = Status.NOT_MEASURED;
      niftyNow = "no Nifty 50 closes for the period";
    } else {
      boolean ahead = s.excessPct().signum() > 0;
      vsNifty =
          finished
              ? (ahead ? Status.MET : Status.NOT_MET)
              : (ahead ? Status.IN_PROGRESS : Status.BEHIND);
      niftyNow =
          signed(s.returnPct())
              + "% vs Nifty "
              + signed(s.niftyReturnPct())
              + "% so far ("
              + signed(s.excessPct())
              + " points)";
    }
    out.add(
        new Criterion(
            "beat-nifty",
            "Beat Nifty 50 after costs",
            "return above Nifty 50 over the same period",
            niftyNow,
            null,
            vsNifty));

    boolean breached = s.maxDrawdownPct().compareTo(th.maxDrawdownPct()) < 0;
    out.add(
        new Criterion(
            "drawdown",
            "Maximum drawdown",
            "no deeper than " + th.maxDrawdownPct().toPlainString() + "%",
            "worst "
                + s.maxDrawdownPct().toPlainString()
                + "%, now "
                + s.currentDrawdownPct().toPlainString()
                + "%",
            progress(s.maxDrawdownPct().abs(), th.maxDrawdownPct().abs()),
            breached ? Status.NOT_MET : finished ? Status.MET : Status.IN_PROGRESS));

    out.add(
        new Criterion(
            "backtest",
            "Close to the backtest",
            "paper results within reach of the backtest for the same period",
            "not measured yet: needs the backtest replayed over the paper period",
            null,
            Status.NOT_MEASURED));

    long decided = 0;
    long onTime = 0;
    long authorizedExits = 0;
    for (Order o : orders) {
      if (o.status().equals("PROPOSED")) {
        continue;
      }
      if ("SELL".equals(o.side())
          && "paper-strategy".equals(o.decidedBy())
          && o.fillBasis() != null
          && o.fillBasis().startsWith("STRATEGY_")) {
        authorizedExits++;
        continue;
      }
      decided++;
      if (o.decidedAt() != null && o.decideBy() != null && !o.decidedAt().isAfter(o.decideBy())) {
        onTime++;
      }
    }
    long late = decided - onTime;
    out.add(
        new Criterion(
            "decided-before-open",
            "Every order decided before the open",
            "a person decides every order before 09:15 IST",
            decided == 0
                ? "no orders yet"
                : onTime
                    + " of "
                    + decided
                    + " decided in time"
                    + (late > 0 ? ", " + late + " expired or late" : "")
                    + (authorizedExits > 0
                        ? " · " + authorizedExits + " exits covered by entry approvals"
                        : ""),
            decided == 0 ? null : progress(BigDecimal.valueOf(onTime), BigDecimal.valueOf(decided)),
            late > 0 ? Status.NOT_MET : finished && decided > 0 ? Status.MET : Status.IN_PROGRESS));
    return List.copyOf(out);
  }

  private static String signed(BigDecimal v) {
    return (v.signum() > 0 ? "+" : "") + v.toPlainString();
  }

  private static BigDecimal progress(BigDecimal part, BigDecimal whole) {
    if (whole.signum() <= 0) {
      return null;
    }
    return pct(part, whole).min(HUNDRED).max(BigDecimal.ZERO);
  }

  private static BigDecimal index(BigDecimal value, BigDecimal base) {
    if (value == null || base == null || base.signum() <= 0) {
      return null;
    }
    return value.multiply(HUNDRED).divide(base, 2, RoundingMode.HALF_UP);
  }

  private static BigDecimal money(BigDecimal v) {
    return v == null ? null : v.setScale(2, RoundingMode.HALF_UP);
  }

  private static BigDecimal pct(BigDecimal part, BigDecimal whole) {
    return part.multiply(HUNDRED).divide(whole, 2, RoundingMode.HALF_UP);
  }
}
