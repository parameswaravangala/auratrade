package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.AuraTradeApplication;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import com.auratrade.platform.time.MarketZones;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The acceptance run of the Omega link: the real application, a real PostgreSQL and the real Omega
 * process, from observation to matured learning, with faults on the way.
 *
 * <p>Everything is a LABELLED FIXTURE: synthetic prices on 2018 trading days, one paper-test
 * account, a simulated clock. It proves the plumbing and the controls. It is no evidence that any
 * recommendation is worth following.
 *
 * <p>Needs the Omega checkout, so it runs only with {@code -Domega.repo=<path>} (and optionally
 * {@code -Domega.python=<exe>}): see docs/runbooks/omega-link.md.
 */
@EnabledIfSystemProperty(named = "omega.repo", matches = ".+")
class OmegaLinkEndToEndIT {

  private static final long ACCOUNT = 1L;
  private static final String PASSWORD = "fixture password";
  private static final int WARM = 3;

  /** Faults start here, when orders and positions are in flight. */
  private static final int FAULTS = 94;

  private static final int SESSIONS = 170;
  private static final ManualClock CLOCK = new ManualClock();

  private record Bar(
      String symbol,
      String sector,
      BigDecimal open,
      BigDecimal high,
      BigDecimal low,
      BigDecimal close,
      long volume,
      String sentiment) {}

  private final Path out = Path.of("target", "omega-link-e2e").toAbsolutePath();
  private final Path repo = Path.of(System.getProperty("omega.repo", ".")).toAbsolutePath();
  private final String python = System.getProperty("omega.python", "python");
  private final List<List<Bar>> bars = new ArrayList<>();
  private final Map<String, Long> instruments = new TreeMap<>();
  private final Map<String, String> met = new LinkedHashMap<>();

  private PostgreSQLContainer postgres;
  private JdbcClient db;
  private TransactionTemplate tx;
  private ConfigurableApplicationContext app;
  private Proxy proxy;
  private Process bridge;
  private TestSessions.Browser owner;
  private List<LocalDate> days;
  private int bridgeRuns;

  @AfterEach
  void stopEverything() throws Exception {
    if (bridge != null) {
      bridge.destroyForcibly().waitFor();
    }
    if (app != null) {
      app.close();
    }
    if (proxy != null) {
      proxy.server.stop(0);
    }
    if (postgres != null) {
      postgres.stop();
    }
  }

  @Test
  void fromObservationToMaturedLearningAcrossTwoProcesses() throws Exception {
    prepare();
    Set<String> wanted =
        Set.of(
            "omega exit closed",
            "account stop closed",
            "invalidated while pending",
            "undecided order expired",
            "declined by owner",
            "lost reply, redelivered",
            "replayed request refused",
            "missing bar reported as a defect",
            "corrected bar sent as revision 1",
            "end-of-day outage sent nothing",
            "omega killed and restarted",
            "omega crashed inside a transaction",
            "auratrade restarted");

    int t = WARM;
    evening(t, true);
    startBridge();
    settle();
    note("caught up " + (WARM + 1) + " sessions");
    for (t = WARM + 1;
        t < SESSIONS && !(met.keySet().containsAll(wanted) && t > FAULTS + 20);
        t++) {
      morning(t);
      faults(t);
      evening(t, !missedEndOfDay);
      settle();
      if (missedEndOfDay) {
        assertThat(
                count(
                    "select count(*) from omega_link_outbox where source_key = 'session|"
                        + days.get(t)
                        + "'"))
            .as("no completed end-of-day run, so nothing may be sent for the session")
            .isZero();
        met("end-of-day outage sent nothing", days.get(t).toString());
        continue;
      }
      paperJob(t);
      settle();
      observe(t);
    }
    for (String w : wanted) {
      assertThat(met).as("scenario reached within " + SESSIONS + " sessions").containsKey(w);
    }
    finish(t);
  }

  // ---------------------------------------------------------------- the day

  private boolean missedEndOfDay;
  private boolean quietRestart;
  private String stopHit;
  private long missingAt = -1;

  /** 08:30 IST: the owner decides over HTTP. Once, a severe event arrives first. */
  private void morning(int t) throws Exception {
    at(days.get(t), 8, 30);
    if (missedEndOfDay) {
      missedEndOfDay = false;
    }
    List<Map<String, Object>> proposed = orders("PROPOSED");
    boolean traded = count("select count(*) from omega_recommendation where state = 'CLOSED'") > 0;
    for (Map<String, Object> o : proposed) {
      long id = (Long) o.get("id");
      boolean buy = "BUY".equals(o.get("side"));
      if (buy && traded && !met.containsKey("invalidated while pending")) {
        severeEvent((String) o.get("symbol"), days.get(t));
        settle();
        assertThat(one("select status from paper_order where id = " + id)).isEqualTo("UNFILLED");
        assertThat(one("select state from omega_recommendation where entry_order_id = " + id))
            .isEqualTo("INVALIDATED");
        met("invalidated while pending", "order " + id);
      } else if (buy && traded && !met.containsKey("undecided order expired")) {
        met("undecided order expired", "order " + id);
      } else if (buy && traded && !met.containsKey("declined by owner")) {
        decide(id, "reject");
        met("declined by owner", "order " + id);
      } else {
        decide(id, "approve");
      }
    }
  }

  /** Faults, one per evening, chosen so each meets real work in flight. */
  private void faults(int t) throws Exception {
    switch (t) {
      case FAULTS + 2 -> proxy.dropReplies = 2;
      case FAULTS + 4 -> {
        kill();
        startBridge(
            "--crash-at",
            Long.toString(count("select next_seq from omega_link_stream where name='OUT'")));
        crashExpected = true;
      }
      case FAULTS + 6 -> missedEndOfDay = true;
      case FAULTS + 8 -> missingAt = t;
      case FAULTS + 10 -> {
        kill();
        quietRestart = true;
      }
      case FAULTS + 12 -> {
        app.close();
        note("auratrade stopped");
        restartNeeded = true;
      }
      default -> {}
    }
  }

  private boolean crashExpected;
  private boolean restartNeeded;

  /** 19:30 IST: bars are stored and the end-of-day job has completed. */
  private void evening(int t, boolean completed) throws Exception {
    LocalDate d = days.get(t);
    at(d, 19, 30);
    tx.executeWithoutResult(s -> data(t, completed));
    if (completed) {
      afterFaults(d);
    }
  }

  private void data(int t, boolean completed) {
    LocalDate d = days.get(t);
    for (int s = t == WARM ? 0 : t; s <= t; s++) {
      for (Bar b : bars.get(s)) {
        if (s == missingAt && b.symbol().equals("SYN03")) {
          continue;
        }
        store(days.get(s), b, null);
        if (!b.sentiment().isEmpty()) {
          news(
              b.symbol(),
              "sentiment",
              b.sentiment(),
              days.get(s).atTime(8, 0).toInstant(ZoneOffset.UTC));
        }
      }
    }
    if (missingAt == t - 1) {
      bars.get(t - 1).stream()
          .filter(b -> b.symbol().equals("SYN03"))
          .forEach(b -> store(days.get(t - 1), b, null));
    }
    if (t == FAULTS + 14) {
      Bar b = bars.get(t - 1).get(5);
      BigDecimal close =
          b.close().multiply(new BigDecimal("1.003")).setScale(2, RoundingMode.HALF_UP);
      store(
          days.get(t - 1),
          new Bar(
              b.symbol(),
              b.sector(),
              b.open(),
              b.high().max(close),
              b.low(),
              close,
              b.volume(),
              ""),
          null);
    }
    if (!completed) {
      return;
    }
    db.sql(
            """
            insert into job_run (job_name, trigger_type, window_from, window_to, status, items_ok, items_failed,
                started_at, finished_at)
            values ('eod-candles', 'SCHEDULE', date '2018-01-01', :to, 'SUCCEEDED', 12, 0, :at, :at)
            """)
        .param("to", d)
        .param("at", Timestamp.from(CLOCK.instant()))
        .update();
  }

  /** The processes that a fault stopped come back, and must finish the work. */
  private void afterFaults(LocalDate d) throws Exception {
    if (crashExpected) {
      assertThat(bridge.waitFor(60, TimeUnit.SECONDS)).isTrue();
      assertThat(bridge.exitValue()).as("the bridge died inside the transaction").isEqualTo(9);
      crashExpected = false;
      startBridge();
      met("omega crashed inside a transaction", d.toString());
    }
    if (restartNeeded) {
      Thread.sleep(1500); // the bridge meets an unreachable AuraTrade
      startApp();
      restartNeeded = false;
      met("auratrade restarted", d.toString());
    }
    if (quietRestart) {
      startBridge();
      quietRestart = false;
      met("omega killed and restarted", d.toString());
    }
  }

  /** 20:15 IST: fills at the open, own stops, time exits. */
  private void paperJob(int t) throws Exception {
    at(days.get(t), 20, 15);
    ScheduledJob job =
        app.getBeansOfType(ScheduledJob.class).values().stream()
            .filter(j -> j.name().equals("paper-trading-test"))
            .findFirst()
            .orElseThrow();
    JobRunner.Result result = JobRunner.Result.LOCKED;
    for (int i = 0; i < 40 && result == JobRunner.Result.LOCKED; i++) {
      result = app.getBean(JobRunner.class).run(job, JobRunRepository.Trigger.MANUAL);
      if (result == JobRunner.Result.LOCKED) {
        Thread.sleep(100);
      }
    }
    assertThat(result).isEqualTo(JobRunner.Result.RAN);
  }

  private void observe(int t) throws Exception {
    LocalDate d = days.get(t);
    if (proxy.dropped > 0
        && proxy.dropReplies == 0
        && !met.containsKey("lost reply, redelivered")) {
      met("lost reply, redelivered", proxy.dropped + " replies lost after AuraTrade had acted");
    }
    if (!met.containsKey("replayed request refused") && proxy.captured != null) {
      long before = count("select count(*) from omega_link_nonce");
      var replay =
          HttpClient.newHttpClient()
              .send(
                  HttpRequest.newBuilder(
                          URI.create(
                              "http://127.0.0.1:" + proxy.backend + "/api/v1/omega-link/exchange"))
                      .header("Content-Type", "application/json")
                      .POST(HttpRequest.BodyPublishers.ofByteArray(proxy.captured))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(replay.statusCode()).as("a captured request cannot be used again").isEqualTo(401);
      assertThat(replay.body()).isEmpty();
      assertThat(count("select count(*) from omega_link_nonce")).isBetween(before, before + 3);
      met("replayed request refused", "HTTP 401");
    }
    if (missingAt == t) {
      assertThat(
              count(
                  "select count(*) from omega_link_outbox where source_key = 'session|"
                      + d
                      + "' and payload like '%\"defect\":\"1.00000000\"%'"))
          .as("the missing bar is reported, not filled in")
          .isPositive();
      met("missing bar reported as a defect", "SYN03 " + d);
    }
    if (t == FAULTS + 14) {
      assertThat(
              count(
                  "select count(*) from omega_link_observed where observation_key = 'price|SYN05|"
                      + days.get(t - 1)
                      + "' and revision = 1"))
          .isEqualTo(1);
      met("corrected bar sent as revision 1", "SYN05 " + days.get(t - 1));
    }
    if (count("select count(*) from paper_trade where exit_reason = 'EXTERNAL_EXIT'") > 0) {
      met(
          "omega exit closed",
          one("select symbol from paper_trade where exit_reason = 'EXTERNAL_EXIT' limit 1"));
    }
    if (count("select count(*) from paper_trade where exit_reason = 'STOP'") > 0) {
      met(
          "account stop closed",
          one("select symbol from paper_trade where exit_reason = 'STOP' limit 1"));
    } else if (stopHit == null && met.containsKey("omega exit closed") && t + 1 < SESSIONS) {
      // A synthetic intraday plunge on the next session for one holding, down to its stop.
      db.sql(
              "select symbol, stop_price from paper_position where sessions_held < 2 order by symbol limit 1")
          .query((rs, n) -> Map.entry(rs.getString(1), rs.getBigDecimal(2)))
          .optional()
          .ifPresent(p -> {
            stopHit = p.getKey();
            bars.get(t + 1)
                .replaceAll(b ->
                    b.symbol().equals(stopHit)
                        ? new Bar(
                            b.symbol(),
                            b.sector(),
                            b.open(),
                            b.high(),
                            p.getValue()
                                .multiply(new BigDecimal("0.999"))
                                .setScale(2, RoundingMode.HALF_UP)
                                .min(b.low()),
                            b.close(),
                            b.volume(),
                            b.sentiment())
                        : b);
            note("plunge planned for " + stopHit + " on " + days.get(t + 1));
          });
    }
  }

  // ---------------------------------------------------------------- the end

  private void finish(int t) throws Exception {
    at(days.get(t - 1), 21, 0);
    settle();
    assertThat(one("select status from omega_link_reconciliation order by id desc limit 1"))
        .isEqualTo("MATCHED");
    assertThat(count("select count(*) from omega_link_outbox where status <> 'ACCEPTED'")).isZero();
    assertThat(count("select count(*) from omega_link_inbox where status <> 'APPLIED'")).isZero();
    // Every executed order was approved by the person, and nothing traded outside the fixture
    // account.
    assertThat(count("select count(*) from paper_order where status = 'FILLED' and side = 'BUY'"))
        .isPositive();
    assertThat(
            count(
                "select count(*) from paper_order where status = 'FILLED' and decided_by <> 'fixture-owner'"))
        .isZero();
    assertThat(count("select count(*) from paper_order where account_id <> " + ACCOUNT)).isZero();
    assertThat(
            count("select count(*) from paper_order where side = 'BUY' and reason <> 'EXTERNAL'"))
        .isZero();
    // One fill message and one end message per recommendation, never two.
    assertThat(
            count(
                "select count(*) from omega_link_outbox where type = 'FEEDBACK' and source_key like '%|FILLED'"))
        .isEqualTo(
            count("select count(*) from paper_order where status = 'FILLED' and side = 'BUY'"));
    kill();

    String dbFile = out.resolve("omega.db").toString();
    String verify = python("-m", "scripts.link.bridge", "verify", "--db", dbFile);
    Files.writeString(out.resolve("omega-verify.json"), verify);
    assertThat(verify)
        .contains(
            "\"chain_ok\": true", "\"replay_identical\": true", "\"outcome\":", "\"learning\":");

    for (String kind : List.of("CLOSED", "INVALIDATED", "EXPIRED", "DECLINED")) {
      for (String id :
          db.sql(
                  "select recommendation_id from omega_recommendation where state = :s order by created_at limit 3")
              .param("s", kind)
              .query(String.class)
              .list()) {
        String name = kind.toLowerCase(java.util.Locale.ROOT) + "-" + id.substring(0, 12);
        var response = owner().get("/api/v1/owner/omega-link/trace/" + id);
        assertThat(response.statusCode()).isEqualTo(200);
        Files.writeString(out.resolve("trace-auratrade-" + name + ".json"), response.body());
        python(
            "-m",
            "scripts.link.bridge",
            "trace",
            "--db",
            dbFile,
            "--correlation",
            id,
            "--out",
            out.resolve("trace-omega-" + name + ".jsonl").toString());
      }
    }
    String closed = Files.readString(first("trace-omega-closed-"));
    assertThat(closed)
        .contains("\"ENTER\"", "\"FILLED\"", "\"CLOSED\"", "\"outcome\"", "\"maturity\"");

    List<String> summary = new ArrayList<>();
    summary.add("LABELLED SYNTHETIC FIXTURE. Plumbing evidence only, not evidence of an edge.");
    met.forEach((k, v) -> summary.add("scenario: " + k + " (" + v + ")"));
    db.sql(
            """
            select 'recommendations ' || eligibility || ' ' || state || ': ' || count(*)
            from omega_recommendation group by eligibility, state order by 1
            """)
        .query(String.class)
        .list()
        .forEach(summary::add);
    db.sql(
            "select 'inbox ' || type || ' ' || status || ': ' || count(*) from omega_link_inbox group by type, status order by 1")
        .query(String.class)
        .list()
        .forEach(summary::add);
    db.sql(
            "select 'outbox ' || type || ' ' || status || ': ' || count(*) from omega_link_outbox group by type, status order by 1")
        .query(String.class)
        .list()
        .forEach(summary::add);
    db.sql(
            "select 'trades ' || exit_reason || ': ' || count(*) from paper_trade group by exit_reason order by 1")
        .query(String.class)
        .list()
        .forEach(summary::add);
    db.sql(
            "select 'reconciliations ' || status || ': ' || count(*) from omega_link_reconciliation group by status order by 1")
        .query(String.class)
        .list()
        .forEach(summary::add);
    summary.add("bridge processes started: " + bridgeRuns);
    Files.write(out.resolve("summary.txt"), summary);
    summary.forEach(System.out::println);
  }

  private Path first(String prefix) throws IOException {
    try (var files = Files.list(out)) {
      return files
          .filter(f -> f.getFileName().toString().startsWith(prefix))
          .sorted()
          .findFirst()
          .orElseThrow();
    }
  }

  // ---------------------------------------------------------------- fixture

  private void prepare() throws Exception {
    if (Files.exists(out)) {
      try (var files = Files.list(out)) {
        for (Path f : files.toList()) {
          Files.delete(f);
        }
      }
    }
    Files.createDirectories(out);
    pem(KeyPairGenerator.getInstance("Ed25519").generateKeyPair(), "omega");
    pem(KeyPairGenerator.getInstance("Ed25519").generateKeyPair(), "auratrade");
    python(
        "-m",
        "scripts.link.fixture",
        "--seed",
        System.getProperty("omega.seed", "2"),
        "--sessions",
        Integer.toString(SESSIONS),
        "--out",
        out.resolve("fixture.csv").toString());
    for (String line : Files.readAllLines(out.resolve("fixture.csv")).stream().skip(1).toList()) {
      String[] c = line.split(",", -1);
      int s = Integer.parseInt(c[0]);
      while (bars.size() <= s) {
        bars.add(new ArrayList<>());
      }
      bars.get(s)
          .add(
              new Bar(
                  c[1],
                  c[2],
                  new BigDecimal(c[3]),
                  new BigDecimal(c[4]),
                  new BigDecimal(c[5]),
                  new BigDecimal(c[6]),
                  Long.parseLong(c[7]),
                  c[8]));
    }

    postgres =
        new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
    postgres.start();
    var source =
        new DriverManagerDataSource(
            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    db = JdbcClient.create(source);
    tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    at(LocalDate.of(2018, 1, 1), 9, 0);
    proxy = new Proxy();
    startApp();
    days =
        app.getBean(TradingCalendar.class)
            .tradingDaysBetween(LocalDate.of(2018, 1, 1), LocalDate.of(2018, 12, 31))
            .subList(0, SESSIONS + 1);
    for (Bar b : bars.get(0)) {
      instruments.put(b.symbol(), instrument(b.symbol()));
    }
    at(days.get(WARM), 18, 0);
    db.sql(
            """
            insert into paper_account (id, name, screen, initial_capital, cash, max_positions, risk_per_trade,
                max_position, atr_multiple, max_hold_sessions, regime_filter, slippage_bps, go_live_criteria,
                started_on, created_at, status)
            values (:id, 'omega-link-fixture', '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2, 3, 120, false, 5,
                'LABELLED FIXTURE, never goes live', :started, :now, 'ACTIVE')
            """)
        .param("id", ACCOUNT)
        .param("started", days.get(WARM + 1))
        .param("now", Timestamp.from(CLOCK.instant()))
        .update();
    db.sql(
            """
            insert into paper_account_execution_policy (account_id, trading_style, entry_source, revision,
                changed_at, changed_by)
            values (:id, 'SWING', 'RECOMMENDATION_PREVIEW', 1, :now, 'fixture')
            """)
        .param("id", ACCOUNT)
        .param("now", Timestamp.from(CLOCK.instant()))
        .update();
    TestSessions.createUser(
        app.getBean(AppUserRepository.class), "fixture-owner", PASSWORD, Role.OWNER, false);
    var grant =
        owner()
            .postJson(
                "/api/v1/owner/accounts/" + ACCOUNT + "/paper-test/grant",
                "{\"note\":\"labelled synthetic fixture\"}");
    assertThat(grant.statusCode()).as(grant.body()).isEqualTo(200);
  }

  private void startApp() {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.main.allow-bean-definition-overriding=true",
                "--auratrade.paper-test.enabled=true",
                "--auratrade.paper-test.account-id=" + ACCOUNT,
                "--auratrade.paper-test.starts-at=2018-01-01T00:00:00+05:30",
                "--auratrade.paper-test.ends-at=2018-12-31T23:59:00+05:30",
                "--auratrade.jobs.enabled=true",
                "--auratrade.jobs.allowlist=paper-trading-test",
                "--auratrade.jobs.paper-trading.live-delay-ms=3600000",
                "--auratrade.jobs.paper-trading.activity-delay-ms=3600000",
                "--auratrade.omega.link.enabled=true",
                "--auratrade.omega.link.private-key=" + out.resolve("auratrade.pem"),
                "--auratrade.omega.link.key-id=auratrade-fixture",
                "--auratrade.omega.link.peer-public-key=" + out.resolve("omega.pub"),
                "--auratrade.omega.link.peer-key-id=omega-fixture",
                "--auratrade.omega.link.from=2018-01-01",
                "--auratrade.omega.link.to=2018-12-31",
                "--auratrade.omega.link.assumed-spread=0.0008",
                "--auratrade.omega.link.fixture-account-id=" + ACCOUNT));
    bars.get(0)
        .forEach(b -> args.add("--auratrade.omega.link.sectors." + b.symbol() + "=" + b.sector()));
    app =
        new SpringApplicationBuilder(AuraTradeApplication.class, Wiring.class)
            .profiles("paper-test")
            .run(args.toArray(String[]::new));
    proxy.backend = Integer.parseInt(app.getEnvironment().getProperty("local.server.port"));
    owner = null;
    note("auratrade started");
  }

  private TestSessions.Browser owner() throws Exception {
    if (owner == null) {
      owner = new TestSessions.Browser(proxy.backend);
      assertThat(owner.signIn("fixture-owner", PASSWORD).statusCode()).isEqualTo(204);
    }
    return owner;
  }

  private void decide(long order, String verb) throws Exception {
    var r =
        owner()
            .postJson(
                "/api/v1/paper/orders/" + order + "/" + verb, "{\"note\":\"labelled fixture\"}");
    assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
  }

  private void startBridge(String... extra) throws Exception {
    List<String> command =
        new ArrayList<>(
            List.of(
                python,
                "-m",
                "scripts.link.bridge",
                "run",
                "--db",
                out.resolve("omega.db").toString(),
                "--url",
                "http://127.0.0.1:" + proxy.server.getAddress().getPort(),
                "--key",
                out.resolve("omega.pem").toString(),
                "--key-id",
                "omega-fixture",
                "--peer-key",
                out.resolve("auratrade.pub").toString(),
                "--peer-key-id",
                "auratrade-fixture",
                "--poll",
                "0.05",
                "--fixture-clock",
                out.resolve("clock.txt").toString()));
    command.addAll(List.of(extra));
    bridge =
        omega(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(out.resolve("bridge.log").toFile()))
            .start();
    bridgeRuns++;
    note("bridge started, pid " + bridge.pid());
  }

  private void kill() throws Exception {
    bridge.destroyForcibly().waitFor();
    note("bridge killed");
  }

  private ProcessBuilder omega(List<String> command) {
    ProcessBuilder b = new ProcessBuilder(command).directory(repo.toFile());
    b.environment().put("PYTHONPATH", repo.resolve("src") + java.io.File.pathSeparator + repo);
    b.environment().put("PYTHONIOENCODING", "utf-8");
    return b;
  }

  private String python(String... args) throws Exception {
    List<String> command = new ArrayList<>(List.of(python));
    command.addAll(List.of(args));
    Path log = Files.createTempFile("omega", ".log");
    Process p = omega(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    assertThat(p.waitFor(180, TimeUnit.SECONDS)).isTrue();
    String text = Files.readString(log);
    Files.delete(log);
    assertThat(p.exitValue()).as(text).isZero();
    return text;
  }

  private void pem(KeyPair pair, String name) throws IOException {
    Base64.Encoder line = Base64.getMimeEncoder(64, new byte[] {'\n'});
    Files.writeString(
        out.resolve(name + ".pem"),
        "-----BEGIN PRIVATE KEY-----\n"
            + line.encodeToString(pair.getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n");
    Files.writeString(
        out.resolve(name + ".pub"),
        "-----BEGIN PUBLIC KEY-----\n"
            + line.encodeToString(pair.getPublic().getEncoded())
            + "\n-----END PUBLIC KEY-----\n");
  }

  /**
   * Both processes read the same simulated time. No request passes while it moves: on a busy
   * machine the bridge could otherwise make several with one clock moved and the other not, and
   * stop, as it should, after five refusals in a row.
   */
  private void at(LocalDate d, int hour, int minute) throws IOException {
    CLOCK_MOVES.writeLock().lock();
    try {
      moveClock(d, hour, minute);
    } finally {
      CLOCK_MOVES.writeLock().unlock();
    }
  }

  private void moveClock(LocalDate d, int hour, int minute) throws IOException {
    Instant now = d.atTime(LocalTime.of(hour, minute)).atZone(MarketZones.IST).toInstant();
    CLOCK.now = now;
    Path next = out.resolve("clock.next");
    Files.writeString(next, now.toString());
    for (int i = 0; ; i++) {
      try {
        Files.move(
            next,
            out.resolve("clock.txt"),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE);
        return;
      } catch (IOException e) {
        if (i > 100) { // Windows refuses while the other process has it open for a moment
          throw e;
        }
        java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
      }
    }
  }

  /** Waits until Omega has answered everything: all acknowledged, and three more requests since. */
  private void settle() throws Exception {
    long start = System.nanoTime();
    long target = -1;
    while (true) {
      long seen =
          count("select count(*) from omega_link_nonce where seen_at = '" + CLOCK.instant() + "'");
      boolean open =
          count(
                  "select (select count(*) from omega_link_outbox where status = 'PENDING')"
                      + " + (select count(*) from omega_link_inbox where status = 'WAITING')")
              > 0;
      if (open) {
        target = -1;
      } else if (target < 0) {
        target = seen + 3;
      } else if (seen >= target) {
        return;
      }
      assertThat(bridge.isAlive()).as("the bridge is running").isTrue();
      if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(120)) {
        throw new AssertionError("the link did not settle at " + CLOCK.instant() + "; see " + out);
      }
      Thread.sleep(20);
    }
  }

  private void store(LocalDate d, Bar b, Instant ingested) {
    Instant evening = d.atTime(19, 25).atZone(MarketZones.IST).toInstant();
    boolean late =
        !d.equals(CLOCK.instant().atZone(MarketZones.IST).toLocalDate())
            && d.isAfter(days.get(WARM));
    db.sql(
            """
            insert into candle (instrument_id, source, bar_interval, ts, open, high, low, close, volume, ingested_at)
            values (:i, 'UPSTOX', 'DAY', :ts, :o, :h, :l, :c, :v, :at)
            on conflict (instrument_id, source, bar_interval, ts)
            do update set close = :c, high = :h, ingested_at = :at
            """)
        .param("i", instruments.get(b.symbol()))
        .param("ts", Timestamp.from(d.atStartOfDay(MarketZones.IST).toInstant()))
        .param("o", b.open())
        .param("h", b.high())
        .param("l", b.low())
        .param("c", b.close())
        .param("v", b.volume())
        .param("at", Timestamp.from(late ? CLOCK.instant() : evening))
        .update();
  }

  private void severeEvent(String symbol, LocalDate d) {
    news(symbol, "severity", "0.95", d.atTime(8, 0).atZone(MarketZones.IST).toInstant());
    note("severe event for " + symbol + " on " + d);
  }

  private void news(String symbol, String key, String value, Instant published) {
    String id = symbol + "-" + key + "-" + published;
    Timestamp known = Timestamp.from(published.plusSeconds(300));
    long document =
        db.sql(
                """
                insert into market_intelligence_source_document (source_name, external_id, canonical_url, title,
                    published_at, source_seen_at, source_available_at, licence_name, content_hash, raw_payload)
                values ('synthetic', :id, 'https://example.invalid/synthetic', 'SYNTHETIC FIXTURE', :p, :k, :k,
                    'synthetic', :hash, '{}') returning id
                """)
            .param("id", id)
            .param("p", Timestamp.from(published))
            .param("k", known)
            .param("hash", OmegaEnvelope.sha256(id))
            .query(Long.class)
            .single();
    db.sql(
            """
            insert into market_intelligence_event (source_document_id, event_type, materiality, subject_name,
                resolution_status, instrument_id, facts, published_at, source_available_at, created_at)
            values (:doc, 'SYNTHETIC', 'HIGH', :symbol, 'RESOLVED', :i, cast(:facts as jsonb), :p, :k, :k)
            """)
        .param("doc", document)
        .param("symbol", symbol)
        .param("i", instruments.get(symbol))
        .param("facts", "{\"" + key + "\":\"" + value + "\"}")
        .param("p", Timestamp.from(published))
        .param("k", known)
        .update();
  }

  private long instrument(String symbol) {
    long id =
        db.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type, name, isin,
                    tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1, '2018-01-01', '2018-01-01') returning id
                """)
            .param("s", symbol)
            .param("isin", isin(Integer.parseInt(symbol.substring(3))))
            .query(Long.class)
            .single();
    db.sql(
            """
            insert into instrument_provider_key (provider, provider_key, instrument_id, first_seen_on, last_seen_on)
            values ('UPSTOX', :k, :id, '2018-01-01', '2018-01-01')
            """)
        .param("k", "SYNTHETIC|" + symbol)
        .param("id", id)
        .update();
    return id;
  }

  /** A synthetic ISIN with a valid check digit. */
  private static String isin(int n) {
    String body = "IN" + String.format("%09d", 900_000_000 + n);
    StringBuilder digits = new StringBuilder();
    for (char c : body.toCharArray()) {
      digits.append(Character.isLetter(c) ? Integer.toString(c - 'A' + 10) : String.valueOf(c));
    }
    int sum = 0;
    for (int i = digits.length() - 1, k = 0; i >= 0; i--, k++) {
      int v = digits.charAt(i) - '0';
      v = k % 2 == 0 ? v * 2 : v;
      sum += v / 10 + v % 10;
    }
    return body + (10 - sum % 10) % 10;
  }

  private List<Map<String, Object>> orders(String status) {
    return db.sql("select id, side, symbol from paper_order where status = :s order by id")
        .param("s", status)
        .query((rs, n) ->
            Map.<String, Object>of(
                "id", rs.getLong(1), "side", rs.getString(2), "symbol", rs.getString(3)))
        .list();
  }

  private long count(String sql) {
    return db.sql(sql).query(Long.class).single();
  }

  private String one(String sql) {
    return db.sql(sql).query(String.class).single();
  }

  private void met(String scenario, String detail) {
    if (met.putIfAbsent(scenario, detail) == null) {
      note("scenario: " + scenario + " (" + detail + ")");
    }
  }

  private void note(String text) {
    String line = LocalTime.now() + " | " + CLOCK.instant() + " " + text;
    try {
      Files.writeString(
          out.resolve("events.txt"),
          line + "\n",
          java.nio.file.StandardOpenOption.CREATE,
          java.nio.file.StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** Between the two processes: loses replies, and is where an outage shows. */
  private static final java.util.concurrent.locks.ReentrantReadWriteLock CLOCK_MOVES =
      new java.util.concurrent.locks.ReentrantReadWriteLock(true);

  private static final class Proxy {
    final HttpServer server;
    final HttpClient http = HttpClient.newHttpClient();
    volatile int backend;
    volatile int dropReplies;
    volatile int dropped;
    volatile byte[] captured;

    Proxy() throws IOException {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.createContext(
          "/",
          x -> {
            byte[] body = x.getRequestBody().readAllBytes();
            CLOCK_MOVES.readLock().lock();
            try {
              var r =
                  http.send(
                      HttpRequest.newBuilder(
                              URI.create("http://127.0.0.1:" + backend + x.getRequestURI()))
                          .header("Content-Type", "application/json")
                          .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                          .build(),
                      HttpResponse.BodyHandlers.ofByteArray());
              boolean moved = r.body().length > 700;
              if (dropReplies > 0 && moved) {
                dropReplies--;
                dropped++;
                x.sendResponseHeaders(502, -1);
                return;
              }
              if (r.statusCode() == 200) {
                captured = body;
              }
              x.sendResponseHeaders(r.statusCode(), r.body().length == 0 ? -1 : r.body().length);
              if (r.body().length > 0) {
                x.getResponseBody().write(r.body());
              }
            } catch (IOException e) {
              x.sendResponseHeaders(502, -1);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            } finally {
              CLOCK_MOVES.readLock().unlock();
              x.close();
            }
          });
      server.start();
    }
  }

  static final class ManualClock extends Clock {
    volatile Instant now = Instant.parse("2018-01-01T03:30:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @TestConfiguration
  static class Wiring {
    @Bean
    @Primary
    Clock testClock() {
      return CLOCK;
    }

    /** Never contacts a provider. */
    @Primary
    @Bean(name = "candleProvider")
    MarketDataProvider candleProvider() {
      return new MarketDataProvider() {
        @Override
        public String name() {
          return "UPSTOX";
        }

        @Override
        public Set<Interval> supportedIntervals() {
          return EnumSet.of(Interval.DAY);
        }

        @Override
        public List<Candle> candles(String key, Interval interval, LocalDate from, LocalDate to) {
          return List.of();
        }
      };
    }
  }
}
