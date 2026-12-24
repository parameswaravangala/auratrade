package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.paperbroker.PaperTestScope;
import com.auratrade.paperbroker.PaperTradingService;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import com.auratrade.platform.time.MarketZones;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Track B of the link (ADR 0090) against PostgreSQL: the frozen forecast ledger, the owner's
 * activation of one account, and the separation from Track A. The messages in {@code
 * omega/*-track-b.json} files were written by Omega's own code from synthetic values.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "auratrade.omega.link.enabled=true",
      "auratrade.omega.link.track=B",
      "auratrade.omega.link.key-id=track-b-auratrade",
      "auratrade.omega.link.peer-key-id=track-b-omega"
    })
class OmegaTrackBIT extends PostgresIntegrationTest {

  private static final KeyPair OMEGA = OmegaLinkIT.pair();
  private static final KeyPair AURATRADE = OmegaLinkIT.pair();
  private static final LocalDate DAY = LocalDate.parse("2026-12-15");
  private static final String NONE = "none";
  private static final MovedClock CLOCK = new MovedClock();
  private static final JsonMapper JSON_PAGE = JsonMapper.builder().build();

  static final class MovedClock extends Clock {
    volatile Instant now = Instant.EPOCH;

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
  static class Fixed {
    @Bean
    @Primary
    Clock movedClock() {
      return CLOCK;
    }
  }

  @Value("${local.server.port}")
  int port;

  @Autowired JdbcClient jdbc;
  @Autowired OmegaLinkService link;
  @Autowired TrackB trackB;
  @Autowired LiveNews liveNews;
  @Autowired PaperRepository repo;
  @Autowired PaperTradingService trading;
  @Autowired TradingCalendar calendar;
  @Autowired MarketDataProvider provider;
  @Autowired AuditLog audit;
  @Autowired PlatformTransactionManager txm;
  @Autowired AppUserRepository users;

  @DynamicPropertySource
  static void keys(DynamicPropertyRegistry registry) throws IOException {
    Path dir = Files.createTempDirectory("omega-track-b");
    dir.toFile().deleteOnExit();
    registry.add(
        "auratrade.omega.link.private-key",
        () -> OmegaLinkIT.write(dir, "a.pem", AURATRADE.getPrivate().getEncoded()));
    registry.add(
        "auratrade.omega.link.peer-public-key",
        () -> OmegaLinkIT.write(dir, "o.pub", OMEGA.getPublic().getEncoded()));
  }

  @BeforeEach
  void setUp() {
    CLOCK.now = Instant.parse("2026-12-15T14:45:00Z"); // 20:15 IST, after the session
    jdbc.sql(
            "truncate news_shown, omega_recommendation, omega_top10_forecast, omega_news_watch,"
                + " omega_news_picks, omega_live_list, omega_share_news, omega_self_review,"
                + " omega_breaking_news, omega_link_inbox,"
                + " omega_link_outbox, omega_link_nonce, omega_link_observed,"
                + " omega_link_reconciliation, omega_track_b_activation, omega_link_track,"
                + " paper_test_eligibility, paper_order, paper_position, paper_trade, paper_equity,"
                + " paper_account, instrument, candle restart identity cascade")
        .update();
    jdbc.sql("update omega_link_stream set next_seq = 1").update();
  }

  @Test
  void aForecastIsStoredOnceBeforeTheOpenAndClosedByItsOutcome() throws Exception {
    List<Map<String, Object>> sent = fromOmega();
    CLOCK.now = Instant.parse("2026-12-16T03:06:00Z");
    assertThat(deliver(sent.get(0))).containsEntry("1", "STORED");
    TrackB.Forecast f = trackB.forecasts(5).getFirst();
    assertThat(f.session()).isEqualTo("2026-12-16");
    assertThat(f.provenInTime()).isTrue();
    assertThat(f.picks()).hasSize(10).startsWith("SYN01");
    assertThat(f.hits()).isNull();

    // The same session again, with other picks: the first forecast stands.
    Map<String, Object> other = new TreeMap<>(payload(sent.get(0)));
    other.put("model", "changed-after-the-fact");
    deliver(message(2, "TOP10_FORECAST", correlation(sent.get(0)), other));
    assertThat(reason(2)).isEqualTo("FORECAST_FROZEN");
    assertThatThrownBy(
            () -> jdbc.sql("update omega_top10_forecast set model = 'x', picks = '{}'").update())
        .hasMessageContaining("never changed");
    assertThatThrownBy(() -> jdbc.sql("delete from omega_top10_forecast").update())
        .hasMessageContaining("never changed");

    CLOCK.now = Instant.parse("2026-12-16T13:06:00Z");
    Map<String, Object> wrong = new TreeMap<>(payload(sent.get(1)));
    wrong.put("status", "WON");
    deliver(message(3, "TOP10_OUTCOME", correlation(sent.get(1)), wrong));
    assertThat(reason(3)).isEqualTo("OUTCOME");
    deliver(message(4, "TOP10_OUTCOME", correlation(sent.get(1)), payload(sent.get(1))));
    assertThat(reason(4)).isNull();
    f = trackB.forecasts(5).getFirst();
    assertThat(f.hits()).isEqualTo(2);
    assertThat(f.model()).isEqualTo("synthetic");
    assertThat(f.top()).startsWith("SYN09");
    assertThat(count("select count(*) from paper_order")).as("a forecast is no order").isZero();
  }

  @Test
  void theNewsToWatchIsKeptAsReceivedAndIsNoForecastAndNoOrder() throws Exception {
    List<Map<String, Object>> sent = fromOmega("news-track-b");
    assertThat(trackB.latestNews()).isEmpty();
    CLOCK.now = Instant.parse("2026-12-16T03:06:00Z");
    assertThat(deliver(sent.get(0))).containsEntry("1", "STORED");
    TrackB.News n = trackB.latestNews().orElseThrow();
    assertThat(n.session()).isEqualTo("2026-12-16");
    assertThat(n.frozenAt()).isEqualTo("2026-12-16T03:01:00Z");
    assertThat(n.items()).hasSize(2);
    assertThat(n.items().getFirst().headline()).isEqualTo("Synthetic plan for Rs 5,000 crore");
    assertThat(n.items().getFirst().shares())
        .extracting(TrackB.NewsShare::symbol)
        .containsExactly("SYN01", "SYN02");
    assertThat(n.items().getFirst().shares().getFirst().move()).isEqualByComparingTo("0.0123");
    assertThat(n.items().getLast().link()).isNull();

    // A newer version is shown; the one fixed before 09:00 stays as it was.
    CLOCK.now = Instant.parse("2026-12-16T06:01:00Z");
    deliver(sent.get(1));
    n = trackB.latestNews().orElseThrow();
    assertThat(n.madeAt()).isEqualTo("2026-12-16T06:00:00Z");
    assertThat(n.frozenAt()).isEqualTo("2026-12-16T03:01:00Z");
    Map<String, Object> second = new TreeMap<>(payload(sent.get(0)));
    second.put("made_at", "2026-12-16T03:20:00Z");
    deliver(message(3, "NEWS_WATCH", correlation(sent.get(0)), second));
    assertThat(reason(3)).as("one fixed list for a session").isEqualTo("NEWS_FROZEN");

    int seq = 4;
    for (Map.Entry<String, Object> bad :
        Map.<String, Object>of(
                "actionable", "true",
                "label", "BUY",
                "made_at", "2026-12-16T03:31:00Z",
                "session", "2026-12-17",
                "stories", "many",
                "moves", Map.of())
            .entrySet()) {
      Map<String, Object> b = new TreeMap<>(payload(sent.get(0)));
      b.put(bad.getKey(), bad.getValue());
      deliver(message(seq, "NEWS_WATCH", correlation(sent.get(0)), b));
      assertThat(reason(seq++)).as(bad.getKey()).isEqualTo("NEWS");
    }
    Map<String, Object> a = new TreeMap<>(payload(sent.get(0)));
    a.put("provenance", "SYNTHETIC");
    deliver(message(seq, "NEWS_WATCH", correlation(sent.get(0)), a));
    assertThat(reason(seq)).isEqualTo("TRACK");
    assertThatThrownBy(() -> jdbc.sql("update omega_news_watch set stories = 0").update())
        .hasMessageContaining("never changed");
    assertThatThrownBy(() -> jdbc.sql("delete from omega_news_watch").update())
        .hasMessageContaining("never changed");
    assertThat(trackB.forecasts(5)).isEmpty();
    assertThat(count("select count(*) from paper_order")).isZero();
  }

  @Test
  void theListMadeWithNewsIsStoredOnceBesideTheForecast() throws Exception {
    Map<String, Object> sent = fromOmega("news-picks-track-b").getFirst();
    CLOCK.now = Instant.parse("2026-12-16T03:22:00Z");
    assertThat(deliver(sent)).containsEntry("1", "STORED");
    TrackB.NewsPicks p = trackB.newsPicks(5).getFirst();
    assertThat(p.session()).isEqualTo("2026-12-16");
    assertThat(p.provenInTime()).isTrue();
    assertThat(p.picks()).hasSize(10);
    assertThat(p.picks().getFirst())
        .isEqualTo(new TrackB.NewsPick("SYN42", 42, "Rs 900 crore order", "NSE", "its own filing"));
    assertThat(p.picks().getLast().headline()).isNull();

    Map<String, Object> second = new TreeMap<>(payload(sent));
    second.put("made_at", "2026-12-16T03:21:30Z");
    deliver(message(2, "NEWS_PICKS", correlation(sent), second));
    assertThat(reason(2)).isEqualTo("NEWS_PICKS_FROZEN");
    int seq = 3;
    for (Map.Entry<String, Object> bad :
        Map.<String, Object>of(
                "actionable", "true",
                "label", "BUY",
                "made_at", "2026-12-16T03:30:01Z",
                "session", "2026-12-17",
                "items", Map.of())
            .entrySet()) {
      Map<String, Object> b = new TreeMap<>(payload(sent));
      b.put(bad.getKey(), bad.getValue());
      deliver(message(seq, "NEWS_PICKS", correlation(sent), b));
      assertThat(reason(seq++)).as(bad.getKey()).isEqualTo("NEWS_PICKS");
    }
    assertThatThrownBy(() -> jdbc.sql("delete from omega_news_picks").update())
        .hasMessageContaining("never changed");
    assertThat(trackB.forecasts(5)).as("it never stands in for the forecast").isEmpty();
    assertThat(count("select count(*) from paper_order")).isZero();
  }

  @Test
  void newsByCompanyIsKeptAsReceivedAndNeverBecomesAnOrder() throws Exception {
    Map<String, Object> sent = fromOmega("share-news-track-b").getFirst();
    CLOCK.now = Instant.parse("2026-12-16T05:01:00Z");
    assertThat(deliver(sent)).containsEntry("1", "STORED");
    assertThat(
            jdbc.sql(
                    "select symbol || ' ' || effect || ' ' || grave from omega_share_news"
                        + " order by place")
                .query(String.class)
                .list())
        .containsExactly("SYN42 good false", "SYN43 bad true", "SYN44 unclear false");
    assertThat(count("select count(*) from omega_share_news where link is null")).isEqualTo(2);

    Map<String, Object> story =
        new TreeMap<>(OmegaEnvelope.map(OmegaEnvelope.map(payload(sent), "items"), "01"));
    int seq = 2;
    for (Map.Entry<String, String> bad :
        Map.of(
                "effect", "buy",
                "grave", "true",
                "at", "2026-12-16T05:00:01Z",
                "link", "javascript:alert(1)",
                "symbol", " ")
            .entrySet()) {
      Map<String, Object> changed = new TreeMap<>(story);
      changed.put(bad.getKey(), bad.getValue());
      Map<String, Object> b = new TreeMap<>(payload(sent));
      b.put("items", Map.of("01", changed));
      deliver(message(seq, "SHARE_NEWS", correlation(sent), b));
      assertThat(reason(seq++)).as(bad.getKey()).isEqualTo("SHARE_NEWS");
    }
    Map<String, Object> order = new TreeMap<>(payload(sent));
    order.put("actionable", "true");
    deliver(message(seq, "SHARE_NEWS", correlation(sent), order));
    assertThat(reason(seq)).isEqualTo("SHARE_NEWS");
    assertThat(count("select count(*) from omega_share_news")).isEqualTo(3);
    assertThatThrownBy(() -> jdbc.sql("delete from omega_share_news").update())
        .hasMessageContaining("never changed");
    assertThat(count("select count(*) from paper_order")).isZero();
  }

  @Test
  void omegasReviewOfItselfIsKeptOncePerSessionAndNeverBecomesAnOrder() throws Exception {
    Map<String, Object> sent = fromOmega("self-review-track-b").getFirst();
    CLOCK.now = Instant.parse("2026-12-16T13:01:00Z");
    assertThat(trackB.selfReviews(5)).isEmpty();
    int seq = 1;
    for (Map.Entry<String, Object> bad :
        Map.<String, Object>of(
                "using", "buy_everything",
                "made_at", "2026-12-16T09:59:00Z",
                "market", "up",
                "sessions", "-1",
                "actionable", "true",
                "leads", Map.of("plain", "0.00100000"),
                "change", Map.of("day", "2026-12-16", "rule", "none", "why", "x"),
                "missed", Map.of("02", Map.of("symbol", "A", "gain", "0.10000000", "why", "x")))
            .entrySet()) {
      Map<String, Object> b = new TreeMap<>(payload(sent));
      b.put(bad.getKey(), bad.getValue());
      deliver(message(seq, "SELF_REVIEW", correlation(sent), b));
      assertThat(reason(seq++)).as(bad.getKey()).isEqualTo("SELF_REVIEW");
    }
    assertThat(count("select count(*) from omega_self_review")).isZero();
    deliver(message(seq++, "SELF_REVIEW", correlation(sent), payload(sent)));

    TrackB.SelfReview r = trackB.selfReviews(5).getFirst();
    assertThat(r.session()).hasToString("2026-12-16");
    assertThat(r.result()).isEqualByComparingTo("-0.0115");
    assertThat(r.market()).isEqualByComparingTo("0.0012");
    assertThat(r.sessions()).isEqualTo(1);
    assertThat(r.nextLook()).isEqualTo(40);
    assertThat(r.change()).isNull();
    assertThat(r.picks()).extracting(TrackB.Reviewed::symbol).containsExactly("SYN42", "SYN43");
    assertThat(r.picks().getFirst().why()).startsWith("it had already jumped");
    assertThat(r.picks().get(1).headline()).isNull();
    assertThat(r.missed().getFirst().why()).isEqualTo("its news came during the session");
    assertThat(r.tried()).hasSize(8).filteredOn(t -> t.result() == null).hasSize(1);

    Map<String, Object> second = new TreeMap<>(payload(sent));
    second.put("made_at", "2026-12-16T13:00:30Z");
    second.put(
        "change", Map.of("day", "2026-12-16", "rule", "no_jumpers+fresh_only", "why", "better"));
    deliver(message(seq, "SELF_REVIEW", correlation(sent), second));
    assertThat(reason(seq)).isEqualTo("SELF_REVIEW_FROZEN");
    assertThatThrownBy(() -> jdbc.sql("delete from omega_self_review").update())
        .hasMessageContaining("never changed");
    assertThat(count("select count(*) from paper_order")).isZero();
  }

  @Test
  void theLiveFeedJoinsWhatWasSentAndMarksWhatIsListed() throws Exception {
    assertThat(liveNews.view().receivedAt()).isNull();
    CLOCK.now = Instant.parse("2026-12-16T05:01:00Z");
    deliver(fromOmega("share-news-track-b").getFirst());
    Map<String, Object> list = fromOmega("live-list-track-b").getFirst();
    deliver(message(2, "LIVE_LIST", correlation(list), payload(list)));

    LiveNews.View view = liveNews.view();
    assertThat(view.receivedAt()).isEqualTo(CLOCK.now);
    assertThat(view.stories())
        .extracting(s -> s.shares().getFirst())
        .extracting(s -> s.symbol() + " " + s.effect() + " " + s.grave() + " " + s.action())
        .containsExactly(
            "SYN42 good false BUY", "SYN43 bad true AVOID", "SYN44 unclear false WATCH");
    jdbc.sql(
            """
            insert into omega_share_news (message_id, place, made_at, received_at, symbol, at,
                headline, link, source, reason, effect, grave)
            select message_id, '99', made_at + interval '1 second', received_at, symbol, at,
                'Correction, too small to matter: ' || headline, link, source, reason, 'unclear',
                false
            from omega_share_news where symbol = 'SYN43'
            """)
        .update();
    assertThat(liveNews.view().stories())
        .filteredOn(s -> s.shares().getFirst().symbol().equals("SYN43"))
        .singleElement()
        .satisfies(s -> {
          assertThat(s.headline()).startsWith("Correction, ");
          assertThat(s.shares().getFirst().effect()).isEqualTo("unclear");
        });
    LiveNews.Share first = view.stories().getFirst().shares().getFirst();
    assertThat(first.listed()).isTrue();
    assertThat(first.held()).isFalse();
    assertThat(view.stories()).noneMatch(LiveNews.Story::world);
    assertThat(view.stories())
        .as("published by its own clock, received by ours")
        .allSatisfy(s -> assertThat(s.receivedAt()).isEqualTo(CLOCK.now).isAfter(s.at()));

    String id = view.stories().getFirst().id();
    Instant received = CLOCK.now;
    CLOCK.now = received.plusSeconds(90);
    assertThat(liveNews.shown(List.of(id, id, "no such story"))).isEqualTo(1);
    CLOCK.now = received.plusSeconds(900);
    assertThat(liveNews.shown(List.of(id))).as("only the first time counts").isZero();
    assertThat(liveNews.view().stories())
        .extracting(LiveNews.Story::shownAt)
        .containsExactly(received.plusSeconds(90), null, null);
    assertThatThrownBy(() -> jdbc.sql("update news_shown set shown_at = now()").update())
        .hasMessageContaining("never changed");
    assertThatThrownBy(() -> liveNews.shown(java.util.Collections.nCopies(101, id)))
        .isInstanceOf(IllegalArgumentException.class);

    CLOCK.now = Instant.parse("2026-12-17T04:45:00Z");
    assertThat(liveNews.view().stories())
        .as("a day later only the newest is left, and yesterday's list no longer counts")
        .singleElement()
        .satisfies(s -> assertThat(s.shares().getFirst().listed()).isFalse());
  }

  @Test
  void theListDuringTheSessionShowsItsNewestVersionAndKeepsEveryOne() throws Exception {
    assertThat(trackB.liveList()).isEmpty();
    List<Map<String, Object>> sent = fromOmega("live-list-track-b");
    CLOCK.now = Instant.parse("2026-12-16T05:01:00Z");
    assertThat(deliver(sent.get(0))).containsEntry("1", "STORED");
    TrackB.LiveList first = trackB.liveList().orElseThrow();
    assertThat(first.picks()).hasSize(10);
    TrackB.LivePick added = first.picks().getFirst();
    assertThat(added.symbol()).isEqualTo("SYN42");
    assertThat(added.movedBefore()).isEqualByComparingTo("0.0525");
    assertThat(added.morning()).isFalse();
    assertThat(first.picks().getLast().morning()).isTrue();
    assertThat(first.dropped())
        .containsExactly(new TrackB.Dropped("SYN10", "other shares with news rank higher"));

    CLOCK.now = Instant.parse("2026-12-16T06:01:00Z");
    assertThat(deliver(sent.get(1))).containsEntry("2", "STORED");
    TrackB.LiveList now = trackB.liveList().orElseThrow();
    assertThat(now.madeAt()).isEqualTo("2026-12-16T06:00:00Z");
    assertThat(now.left())
        .as("why a share left stays known after the next version")
        .containsAll(first.dropped())
        .containsAll(now.dropped());
    assertThat(now.picks().getLast().morning()).isFalse();
    assertThat(now.picks().getLast().movedBefore()).as("not known").isNull();
    assertThat(count("select count(*) from omega_live_list")).isEqualTo(2);

    int seq = 3;
    for (Map.Entry<String, Object> bad :
        Map.<String, Object>of(
                "actionable", "true",
                "label", "BUY",
                "made_at", "2026-12-16T03:30:00Z",
                "session", "2026-12-17",
                "dropped", Map.of("SYN01", "still listed"),
                "items", Map.of())
            .entrySet()) {
      Map<String, Object> b = new TreeMap<>(payload(sent.get(1)));
      b.put(bad.getKey(), bad.getValue());
      deliver(message(seq, "LIVE_LIST", correlation(sent.get(1)), b));
      assertThat(reason(seq++)).as(bad.getKey()).isEqualTo("LIVE_LIST");
    }
    assertThatThrownBy(() -> jdbc.sql("delete from omega_live_list").update())
        .hasMessageContaining("never changed");
    assertThat(trackB.newsPicks(5)).as("it never stands in for the morning list").isEmpty();
    assertThat(count("select count(*) from paper_order")).isZero();
  }

  @Test
  void onlyTheNewestBreakingHeadlinesAreShown() throws Exception {
    assertThat(trackB.latestBreaking().madeAt()).isNull();
    CLOCK.now = Instant.parse("2026-12-16T18:01:00Z");
    List<Map<String, Object>> sent = fromOmega("breaking-track-b");
    deliver(sent.get(0));
    TrackB.Breaking b = trackB.latestBreaking();
    assertThat(b.madeAt()).isEqualTo("2026-12-16T18:00:00Z");
    assertThat(b.items()).hasSize(2);
    assertThat(b.items().getFirst().headline()).isEqualTo("Synthetic oil prices fall");
    assertThat(b.items().getFirst().publishers()).isEqualTo(3);
    assertThat(b.items().getLast().link()).isNull();
    Map<String, Object> posing = new TreeMap<>(payload(sent.get(1)));
    posing.put("actionable", "true");
    deliver(message(2, "BREAKING_NEWS", correlation(sent.get(1)), posing));
    assertThat(reason(2)).isEqualTo("BREAKING");
    CLOCK.now = Instant.parse("2026-12-16T18:11:00Z");
    deliver(message(3, "BREAKING_NEWS", correlation(sent.get(1)), payload(sent.get(1))));
    assertThat(reason(3)).isNull();
    assertThat(trackB.latestBreaking().items()).as("nothing is breaking any more").isEmpty();
    assertThatThrownBy(() -> jdbc.sql("delete from omega_breaking_news").update())
        .hasMessageContaining("never changed");
  }

  @Test
  void aLateForecastIsNeverShownAsMadeInTime() throws Exception {
    Map<String, Object> first = fromOmega().getFirst();
    Map<String, Object> late = new TreeMap<>(payload(first));
    late.put("issued_at", "2026-12-16T03:30:01Z");
    CLOCK.now = Instant.parse("2026-12-16T03:31:00Z");
    deliver(message(1, "TOP10_FORECAST", correlation(first), late));
    assertThat(reason(1)).isEqualTo("AFTER_CUTOFF");
    // It claims 03:05 but reached this server after the cutoff, so nothing here proves the claim.
    deliver(message(2, "TOP10_FORECAST", correlation(first), payload(first)));
    assertThat(trackB.forecasts(5).getFirst().provenInTime()).isFalse();
  }

  @Test
  void nothingTradesUntilTheOwnerActivatesAnEligibleAccount() throws Exception {
    share();
    long account = account("operational");
    enter(1, "d1", Instant.parse("2026-12-15T14:44:00Z"));
    assertThat(state("d1")).isEqualTo("RESEARCH_ONLY");
    assertThat(count("select count(*) from paper_order")).isZero();

    trackB.set(account, true, "start paper research", "owner");
    String id = enter(2, "d2", Instant.parse("2026-12-15T14:44:00Z"));
    assertThat(state("d2")).isEqualTo("PROPOSED");
    assertThat(
            one(
                "select eligibility from omega_recommendation where recommendation_id = '"
                    + id
                    + "'"))
        .isEqualTo("PAPER_TRACK_B");
    assertThat(one("select status from paper_order"))
        .as("waits for a decision")
        .isEqualTo("PROPOSED");
    assertThat(one("select detail from paper_order")).contains("TRACK B RESEARCH", "not qualified");
    trading.decide(count("select id from paper_order"), false, "owner", "no");
    pull();
    assertThat(
            one(
                "select payload from omega_link_outbox where type = 'FEEDBACK' order by seq desc"
                    + " limit 1"))
        .contains("\"provenance\":\"PROSPECTIVE\"", "\"state\":\"REJECTED\"");

    trackB.set(account, false, "stop", "owner");
    enter(3, "d3", Instant.parse("2026-12-15T14:44:00Z"));
    assertThat(state("d3")).isEqualTo("RESEARCH_ONLY");
    assertThat(count("select count(*) from paper_order")).isEqualTo(1);
    assertThat(count("select count(*) from audit_event where action like 'TRACK_B_%'"))
        .isGreaterThanOrEqualTo(2);
  }

  @Test
  void aRecommendationFromBeforeAResetNeverTradesAfterIt() throws Exception {
    share();
    long account = account("reset");
    trackB.set(account, true, "on", "owner");
    jdbc.sql("update paper_account set reset_epoch = reset_epoch + 1, last_reset_at = :at")
        .param("at", Timestamp.from(Instant.parse("2026-12-15T14:30:00Z")))
        .update();
    enter(1, "old", Instant.parse("2026-12-15T14:29:00Z"));
    enter(2, "new", Instant.parse("2026-12-15T14:31:00Z"));
    assertThat(state("old")).isEqualTo("BLOCKED");
    assertThat(state("new")).isEqualTo("PROPOSED");
  }

  /** The reset itself is covered by PortfolioResetsIT; here its effect on the link. */
  @Test
  void aResetEndsALiveRecommendationOnceAndTellsOmega() throws Exception {
    share();
    long account = account("reset-live");
    trackB.set(account, true, "on", "owner");
    String id = enter(1, "live", Instant.parse("2026-12-15T14:44:00Z"));
    assertThat(state("live")).isEqualTo("PROPOSED");
    jdbc.sql("delete from paper_order where account_id = :a").param("a", account).update();
    jdbc.sql("update paper_account set reset_epoch = reset_epoch + 1, last_reset_at = :at")
        .param("at", Timestamp.from(CLOCK.now))
        .update();
    pull();
    pull();
    assertThat(state("live")).isEqualTo("DECLINED");
    assertThat(
            jdbc.sql("select payload from omega_link_outbox where type = 'FEEDBACK'")
                .query(String.class)
                .list())
        .singleElement()
        .asString()
        .contains(id, "\"state\":\"REJECTED\"", "ACCOUNT_RESET");
    assertThat(count("select count(*) from paper_order")).isZero();
  }

  @Test
  void protectedPausedAndScopedAccountsCannotBeActivated() {
    long evidence = account("evidence");
    jdbc.sql(
            "insert into paper_test_eligibility (account_id, purpose, granted_by, note)"
                + " values (:a, 'PAPER_TEST', 'owner', 'test')")
        .param("a", evidence)
        .update();
    assertThatThrownBy(() -> trackB.set(evidence, true, "x", "owner"))
        .hasMessageContaining("protected");
    long paused = account("paused");
    jdbc.sql("update paper_account set status = 'PAUSED' where id = :a")
        .param("a", paused)
        .update();
    assertThatThrownBy(() -> trackB.set(paused, true, "x", "owner")).hasMessageContaining("PAUSED");
    long ordinary = account("ordinary");
    var scope = PaperTestScope.of(true, ordinary, "2026-12-15", "2026-12-18");
    var scoped = new TrackB(jdbc, repo, new PaperScopeGuard(scope), audit, txm, CLOCK);
    assertThatThrownBy(() -> scoped.set(ordinary, true, "x", "owner"))
        .hasMessageContaining("OM-27");
    assertThatThrownBy(() -> trackB.set(ordinary, true, " ", "owner")).hasMessageContaining("note");
    trackB.set(ordinary, true, "x", "owner");
    long second = account("second");
    assertThatThrownBy(() -> trackB.set(second, true, "x", "owner"))
        .hasMessageContaining("Turn Track B off");
  }

  @Test
  void trackAOutputAndTrackAMarketDataNeverMixWithTrackB() throws Exception {
    share();
    trackB.set(account("mix"), true, "on", "owner");
    Map<String, Object> a = OmegaLinkIT.recommendation("ENTER", "ACME", NONE, "a");
    deliver(message(1, "ENTER", (String) a.get("recommendation_id"), a));
    assertThat(reason(1)).isEqualTo("TRACK");
    Map<String, Object> f = new TreeMap<>(payload(fromOmega().getFirst()));
    f.put("provenance", "SYNTHETIC");
    deliver(message(2, "TOP10_FORECAST", correlation(fromOmega().getFirst()), f));
    assertThat(reason(2)).isEqualTo("TRACK");
    pull();
    assertThat(
            count(
                "select count(*) from omega_link_outbox where type in"
                    + " ('CONFIG', 'OBSERVATIONS')"))
        .as("Track B is sent no market data")
        .isZero();
    assertThat(one("select track from omega_link_track")).isEqualTo("B");
    jdbc.sql("update omega_link_track set track = 'A'").update();
    assertThatThrownBy(this::pull).hasMessageContaining("CROSS_TRACK");
  }

  @Test
  void theTracksCannotShareAConfiguration() {
    assertThat(properties("B", "track-b-a", "track-b-o", 0, null).trackB()).isTrue();
    assertThatThrownBy(() -> properties("B", "auratrade", "omega", 0, null))
        .hasMessageContaining("key ids");
    assertThatThrownBy(() -> properties("B", "track-b-a", "track-b-o", 1, null))
        .hasMessageContaining("fixture-account-id");
    assertThatThrownBy(() -> properties("A", "track-b-a", "track-b-o", 0, null))
        .hasMessageContaining("Track A");
    assertThatThrownBy(() -> properties("A", "a", "o", 0, LocalDate.parse("2020-01-01")))
        .as("the Track A date limit is unchanged")
        .hasMessageContaining("2019-12-31");
  }

  @Test
  void onlyTheOwnerSwitchesTrackB() throws Exception {
    long account = account("http");
    String body = "{\"accountId\":" + account + ",\"active\":true,\"note\":\"go\"}";
    String path = "/api/v1/owner/omega-link/track-b";
    String holder = "track-user-" + System.nanoTime();
    TestSessions.createUser(users, holder, "track password", Role.ACCOUNT_USER, false);
    var visitor = new TestSessions.Browser(port);
    visitor.signIn(holder, "track password");
    assertThat(visitor.postJson(path, body).statusCode()).isEqualTo(403);
    assertThat(trackB.account()).isZero();
    String name = "track-owner-" + System.nanoTime();
    TestSessions.createUser(users, name, "track password", Role.OWNER, false);
    var owner = new TestSessions.Browser(port);
    owner.signIn(name, "track password");
    assertThat(owner.postJson(path, body).statusCode()).isEqualTo(200);
    assertThat(owner.get(path).body()).contains("\"active\":true", name);
    String news = "/api/v1/owner/omega-link/live-news";
    assertThat(owner.get(news).body()).contains("\"stories\":[]");
    assertThat(visitor.get(news).statusCode()).isEqualTo(403);
    assertThat(owner.postJson(news + "/shown", "{\"ids\":[]}").body()).contains("\"added\":0");
    assertThat(visitor.postJson(news + "/shown", "{\"ids\":[]}").statusCode()).isEqualTo(403);
    assertThat(owner.postJson(path, body.replace("\"go\"", "\"\"")).statusCode()).isEqualTo(400);
  }

  @Test
  void theStockPageShowsWhatIsHeldAboutOneShare() throws Exception {
    share();
    CLOCK.now = Instant.parse("2026-12-16T05:01:00Z");
    deliver(fromOmega("share-news-track-b").getFirst());
    Map<String, Object> list = fromOmega("live-list-track-b").getFirst();
    deliver(message(2, "LIVE_LIST", correlation(list), payload(list)));
    jdbc.sql("update instrument set trading_symbol = 'SYN42' where trading_symbol = 'ACME'")
        .update();
    jdbc.sql(
            """
            insert into instrument_provider_key (provider, provider_key, instrument_id,
                first_seen_on, last_seen_on)
            select :provider, 'NSE_EQ|' || isin, id, '2026-01-01', '2026-01-01' from instrument
            """)
        .param("provider", provider.name())
        .update();
    jdbc.sql(
            """
            with d as (
              insert into market_intelligence_source_document (source_name, external_id,
                  canonical_url, title, published_at, source_seen_at, licence_name, content_hash,
                  raw_payload)
              select 'NSE Corporate Announcements', 'page-' || n, u, 'SYN', '2026-12-16T04:00:00Z',
                     '2026-12-16T04:01:00Z', 'test', repeat(n::text, 64),
                     '{"description":"New plant"}'::jsonb
              from (values (1, 'https://example.com/a.pdf'), (2, 'https://example.com/a.pdf'),
                    (3, 'https://example.com/b.pdf')) v(n, u)
              returning id)
            insert into market_intelligence_event (source_document_id, event_type, materiality,
                subject_name, resolution_status, instrument_id)
            select d.id, 'CORPORATE_ANNOUNCEMENT', 'UNKNOWN', 'SYN', 'RESOLVED', i.id
            from d, instrument i where i.trading_symbol = 'SYN42'
            """)
        .update();
    jdbc.sql(
            """
            with n as (
              insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                  name, tick_size, lot_size, first_seen_on, last_seen_on)
              values ('NSE', 'INDEX', 'NIFTY', 'INDEX', 'INDEX', 'Nifty 50', 0, 0,
                      '2026-01-01', '2026-01-01')
              returning id)
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            select n.id, c.bar_interval, c.source, c.ts, c.open, c.high, c.low, c.close, 0,
                   c.ingested_at
            from n, candle c
            """)
        .update();
    String name = "page-user-" + System.nanoTime();
    TestSessions.createUser(users, name, "track password", Role.ACCOUNT_USER, false);
    var visitor = new TestSessions.Browser(port);
    visitor.signIn(name, "track password");
    TestSessions.createUser(users, name + "-o", "track password", Role.OWNER, false);
    var owner = new TestSessions.Browser(port);
    owner.signIn(name + "-o", "track password");
    String page = "/api/v1/market/stocks/syn42/";

    JsonNode filings = JSON_PAGE.readTree(visitor.get(page + "filings").body());
    assertThat(filings).as("the same document twice is one filing").hasSize(2);
    assertThat(filings.toString())
        .contains("https://example.com/a.pdf", "https://example.com/b.pdf", "New plant");
    assertThat(
            JSON_PAGE.readTree(visitor.get(page + "candles?from=2026-12-01&to=2026-12-15").body()))
        .hasSizeGreaterThan(5);
    assertThat(visitor.get(page + "ranks").body()).isEqualTo("[]");
    var overview = visitor.get(page + "overview");
    assertThat(overview.statusCode()).as(overview.body()).isEqualTo(200);
    assertThat(overview.body()).contains("\"symbol\":\"SYN42\"");
    for (String part : List.of("company", "peers", "options")) {
      assertThat(visitor.get(page + part).statusCode()).as(part + ", fetches off").isEqualTo(503);
    }
    assertThat(visitor.get("/api/v1/market/stocks/NOPE/filings").statusCode()).isEqualTo(404);

    String omega = "/api/v1/owner/stocks/SYN42/omega";
    assertThat(visitor.get(omega).statusCode()).isEqualTo(403);
    JsonNode view = JSON_PAGE.readTree(owner.get(omega).body());
    assertThat(view.path("listSession").asString()).isEqualTo("2026-12-16");
    assertThat(view.path("live").path("place").asInt()).isEqualTo(1);
    assertThat(view.path("morning").isNull()).isTrue();
    assertThat(view.path("stories").get(0).path("effect").asString()).isEqualTo("good");
  }

  // ---------------------------------------------------------------- fixtures

  private static OmegaLinkProperties properties(
      String track, String key, String peer, long fixture, LocalDate to) {
    boolean a = track.equals("A");
    return new OmegaLinkProperties(
        true,
        Path.of("a"),
        key,
        Path.of("b"),
        peer,
        a ? Map.of("A", "S", "B", "S", "C", "S", "D", "S") : null,
        a ? LocalDate.parse("2018-01-01") : null,
        a && to == null ? LocalDate.parse("2018-12-31") : to,
        null,
        fixture,
        track,
        null,
        null,
        null);
  }

  private long account(String name) {
    return trading
        .open(
            new PaperRepository.Account(
                0,
                name,
                "52w-high-breakout",
                new BigDecimal("1000000"),
                new BigDecimal("1000000"),
                10,
                new BigDecimal("0.01"),
                new BigDecimal("0.20"),
                BigDecimal.valueOf(3),
                120,
                false,
                5,
                "test criteria",
                DAY,
                true,
                "ACTIVE"))
        .id();
  }

  /** One share with 60 flat sessions up to {@link #DAY}. */
  private void share() {
    long id =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EQ', 'ACME', 'EQ', 'EQ', 'ACME LTD', 'INE000A01004', 0.05, 1,
                        '2026-01-01', '2026-01-01')
                returning id
                """)
            .query(Long.class)
            .single();
    List<LocalDate> days = calendar.tradingDaysBetween(DAY.minusDays(95), DAY);
    for (LocalDate day : days) {
      jdbc.sql(
              """
              insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                  volume, ingested_at)
              values (:id, 'DAY', :source, :ts, 100, 101, 99, 100, 200000, :ts)
              """)
          .param("id", id)
          .param("source", provider.name())
          .param("ts", Timestamp.from(day.atStartOfDay(MarketZones.IST).toInstant()))
          .update();
    }
  }

  private String enter(long seq, String decision, Instant issued) {
    Map<String, Object> b =
        new TreeMap<>(OmegaLinkIT.recommendation("ENTER", "ACME", NONE, decision));
    b.put("provenance", TrackB.PROVENANCE);
    b.put("created_at", OmegaEnvelope.iso(issued));
    b.put("valid_until", OmegaEnvelope.iso(CLOCK.now.plus(Duration.ofDays(4))));
    String id = (String) b.get("recommendation_id");
    deliver(message(seq, "ENTER", id, b));
    return id;
  }

  private String state(String decision) {
    String id = OmegaEnvelope.digest(List.of("recommendation", "ENTER", decision, NONE, "ACME"));
    return jdbc.sql("select state from omega_recommendation where recommendation_id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  private static List<Map<String, Object>> fromOmega() throws IOException {
    return fromOmega("top10-track-b");
  }

  private static List<Map<String, Object>> fromOmega(String name) throws IOException {
    try (var in = OmegaTrackBIT.class.getResourceAsStream("/omega/" + name + ".json")) {
      JsonNode all = JsonMapper.builder().build().readTree(in);
      return java.util.stream.IntStream.range(0, all.size())
          .mapToObj(i -> OmegaEnvelope.parse(all.get(i).toString()))
          .toList();
    }
  }

  private static Map<String, Object> payload(Map<String, Object> message) {
    return OmegaEnvelope.map(message, "payload");
  }

  private static String correlation(Map<String, Object> message) {
    return OmegaEnvelope.text(message, "correlation_id");
  }

  private static Map<String, Object> message(
      long seq, String type, String correlation, Map<String, Object> payload) {
    Map<String, Object> m = new TreeMap<>(OmegaLinkIT.message(seq, type, correlation, payload));
    m.put("created_at", OmegaEnvelope.iso(CLOCK.now));
    return m;
  }

  private Map<String, Object> deliver(Map<String, Object> message) {
    return OmegaEnvelope.map(
        call("DELIVER", Map.of("messages", Map.of("00000", message))), "receipts");
  }

  private void pull() {
    call("PULL", Map.of("after", "0", "results", Collections.emptyMap()));
  }

  private Map<String, Object> call(String type, Map<String, Object> payload) {
    byte[] reply =
        link.exchange(
            OmegaEnvelope.seal(
                type,
                OmegaLinkIT.nonce(),
                "omega",
                "auratrade",
                "track-b-omega",
                OMEGA.getPrivate(),
                CLOCK.now,
                payload));
    return OmegaEnvelope.open(
            reply,
            "auratrade",
            "omega",
            "track-b-auratrade",
            AURATRADE.getPublic(),
            CLOCK.now,
            Duration.ofMinutes(1))
        .payload();
  }

  private String reason(long seq) {
    return jdbc.sql("select coalesce(reason, '') from omega_link_inbox where seq = :s")
        .param("s", seq)
        .query(String.class)
        .optional()
        .filter(r -> !r.isEmpty())
        .orElse(null);
  }

  private String one(String sql) {
    return jdbc.sql(sql).query(String.class).single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }
}
