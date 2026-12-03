package com.auratrade.overview;

import com.auratrade.overview.StrategyHealth.Attempt;
import com.auratrade.overview.StrategyHealth.Check;
import com.auratrade.overview.StrategyHealth.PaperRow;
import com.auratrade.overview.StrategyHealth.StrategyRow;
import com.auratrade.overview.StrategyHealth.Validation;
import com.auratrade.overview.StrategyHealthRepository.JobRow;
import com.auratrade.overview.StrategyHealthRepository.PaperAccountRow;
import com.auratrade.strategy.Strategy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Builds {@link StrategyHealth} from stored results (ADR 0073). Cheap; not cached. */
public class StrategyHealthService {

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  private static final BigDecimal HUNDRED = new BigDecimal("100");

  private final StrategyHealthRepository repository;
  private final List<Strategy> strategies;
  private final Clock clock;
  private final String benchmark;
  private final String source;

  StrategyHealthService(
      StrategyHealthRepository repository,
      List<Strategy> strategies,
      Clock clock,
      String benchmark,
      String source) {
    this.repository = repository;
    this.strategies = List.copyOf(strategies);
    this.clock = clock;
    this.benchmark = benchmark;
    this.source = source;
  }

  public StrategyHealth health() {
    List<String> caveats = new ArrayList<>();
    var rows =
        strategies(strategies, repository.validationJobs(), repository.lifecycleStatus(), caveats);
    var paper =
        paper(
            repository.paperAccounts(),
            day -> repository.indexCloseBefore(benchmark, source, day),
            caveats);
    return new StrategyHealth(clock.instant(), rows, paper, List.copyOf(caveats));
  }

  static List<StrategyRow> strategies(
      List<Strategy> strategies,
      List<JobRow> jobsNewestFirst,
      Map<String, String> lifecycle,
      List<String> caveats) {
    List<StrategyRow> out = new ArrayList<>();
    for (Strategy s : strategies) {
      Validation validation = null;
      Attempt attempt = null;
      for (JobRow job : jobsNewestFirst) {
        boolean mine = job.displayName() != null && job.displayName().endsWith(" · " + s.id());
        JsonNode result = parse(job.resultJson());
        String ref = result == null ? null : text(result, "strategy");
        if (ref != null) mine = ref.startsWith(s.id() + "@");
        if (!mine) continue;
        if (attempt == null) {
          attempt =
              new Attempt(
                  job.status(),
                  job.finishedAt() != null ? job.finishedAt() : job.createdAt(),
                  job.error());
        }
        if (validation == null && "COMPLETED".equals(job.status()) && result != null) {
          validation = validation(job, result);
        }
        if (validation != null) break;
      }
      if (validation == null) caveats.add(s.name() + ": no completed gate run");
      out.add(new StrategyRow(s.id(), s.name(), lifecycle.get(s.id()), validation, attempt));
    }
    return out;
  }

  static Validation validation(JobRow job, JsonNode r) {
    List<Check> checks = new ArrayList<>();
    JsonNode cs = r.get("checks");
    if (cs != null && cs.isArray()) {
      for (JsonNode c : cs) {
        checks.add(
            new Check(
                text(c, "name"),
                c.path("passed").asBoolean(false),
                text(c, "value"),
                text(c, "threshold")));
      }
    }
    JsonNode oos = r.path("outOfSample");
    return new Validation(
        job.id(),
        text(r, "strategy"),
        job.finishedAt(),
        r.path("passed").asBoolean(false),
        date(r, "from"),
        date(r, "oosStart"),
        date(r, "to"),
        (int) checks.stream().filter(Check::passed).count(),
        checks.size(),
        List.copyOf(checks),
        integer(oos, "trades"),
        percent(decimal(oos, "winRate"), 1),
        scale(decimal(oos, "profitFactor"), 2),
        scale(decimal(oos, "expectancy"), 2),
        percent(decimal(r, "defaultMaxDrawdown"), 1),
        integer(r, "settingsBeatingNifty"),
        integer(r, "settingCount"));
  }

  /**
   * @param indexCloseBefore the benchmark close on the last session before a day
   */
  static List<PaperRow> paper(
      List<PaperAccountRow> accounts,
      Function<LocalDate, Optional<BigDecimal>> indexCloseBefore,
      List<String> caveats) {
    List<PaperRow> out = new ArrayList<>();
    for (PaperAccountRow a : accounts) {
      BigDecimal ret = null;
      BigDecimal nifty = null;
      if (a.equity() != null && a.initialCapital() != null && a.initialCapital().signum() > 0) {
        ret = change(a.equity(), a.initialCapital());
        // The account holds nothing during its start session (it proposes that evening and fills at
        // the next open), so Nifty is measured from the start date's close, as PaperPerformance
        // does.
        Optional<BigDecimal> start = indexCloseBefore.apply(a.startedOn().plusDays(1));
        Optional<BigDecimal> end = indexCloseBefore.apply(a.session().plusDays(1));
        if (start.isPresent() && end.isPresent() && start.get().signum() > 0) {
          nifty = change(end.get(), start.get());
        } else {
          caveats.add(a.name() + ": NIFTY closes missing, no benchmark return");
        }
      } else {
        caveats.add(a.name() + ": no equity recorded yet");
      }
      out.add(
          new PaperRow(
              a.id(),
              a.name(),
              a.screen(),
              a.active(),
              a.startedOn(),
              a.initialCapital(),
              a.session(),
              a.equity(),
              a.positions(),
              ret,
              nifty,
              a.closedTrades(),
              a.winningTrades(),
              a.strategyRef()));
    }
    return out;
  }

  private static BigDecimal change(BigDecimal now, BigDecimal before) {
    return now.subtract(before).multiply(HUNDRED).divide(before, 2, RoundingMode.HALF_UP);
  }

  private static JsonNode parse(String json) {
    if (json == null || json.isBlank()) return null;
    try {
      return JSON.readTree(json);
    } catch (JacksonException e) {
      return null;
    }
  }

  private static String text(JsonNode n, String field) {
    JsonNode v = n.get(field);
    return v == null || v.isNull() ? null : v.asString();
  }

  private static LocalDate date(JsonNode n, String field) {
    String v = text(n, field);
    return v == null ? null : LocalDate.parse(v);
  }

  private static Integer integer(JsonNode n, String field) {
    JsonNode v = n.get(field);
    return v == null || !v.isNumber() ? null : v.asInt();
  }

  private static BigDecimal decimal(JsonNode n, String field) {
    JsonNode v = n.get(field);
    return v == null || !v.isNumber() ? null : v.decimalValue();
  }

  private static BigDecimal percent(BigDecimal fraction, int digits) {
    return fraction == null
        ? null
        : fraction.multiply(HUNDRED).setScale(digits, RoundingMode.HALF_UP);
  }

  private static BigDecimal scale(BigDecimal v, int digits) {
    return v == null ? null : v.setScale(digits, RoundingMode.HALF_UP);
  }
}
