package com.auratrade.omegabridge;

import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * One feed of the news Omega sent in the last day: by company, linked by theme, and the headlines
 * several publishers carry. It marks the shares someone holds or Omega lists. Reading matter only.
 */
@Service
class LiveNews {
  private static final Duration WINDOW = Duration.ofHours(24);
  private static final int MOST = 100;

  /** Company filings: their headlines repeat, so the company is part of what makes one unique. */
  private static final Set<String> FILINGS = Set.of("NSE", "NSE_RESULTS", "NSE_ACTIONS", "BSE");

  private static final Set<String> WORLD =
      Set.of(
          "FED",
          "BOE",
          "UN",
          "WTO",
          "BBC_BUSINESS",
          "BBC_WORLD",
          "CNBC_TOP",
          "CNBC_WORLD",
          "GUARDIAN_BUSINESS",
          "ALJAZEERA",
          "NYT_BUSINESS",
          "OILPRICE",
          "ET_WORLD",
          "HINDU_WORLD");

  record Share(String symbol, String reason, boolean held, boolean listed) {}

  /**
   * @param effect good, bad or unclear for the shares named; null when nothing was read into it
   * @param publishers how many carry it, when Omega counted; else 0
   */
  record Story(
      String id,
      String headline,
      String link,
      Instant at,
      String sources,
      boolean world,
      String effect,
      boolean grave,
      int publishers,
      List<Share> shares) {}

  record View(Instant asOf, Instant receivedAt, List<Story> stories) {}

  private final JdbcClient jdbc;
  private final TrackB trackB;
  private final PaperRepository paper;
  private final Clock clock;

  LiveNews(JdbcClient jdbc, TrackB trackB, PaperRepository paper, Clock clock) {
    this.jdbc = jdbc;
    this.trackB = trackB;
    this.paper = paper;
    this.clock = clock;
  }

  View view() {
    Instant now = clock.instant();
    Instant since = now.minus(WINDOW);
    Map<String, Draft> drafts = new LinkedHashMap<>();
    jdbc.sql(
            """
            select headline, link, at, source, symbol, reason, effect, grave from omega_share_news
            where at > :since and at <= :now order by at, message_id, place
            """)
        .param("since", Timestamp.from(since))
        .param("now", Timestamp.from(now))
        .query(rs -> {
          String source = rs.getString(4);
          String symbol = rs.getString(5);
          Draft d =
              draft(
                  drafts,
                  rs.getString(1),
                  FILINGS.contains(source) ? symbol : "",
                  rs.getString(2),
                  rs.getTimestamp(3).toInstant());
          d.sources.add(source);
          d.shares.putIfAbsent(symbol, rs.getString(6));
          d.read(rs.getString(7), rs.getBoolean(8));
        });
    trackB.latestNews().stream()
        .flatMap(n -> n.items().stream())
        .filter(i -> i.at().isAfter(since) && !i.at().isAfter(now))
        .forEach(i -> {
          List<String> sources = split(i.sources());
          boolean filing = FILINGS.containsAll(sources) && !i.shares().isEmpty();
          Draft d =
              draft(
                  drafts,
                  i.headline(),
                  filing ? i.shares().getFirst().symbol() : "",
                  i.link(),
                  i.at());
          d.sources.addAll(sources);
          i.shares().forEach(s -> d.shares.putIfAbsent(s.symbol(), s.reason()));
          if (d.effect == null) {
            d.read(i.tone(), false);
          }
        });
    trackB.latestBreaking().items().stream()
        .filter(i -> i.at().isAfter(since) && !i.at().isAfter(now))
        .forEach(i -> {
          Draft d = draft(drafts, i.headline(), "", i.link(), i.at());
          d.sources.addAll(split(i.sources()));
          d.publishers = i.publishers();
        });

    Set<String> held = held();
    Set<String> listed = listed(now);
    List<Story> stories =
        drafts.entrySet().stream()
            .map(e -> e.getValue().story(e.getKey(), held, listed))
            .sorted(Comparator.comparing(Story::at).reversed().thenComparing(Story::id))
            .limit(MOST)
            .toList();
    return new View(now, received(), stories);
  }

  private static Draft draft(
      Map<String, Draft> drafts, String headline, String company, String link, Instant at) {
    String words = headline.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
    // The same filing words on another day are another filing.
    String id =
        company.isEmpty()
            ? words
            : company + " " + at.atZone(MarketZones.IST).toLocalDate() + " " + words;
    return drafts.computeIfAbsent(id, k -> new Draft(headline, link, at));
  }

  private static final class Draft {
    private final String headline;
    private final String link;
    private final Instant at;
    private final Set<String> sources = new TreeSet<>();
    private final Map<String, String> shares = new LinkedHashMap<>();
    private String effect;
    private boolean grave;
    private int publishers;

    private Draft(String headline, String link, Instant at) {
      this.headline = headline;
      this.link = link;
      this.at = at;
    }

    /** Two different readings of one story make it unclear. */
    private void read(String next, boolean serious) {
      effect = effect == null || effect.equals(next) ? next : "unclear";
      grave |= serious;
      if (grave) {
        effect = "bad";
      }
    }

    private Story story(String id, Set<String> held, Set<String> listed) {
      List<Share> marked = new ArrayList<>();
      shares.forEach(
          (s, reason) -> marked.add(new Share(s, reason, held.contains(s), listed.contains(s))));
      marked.sort(Comparator.comparing((Share s) -> !s.held()).thenComparing(s -> !s.listed()));
      return new Story(
          id,
          headline,
          link,
          at,
          String.join(", ", sources),
          WORLD.containsAll(sources),
          shares.isEmpty() ? null : effect,
          grave,
          publishers,
          marked);
    }
  }

  private static List<String> split(String sources) {
    return Arrays.stream(sources.split(",")).map(String::strip).toList();
  }

  private Set<String> held() {
    return paper.accounts().stream()
        .filter(Account::active)
        .flatMap(a -> paper.positions(a.id()).stream())
        .map(PaperRepository.Position::symbol)
        .collect(Collectors.toCollection(HashSet::new));
  }

  /** The shares on Omega's list for today: its newest version, else the morning one. */
  private Set<String> listed(Instant now) {
    var today = now.atZone(MarketZones.IST).toLocalDate();
    Set<String> out = new HashSet<>();
    trackB
        .liveList()
        .filter(l -> l.session().equals(today))
        .ifPresentOrElse(
            l -> l.picks().forEach(p -> out.add(p.symbol())),
            () ->
                trackB.newsPicks(1).stream()
                    .filter(l -> l.session().equals(today))
                    .forEach(l -> l.picks().forEach(p -> out.add(p.symbol()))));
    return out;
  }

  /** When any of the three kinds of news last arrived, or null. */
  private Instant received() {
    return jdbc.sql(
            """
            select max(t) from (
              select max(received_at) t from omega_share_news
              union all select max(received_at) from omega_news_watch
              union all select max(received_at) from omega_breaking_news) x
            """)
        .query((rs, n) -> rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant())
        .list()
        .getFirst();
  }
}
