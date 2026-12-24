package com.auratrade.omegabridge;

import com.auratrade.paperbroker.HoldingSuggestionService;
import com.auratrade.paperbroker.HoldingSuggestionService.Suggestion;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.platform.news.CorrectedNews;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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

  /**
   * @param effect what the story may mean for this share: good, bad or unclear
   * @param action what the fixed rules suggest for the share as a whole, from its newest news
   */
  record Share(
      String symbol,
      String reason,
      boolean held,
      boolean listed,
      String effect,
      boolean grave,
      String action,
      String advice) {}

  /**
   * @param at when it was published, as its publisher says
   * @param receivedAt when it first arrived here, by our clock
   * @param shownAt when it first appeared in the live news on a screen, or null
   * @param publishers how many carry it, when Omega counted; else 0
   */
  record Story(
      String id,
      String headline,
      String link,
      Instant at,
      Instant receivedAt,
      Instant shownAt,
      String sources,
      boolean world,
      int publishers,
      List<Share> shares) {}

  private record Advice(String action, String text) {}

  /** The most pressing first, for a share held in more than one account. */
  private static final List<String> PRESSING = List.of("EXIT", "REDUCE", "REVIEW", "ADD", "HOLD");

  record View(Instant asOf, Instant receivedAt, List<Story> stories) {}

  private final JdbcClient jdbc;
  private final TrackB trackB;
  private final PaperRepository paper;
  private final HoldingSuggestionService suggestions;
  private final Clock clock;

  LiveNews(
      JdbcClient jdbc,
      TrackB trackB,
      PaperRepository paper,
      HoldingSuggestionService suggestions,
      Clock clock) {
    this.jdbc = jdbc;
    this.trackB = trackB;
    this.paper = paper;
    this.suggestions = suggestions;
    this.clock = clock;
  }

  /**
   * Records that these stories are on a screen now. Only the first time counts, and an unknown id
   * is ignored. Returns how many were new.
   */
  int shown(List<String> ids) {
    if (ids == null || ids.size() > MOST) {
      throw new IllegalArgumentException("at most " + MOST + " stories");
    }
    Instant now = clock.instant();
    Map<String, Draft> drafts = drafts(now);
    Map<String, Instant> arrived = arrived(now.minus(WINDOW));
    int added = 0;
    for (String id : new HashSet<>(ids)) {
      Draft d = id == null ? null : drafts.get(id);
      if (d == null) {
        continue;
      }
      Instant received = arrived.get(d.at + " " + d.headline);
      added +=
          jdbc.sql(
                  """
                  insert into news_shown (story_id, headline, published_at, received_at, shown_at)
                  values (:id, :headline, :published, :received, :shown) on conflict do nothing
                  """)
              .param("id", id)
              .param("headline", d.headline)
              .param("published", Timestamp.from(d.at))
              .param(
                  "received", received == null ? null : Timestamp.from(received), Types.TIMESTAMP)
              .param("shown", Timestamp.from(now))
              .update();
    }
    return added;
  }

  View view() {
    Instant now = clock.instant();
    Instant since = now.minus(WINDOW);
    Map<String, Draft> drafts = drafts(now);
    Set<String> listed = listed(now);
    Map<String, Advice> held = held();
    Map<String, Read> latest = latest(drafts.values());
    Map<String, Instant> arrived = arrived(since);
    Map<String, Instant> shown = new HashMap<>();
    jdbc.sql("select story_id, shown_at from news_shown where published_at > :since")
        .param("since", Timestamp.from(since))
        .query(rs -> {
          shown.put(rs.getString(1), rs.getTimestamp(2).toInstant());
        });
    List<Story> stories =
        drafts.entrySet().stream()
            .map(e -> e.getValue().story(e.getKey(), held, listed, latest, arrived, shown))
            .sorted(Comparator.comparing(Story::at).reversed().thenComparing(Story::id))
            .limit(MOST)
            .toList();
    return new View(now, received(), stories);
  }

  private Map<String, Draft> drafts(Instant now) {
    Instant since = now.minus(WINDOW);
    Map<String, Draft> drafts = new LinkedHashMap<>();
    jdbc.sql(
            """
            select headline, link, at, source, symbol, reason, effect, grave from omega_share_news n
            where at > :since and at <= :now and
            """
                + CorrectedNews.NOT_CORRECTED
                + " order by at, message_id, place")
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
          d.read(symbol, rs.getString(6), rs.getString(7), rs.getBoolean(8));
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
          // Only a theme or a name links these; what that means for the share was not read.
          i.shares().forEach(s -> d.shares.putIfAbsent(s.symbol(), Read.linked(s.reason())));
        });
    trackB.latestBreaking().items().stream()
        .filter(i -> i.at().isAfter(since) && !i.at().isAfter(now))
        .forEach(i -> {
          Draft d = draft(drafts, i.headline(), "", i.link(), i.at());
          d.sources.addAll(split(i.sources()));
          d.publishers = i.publishers();
        });

    return drafts;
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
    private final Map<String, Read> shares = new LinkedHashMap<>();
    private int publishers;

    private Draft(String headline, String link, Instant at) {
      this.headline = headline;
      this.link = link;
      this.at = at;
    }

    private void read(String symbol, String reason, String effect, boolean grave) {
      shares.merge(symbol, new Read(reason, effect, grave, true), Read::and);
    }

    private Story story(
        String id,
        Map<String, Advice> held,
        Set<String> listed,
        Map<String, Read> latest,
        Map<String, Instant> arrived,
        Map<String, Instant> shown) {
      List<Share> marked = new ArrayList<>();
      shares.forEach((s, r) -> {
        Advice a = held.get(s);
        if (a == null) {
          a = notHeld(latest.get(s), listed.contains(s));
        }
        marked.add(
            new Share(
                s,
                r.reason,
                held.containsKey(s),
                listed.contains(s),
                r.effect,
                r.grave,
                a.action,
                a.text));
      });
      marked.sort(Comparator.comparing((Share s) -> !s.held()).thenComparing(s -> !s.listed()));
      return new Story(
          id,
          headline,
          link,
          at,
          arrived.get(at + " " + headline),
          shown.get(id),
          String.join(", ", sources),
          WORLD.containsAll(sources),
          publishers,
          marked);
    }
  }

  /**
   * What a story was read to mean for one share.
   *
   * @param own whether it is about the company itself, so that its meaning was read at all
   */
  private record Read(String reason, String effect, boolean grave, boolean own) {
    static Read linked(String reason) {
      return new Read(reason, "unclear", false, false);
    }

    /** Two different readings make it unclear; a serious one stays bad. */
    Read and(Read o) {
      if (!own || !o.own) {
        return own ? this : o;
      }
      boolean serious = grave || o.grave;
      String both = serious ? "bad" : effect.equals(o.effect) ? effect : "unclear";
      return new Read(reason, both, serious, true);
    }
  }

  /** Each share's newest news about the company itself; serious news counts all day. */
  private static Map<String, Read> latest(Collection<Draft> drafts) {
    Map<String, Read> out = new HashMap<>();
    drafts.stream()
        .sorted(Comparator.comparing((Draft d) -> d.at))
        .forEach(d ->
            d.shares.forEach((s, r) -> {
              Read before = out.get(s);
              if (before == null || r.own && (r.grave || !before.grave)) {
                out.put(s, r);
              }
            }));
    return out;
  }

  /**
   * Fixed rules for a share nobody holds. BUY means worth considering; the reader's price decides.
   */
  private static Advice notHeld(Read r, boolean listed) {
    String pick = listed ? "It is one of OMEGA's picks, but " : "";
    if (r.grave) {
      return new Advice("AVOID", pick + "there is serious bad news about the company.");
    }
    return switch (r.effect) {
      case "bad" -> new Advice("AVOID", pick + "the newest news about the company is bad.");
      case "good" ->
          listed
              ? new Advice("BUY", "Good news, and one of OMEGA's picks.")
              : new Advice("WATCH", "Good news, but not one of OMEGA's picks.");
      default ->
          new Advice(
              "WATCH",
              pick
                  + (r.own
                      ? "the news could go either way."
                      : "the news is not about the company itself."));
    };
  }

  private static List<String> split(String sources) {
    return Arrays.stream(sources.split(",")).map(String::strip).toList();
  }

  /** The shares held in active accounts, each with the suggestion shown under "Your holdings". */
  private Map<String, Advice> held() {
    Map<String, Advice> out = new HashMap<>();
    for (Account a : paper.accounts()) {
      if (!a.active() || paper.positions(a.id()).isEmpty()) {
        continue;
      }
      for (Suggestion s : suggestions.view(a.id()).suggestions()) {
        out.merge(
            s.symbol(),
            new Advice(s.action(), s.reason()),
            (x, y) -> PRESSING.indexOf(x.action) <= PRESSING.indexOf(y.action) ? x : y);
      }
    }
    return out;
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

  /** When each headline first arrived in any of the three kinds of news. */
  private Map<String, Instant> arrived(Instant since) {
    Map<String, Instant> out = new HashMap<>();
    jdbc.sql(
            """
            select at, headline, min(received_at) from (
              select at, headline, received_at from omega_share_news
              union all
              select (v ->> 'at')::timestamptz, v ->> 'headline', received_at
              from omega_news_watch, jsonb_each(items) as e(k, v) where received_at > :since
              union all
              select (v ->> 'at')::timestamptz, v ->> 'headline', received_at
              from omega_breaking_news, jsonb_each(items) as e(k, v) where received_at > :since
            ) x where at > :since group by at, headline
            """)
        .param("since", Timestamp.from(since))
        .query(rs -> {
          out.put(
              rs.getTimestamp(1).toInstant() + " " + rs.getString(2),
              rs.getTimestamp(3).toInstant());
        });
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
