package com.auratrade.intelligence;

import com.auratrade.marketdata.FullMarketReplayPort;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveCandleUpdate;
import com.auratrade.marketdata.SimulationMasterData;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.platform.time.ReplayMarketClock;
import com.auratrade.regime.HistoricalRegimeReconstruction;
import com.auratrade.regime.RegimeReading;
import com.auratrade.regime.RegimeSnapshotRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Pins a historical session and invokes the same canonical research pipeline as live mode. */
@Service
@Profile("simulation")
public class FullMarketReplay implements FullMarketReplayPort {
  private final SimulationMasterData master;
  private final JdbcClient jdbc;
  private final TradingCalendar calendar;
  private final ReplayMarketClock clock;
  private final IntradayResearchPipeline pipeline;
  private final IntradayExpiryService expiry;
  private final IntradayInvalidationService invalidation;
  private final RegimeSnapshotRepository regimes;
  private final ReplayPlanOutcomes outcomes;
  private final HistoricalRegimeReconstruction reconstruction;
  private final JsonMapper json = JsonMapper.builder().build();

  FullMarketReplay(
      SimulationMasterData master,
      JdbcClient jdbc,
      TradingCalendar calendar,
      ReplayMarketClock clock,
      IntradayResearchPipeline pipeline,
      IntradayExpiryService expiry,
      IntradayInvalidationService invalidation,
      RegimeSnapshotRepository regimes,
      ReplayPlanOutcomes outcomes,
      HistoricalRegimeReconstruction reconstruction) {
    this.master = master;
    this.jdbc = jdbc;
    this.calendar = calendar;
    this.clock = clock;
    this.pipeline = pipeline;
    this.expiry = expiry;
    this.invalidation = invalidation;
    this.regimes = regimes;
    this.outcomes = outcomes;
    this.reconstruction = reconstruction;
  }

  public static final class Session implements FullMarketReplayPort.Session {
    private final LocalDate date;
    private final Instant open;
    private final List<IntradayWindowReader.Member> members;
    private final ReplayRoster roster;
    private int lastMinute = -1;

    private Session(
        LocalDate date,
        Instant open,
        List<IntradayWindowReader.Member> members,
        ReplayRoster roster) {
      this.date = date;
      this.open = open;
      this.members = List.copyOf(members);
      this.roster = roster;
    }

    IntradayWindowReader.Window window(int minute) {
      if (minute < 0 || minute >= MINUTES) {
        throw new IllegalArgumentException("Invalid replay minute");
      }
      return new IntradayWindowReader.Window(
          date,
          open.plusSeconds(minute * 60L),
          "UPSTOX",
          members.stream()
              .map(m ->
                  new IntradayWindowReader.Member(
                      m.isin(),
                      m.symbol(),
                      m.instrumentId(),
                      m.history().isEmpty()
                          ? List.of()
                          : List.copyOf(m.history().subList(0, minute + 1))))
              .toList(),
          roster);
    }
  }

  @Override
  @Transactional
  public Session prepare(LocalDate date) {
    Instant open = date.atTime(9, 15).atZone(MarketZones.IST).toInstant();
    // Canonical recommendations are session-keyed. Do not expose previous runs as new results.
    boolean alreadyUsed =
        jdbc.sql("select exists(select 1 from strategy_run where session_date>=:date)")
            .param("date", date)
            .query(Boolean.class)
            .single();
    if (alreadyUsed) {
      throw new IllegalStateException("Use a fresh simulation database to replay this session");
    }
    var universe = master.universe(date);
    var roster = ReplayRoster.load(jdbc, json, date, open, universe).orElse(null);
    var candleUniverse = roster == null ? universe : eligibleArchiveUniverse(universe, roster);
    if (candleUniverse.members().stream().anyMatch(m -> m.instrumentId() == null)) {
      throw new IllegalArgumentException("Incomplete historical instrument mapping");
    }
    var prior = calendar.previousTradingDay(date);
    var snapshot = master.priorRegime(prior, open);
    if (snapshot.isPresent()) {
      var recorded = snapshot.orElseThrow();
      if (!recorded.complete() || recorded.state().equals("UNKNOWN")) {
        throw new IllegalArgumentException("Recorded prior regime incomplete or unknown");
      }
      pinRegime(master.regimeEvidence(recorded.id()), date);
    } else {
      var rebuilt = reconstruction.reconstruct(prior, open);
      if (!rebuilt.reading().complete() || rebuilt.reading().state().equals("UNKNOWN")) {
        throw new IllegalArgumentException("Insufficient known NIFTY EOD history for prior regime");
      }
      pinReconstructed(rebuilt, date, open);
    }
    Map<Long, List<com.auratrade.marketdata.Candle>> bars = new HashMap<>();
    for (var bar : master.window(candleUniverse, open.plusSeconds((MINUTES - 1L) * 60))) {
      bars.computeIfAbsent(bar.instrumentId(), ignored -> new ArrayList<>()).add(bar.candle());
    }
    List<IntradayWindowReader.Member> members = new ArrayList<>();
    var storageIds = new HashMap<String, Long>();
    for (var member : candleUniverse.members())
      storageIds.put(member.isin(), member.instrumentId());
    for (var member : universe.members()) {
      String series = roster == null ? "EQ" : roster.series().get(member.isin());
      if (!"EQ".equals(series)) {
        members.add(
            new IntradayWindowReader.Member(
                member.isin(), member.symbol(), localInstrument(member, date, series), List.of()));
        continue;
      }
      var history = bars.getOrDefault(storageIds.get(member.isin()), List.of());
      if (history.size() != MINUTES) {
        throw new IllegalArgumentException("Incomplete historical candles: " + member.symbol());
      }
      for (int i = 0; i < MINUTES; i++) {
        if (!history.get(i).ts().equals(open.plusSeconds(i * 60L))) {
          throw new IllegalArgumentException("Historical candle gap: " + member.symbol());
        }
      }
      long id = localInstrument(member, date, series);
      var updates =
          history.stream()
              .map(bar ->
                  new LiveCandleUpdate(
                      id, Interval.MINUTE_1, bar, true, true, LiveCandleUpdate.Origin.REPLAY))
              .toList();
      members.add(new IntradayWindowReader.Member(member.isin(), member.symbol(), id, updates));
    }
    return new Session(date, open, members, roster);
  }

  private SimulationMasterData.HistoricalUniverse eligibleArchiveUniverse(
      SimulationMasterData.HistoricalUniverse universe, ReplayRoster roster) {
    var storageKeys = master.archivedStorageKeys(universe);
    return new SimulationMasterData.HistoricalUniverse(
        universe.observationId(),
        universe.observedAt(),
        universe.members().stream()
            .filter(member -> roster.exclusion(member.isin()) == null)
            .map(member ->
                new SimulationMasterData.HistoricalMember(
                    member.isin(), member.symbol(), storageKeys.get(member.isin())))
            .toList());
  }

  private long localInstrument(
      SimulationMasterData.HistoricalMember member, LocalDate date, String series) {
    // Identity-only research rows. No broker/provider mapping or executable lot/tick metadata.
    return jdbc.sql(
            """
            insert into instrument(exchange,trading_symbol,series,segment,instrument_type,
              isin,tick_size,lot_size,first_seen_on,last_seen_on)
            values ('NSE',:symbol,:series,'EQ',:series,:isin,0,0,:date,:date)
            on conflict (exchange,isin) where isin is not null do update
              set trading_symbol=excluded.trading_symbol,
                  series=excluded.series,instrument_type=excluded.instrument_type,
                  last_seen_on=greatest(instrument.last_seen_on,excluded.last_seen_on),
                  first_seen_on=least(instrument.first_seen_on,excluded.first_seen_on)
            returning id
            """)
        .param("symbol", member.symbol())
        .param("series", series)
        .param("isin", member.isin())
        .param("date", date)
        .query(Long.class)
        .single();
  }

  private long localIndex(LocalDate date) {
    return jdbc.sql(
            """
            insert into instrument(exchange,trading_symbol,series,segment,instrument_type,
              tick_size,lot_size,first_seen_on,last_seen_on)
            values ('NSE','NIFTY','INDEX','INDEX','INDEX',0,0,:date,:date)
            on conflict (exchange,segment,trading_symbol) where isin is null do update
              set last_seen_on=greatest(instrument.last_seen_on,excluded.last_seen_on)
            returning id
            """)
        .param("date", date)
        .query(Long.class)
        .single();
  }

  private void pinRegime(SimulationMasterData.RegimeEvidence source, LocalDate date) {
    long index = localIndex(date);
    Map<String, Object> features =
        new HashMap<>(
            JsonMapper.builder()
                .build()
                .readValue(source.featuresJson(), new TypeReference<>() {}));
    features.put("replayRegimeProvenance", "RECORDED");
    features.put("replayMasterSnapshotId", source.id());
    features.put("replayMasterReadSeq", source.readSeq());
    var reading =
        new RegimeReading(
            source.state(),
            source.unknownReason(),
            null,
            "UNCALIBRATED",
            source.barsUsed(),
            source.dataAsOf(),
            source.complete(),
            source.missingSessions(),
            features);
    long seq = jdbc.sql("select nextval('regime_read_seq')").query(Long.class).single();
    regimes.insert(
        new RegimeSnapshotRepository.Insert(
            source.methodology(),
            source.version(),
            index,
            source.symbol(),
            source.candleSource(),
            source.adjustment(),
            source.session(),
            reading,
            seq,
            source.maxBarIngestedAt(),
            source.inputHash(),
            null,
            null,
            source.computedAt()));
  }

  private void pinReconstructed(
      HistoricalRegimeReconstruction.Result result, LocalDate date, Instant open) {
    long seq = jdbc.sql("select nextval('regime_read_seq')").query(Long.class).single();
    regimes.insert(
        new RegimeSnapshotRepository.Insert(
            "nifty-trend",
            "1.0.0",
            localIndex(date),
            "NIFTY",
            "UPSTOX",
            "ADJUSTED",
            result.session(),
            result.reading(),
            seq,
            result.maxIngestedAt(),
            result.inputHash(),
            null,
            null,
            open));
  }

  @Override
  public Step evaluate(FullMarketReplayPort.Session prepared, int minute) {
    if (!(prepared instanceof Session session)) {
      throw new IllegalArgumentException("Invalid replay session");
    }
    var window = session.window(minute);
    for (int skipped = session.lastMinute + 1; skipped < minute; skipped++) {
      outcomes.recordOmittedFrame(session.date, session.window(skipped).start());
    }
    session.lastMinute = Math.max(session.lastMinute, minute);
    clock.advanceTo(window.start().plusSeconds(60));
    int expired = expiry.reconcile();
    int published =
        pipeline.evaluateWindow(window).stream()
            .mapToInt(IntradayResearchPipeline.Result::published)
            .sum();
    int invalidated = invalidation.reconcileReplay();
    outcomes.assess(window, minute == MINUTES - 1);
    return new Step(published, expired, invalidated);
  }
}
