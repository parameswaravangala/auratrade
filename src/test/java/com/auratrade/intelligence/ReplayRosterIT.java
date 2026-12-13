package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveCandleUpdate;
import com.auratrade.marketdata.SimulationMasterData;
import com.auratrade.marketdata.SimulationMasterData.HistoricalMember;
import com.auratrade.marketdata.SimulationMasterData.HistoricalUniverse;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.ReplayMarketClock;
import com.auratrade.regime.HistoricalRegimeReconstruction;
import com.auratrade.regime.RegimeReading;
import com.auratrade.regime.RegimeSnapshotRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class ReplayRosterIT extends PostgresIntegrationTest {
  private static final LocalDate DATE = LocalDate.of(2026, 1, 5);
  private static final Instant OPEN = Instant.parse("2026-01-05T03:45:00Z");
  private static final long OBSERVATION = 123;

  @Autowired JdbcClient jdbc;
  @Autowired ObjectMapper json;
  @Autowired IntradayRunRecorder recorder;
  @Autowired TradingCalendar calendar;
  @Autowired RegimeSnapshotRepository regimes;

  @Test
  void accountsForExclusionsWithoutTurningMissingEqCandlesIntoCoverage() {
    long ordersBefore = jdbc.sql("select count(*) from paper_order").query(Long.class).single();
    var universe = seedUniverse();
    insertEvidence(universe, OPEN.minusSeconds(1), "RR");
    var roster = ReplayRoster.load(jdbc, json, DATE, OPEN, universe).orElseThrow();

    assertThat(roster.exclusion(universe.members().getFirst().isin()))
        .isEqualTo("REIT_OUTSIDE_EQ_STRATEGY");
    assertThat(roster.exclusion(universe.members().get(1).isin()))
        .isEqualTo("TRADE_TO_TRADE_OUTSIDE_INTRADAY_STRATEGY");

    assertThat(recorder.recordWindow(window(universe, roster, false)))
        .allSatisfy(run -> assertThat(run.status()).isEqualTo("COMPLETED"));
    assertThat(recorder.recordWindow(window(universe, roster, true)))
        .allSatisfy(run -> assertThat(run.status()).isEqualTo("PARTIAL"));
    assertThat(
            jdbc.sql(
                    """
                    select distinct status || ':' || covered_count || ':' || skipped_count
                    from strategy_run where session_date=:date and provider='UPSTOX'
                      and canonical_inputs->>'replayRosterPolicy'=:policy
                    """)
                .param("date", DATE)
                .param("policy", ReplayRoster.POLICY)
                .query(String.class)
                .list())
        .containsExactlyInAnyOrder("COMPLETED:500:2", "PARTIAL:499:2");
    assertThat(jdbc.sql("select count(*) from paper_order").query(Long.class).single())
        .isEqualTo(ordersBefore);
  }

  @Test
  void rejectsDatedArchivesWithAfterOpenAvailability() {
    var universe = seedUniverse();
    insertEvidence(universe, OPEN.plusSeconds(1), "RR");
    assertThatThrownBy(() -> ReplayRoster.load(jdbc, json, DATE, OPEN, universe))
        .hasMessageContaining("does not match the known session");
  }

  @Test
  void rejectsUnknownSeriesInsteadOfTreatingItAsAnExclusion() {
    var universe = seedUniverse();
    insertEvidence(universe, OPEN.minusSeconds(1), "UNKNOWN");
    assertThatThrownBy(() -> ReplayRoster.load(jdbc, json, DATE, OPEN, universe))
        .hasMessageContaining("identity or series is unresolved");
  }

  @Test
  void pinsTheQualifiedRosterAndRequiresCandlesOnlyForEligibleSeries() {
    var universe = seedUniverse();
    insertEvidence(universe, OPEN.minusSeconds(1), "RR");
    var master = mock(SimulationMasterData.class);
    var reconstruction = mock(HistoricalRegimeReconstruction.class);
    var prior = calendar.previousTradingDay(DATE);
    when(master.universe(DATE)).thenReturn(universe);
    when(master.archivedStorageKeys(universe))
        .thenReturn(
            universe.members().stream()
                .collect(Collectors.toMap(HistoricalMember::isin, HistoricalMember::instrumentId)));
    when(reconstruction.reconstruct(prior, OPEN))
        .thenReturn(
            new HistoricalRegimeReconstruction.Result(
                prior,
                new RegimeReading(
                    "BULLISH", null, null, "UNCALIBRATED", 1000, prior, true, List.of(), Map.of()),
                "2".repeat(64),
                OPEN.minusSeconds(1)));
    var eligible =
        new HistoricalUniverse(
            OBSERVATION, universe.observedAt(), universe.members().subList(2, 500));
    var lastMinute = OPEN.plusSeconds(374 * 60L);
    var prices = BigDecimal.valueOf(100);
    var candles =
        eligible.members().stream()
            .flatMap(member ->
                IntStream.range(0, 375)
                    .mapToObj(minute ->
                        new SimulationMasterData.HistoricalBar(
                            member.instrumentId(),
                            new Candle(
                                OPEN.plusSeconds(minute * 60L),
                                prices,
                                prices,
                                prices,
                                prices,
                                100))))
            .toList();
    when(master.window(eligible, lastMinute))
        .thenReturn(candles.subList(1, candles.size()))
        .thenReturn(candles);
    var replay =
        new FullMarketReplay(
            master,
            jdbc,
            calendar,
            new ReplayMarketClock(),
            null,
            null,
            null,
            regimes,
            null,
            reconstruction);

    assertThatThrownBy(() -> replay.prepare(DATE))
        .hasMessageContaining("Incomplete historical candles");
    var firstWindow = replay.prepare(DATE).window(0);
    assertThat(firstWindow.members()).hasSize(500);
    assertThat(firstWindow.members())
        .filteredOn(member -> member.history().isEmpty())
        .extracting(IntradayWindowReader.Member::symbol)
        .containsExactly("ROSTER0001", "ROSTER0002");
    assertThat(firstWindow.members().get(2).history())
        .singleElement()
        .satisfies(bar -> assertThat(bar.candle().ts()).isEqualTo(OPEN));
    assertThat(firstWindow.roster().sourceAvailableAt()).isBefore(OPEN);
    assertThat(firstWindow.roster().capturedAt()).isAfter(OPEN);
  }

  private HistoricalUniverse seedUniverse() {
    var members =
        jdbc
            .sql(
                """
                insert into instrument(exchange,trading_symbol,series,segment,instrument_type,
                  isin,tick_size,lot_size,first_seen_on,last_seen_on)
                select 'NSE','ROSTER'||lpad(n::text,4,'0'),
                  case n when 1 then 'RR' when 2 then 'BE' else 'EQ' end,'EQ','EQ',
                  'INE000R'||lpad(n::text,5,'0'),0,0,:date,:date
                from generate_series(1,500) n
                returning isin,trading_symbol,id
                """)
            .param("date", DATE)
            .query(
                (rs, row) -> new HistoricalMember(rs.getString(1), rs.getString(2), rs.getLong(3)))
            .list()
            .stream()
            .sorted(java.util.Comparator.comparing(HistoricalMember::isin))
            .toList();
    return new HistoricalUniverse(OBSERVATION, OPEN.minusSeconds(120), members);
  }

  private void insertEvidence(HistoricalUniverse universe, Instant available, String firstSeries) {
    var identities =
        IntStream.range(0, universe.members().size())
            .boxed()
            .collect(
                Collectors.toMap(
                    i -> universe.members().get(i).isin(),
                    i ->
                        Map.of(
                            "symbol",
                            universe.members().get(i).symbol(),
                            "series",
                            i == 0 ? firstSeries : i == 1 ? "BE" : "EQ")));
    jdbc.sql(
            """
            insert into replay_roster_evidence(session_date,policy,observation_id,source_uri,
              source_sha256,source_available_at,source_availability_evidence,captured_at,identities)
            values (:date,:policy,:observation,'https://example.test/synthetic-roster',:hash,
                    :available,'Synthetic acceptance fixture',:captured,cast(:identities as jsonb))
            """)
        .param("date", DATE)
        .param("policy", ReplayRoster.POLICY)
        .param("observation", OBSERVATION)
        .param("hash", "1".repeat(64))
        .param("available", Timestamp.from(available))
        .param("captured", Timestamp.from(OPEN.plusSeconds(300)))
        .param("identities", json.writeValueAsString(identities))
        .update();
  }

  private static IntradayWindowReader.Window window(
      HistoricalUniverse universe, ReplayRoster roster, boolean missing) {
    var price = BigDecimal.valueOf(100);
    var bar = new Candle(OPEN, price, price, price, price, 100);
    var members =
        universe.members().stream()
            .map(member -> {
              List<LiveCandleUpdate> bars =
                  roster.exclusion(member.isin()) != null
                          || missing && member.symbol().equals("ROSTER0500")
                      ? List.of()
                      : List.of(
                          new LiveCandleUpdate(
                              member.instrumentId(),
                              Interval.MINUTE_1,
                              bar,
                              true,
                              true,
                              LiveCandleUpdate.Origin.REPLAY));
              return new IntradayWindowReader.Member(
                  member.isin(), member.symbol(), member.instrumentId(), bars);
            })
            .toList();
    return new IntradayWindowReader.Window(DATE, OPEN, "UPSTOX", members, roster);
  }
}
