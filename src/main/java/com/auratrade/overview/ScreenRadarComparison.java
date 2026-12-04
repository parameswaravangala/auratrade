package com.auratrade.overview;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A screen's shortlist next to the Radar's top shares for the same session, each list marked with
 * where its shares stand in the other. Pure; the service supplies both lists.
 */
public final class ScreenRadarComparison {

  private ScreenRadarComparison() {}

  /** One share from the screen's shortlist, in the screen's own order. */
  public record ScreenHit(String symbol, String name, BigDecimal score, String reason) {}

  /** One share that qualifies on the Radar (ADR 0067), best first. */
  public record RadarHit(String symbol, String name, BigDecimal score, List<String> tags) {}

  /**
   * @param radarRank position among every share that qualifies on the Radar, or null if it does not
   */
  public record ScreenPick(
      int rank,
      String symbol,
      String name,
      BigDecimal score,
      String reason,
      Integer radarRank,
      BigDecimal radarScore,
      List<String> radarTags) {}

  /**
   * @param screenRank position in the screen's shortlist, or null if it is not on it
   */
  public record RadarPick(
      int rank,
      String symbol,
      String name,
      BigDecimal score,
      List<String> tags,
      Integer screenRank) {}

  /**
   * @param radarQualified how many shares qualify on the Radar that session
   * @param overlap shares on the screen's shortlist that are also in the Radar's top list
   */
  public record Result(
      LocalDate session,
      String screen,
      String screenDescription,
      int radarQualified,
      int overlap,
      List<ScreenPick> screenPicks,
      List<RadarPick> radarTop) {}

  /**
   * @param radar every share that qualifies on the Radar, best first
   * @param top how many of the Radar's shares to list
   */
  public static Result compare(
      LocalDate session,
      String screen,
      String description,
      List<ScreenHit> shortlist,
      List<RadarHit> radar,
      int top) {
    Map<String, Integer> radarRank = new HashMap<>();
    for (int i = 0; i < radar.size(); i++) {
      radarRank.putIfAbsent(radar.get(i).symbol(), i + 1);
    }
    Map<String, Integer> screenRank = new HashMap<>();
    List<ScreenPick> picks = new ArrayList<>();
    for (int i = 0; i < shortlist.size(); i++) {
      ScreenHit h = shortlist.get(i);
      screenRank.putIfAbsent(h.symbol(), i + 1);
      Integer r = radarRank.get(h.symbol());
      RadarHit on = r == null ? null : radar.get(r - 1);
      picks.add(
          new ScreenPick(
              i + 1,
              h.symbol(),
              h.name(),
              h.score(),
              h.reason(),
              r,
              on == null ? null : on.score(),
              on == null ? List.of() : on.tags()));
    }
    List<RadarPick> radarTop = new ArrayList<>();
    int overlap = 0;
    for (int i = 0; i < Math.min(top, radar.size()); i++) {
      RadarHit h = radar.get(i);
      Integer s = screenRank.get(h.symbol());
      if (s != null) {
        overlap++;
      }
      radarTop.add(new RadarPick(i + 1, h.symbol(), h.name(), h.score(), h.tags(), s));
    }
    return new Result(
        session, screen, description, radar.size(), overlap, List.copyOf(picks), radarTop);
  }
}
