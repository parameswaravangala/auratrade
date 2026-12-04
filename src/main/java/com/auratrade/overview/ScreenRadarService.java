package com.auratrade.overview;

import com.auratrade.screener.ScreenerService;
import com.auratrade.selection.DiscoveryRankingRepository;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Compares a screen's shortlist with the Radar for the latest session the discovery-ranking job
 * stored (ADR 0071), so the owner can see which shares each approach would pick. Read-only; a few
 * results are kept because a screen run reads every share's history.
 */
public class ScreenRadarService {

  /** How many of the Radar's shares to list. */
  public static final int RADAR_TOP = 10;

  private static final int KEEP = 8;

  private final ScreenerService screener;
  private final DiscoveryRankingRepository rankings;
  private final String source;
  private final Map<String, ScreenRadarComparison.Result> kept =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ScreenRadarComparison.Result> e) {
          return size() > KEEP;
        }
      };

  public ScreenRadarService(
      ScreenerService screener, DiscoveryRankingRepository rankings, String source) {
    this.screener = screener;
    this.rankings = rankings;
    this.source = source;
  }

  /**
   * @throws IllegalArgumentException for an unknown screen
   * @throws IllegalStateException when no Radar session is stored yet
   */
  public ScreenRadarComparison.Result compare(String screen) {
    if (screen == null || screener.definitions().stream().noneMatch(s -> s.name().equals(screen))) {
      throw new IllegalArgumentException("unknown screen '" + screen + "'");
    }
    LocalDate session =
        rankings
            .latestSession(source, Optional.empty())
            .orElseThrow(() -> new IllegalStateException("no Radar session is stored yet"));
    String key = screen + "@" + session;
    synchronized (kept) {
      var hit = kept.get(key);
      if (hit != null) {
        return hit;
      }
    }
    var run = screener.run(screen, Optional.of(session), ScreenerService.MAX_SHORTLIST);
    var radar =
        rankings
            .qualified(
                session, source, OpportunityDiscoveryService.DEFAULT_MIN_SCORE, Integer.MAX_VALUE)
            .stream()
            .map(r ->
                new ScreenRadarComparison.RadarHit(
                    r.symbol(), r.name(), r.discoveryScore(), r.strategyPatterns()))
            .toList();
    var result =
        ScreenRadarComparison.compare(
            session,
            screen,
            run.description(),
            run.shortlist().stream()
                .map(h ->
                    new ScreenRadarComparison.ScreenHit(
                        h.symbol(), h.name(), h.score(), h.reason()))
                .toList(),
            radar,
            RADAR_TOP);
    synchronized (kept) {
      kept.put(key, result);
    }
    return result;
  }
}
