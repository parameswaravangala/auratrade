package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class RecommendationRiskEvidenceIT extends PostgresIntegrationTest {
  @Autowired JdbcClient jdbc;
  @Autowired RecommendationRiskEvidence risk;
  @Autowired MarketDataProvider provider;
  @Autowired TradingCalendar calendar;

  @Test
  @Transactional
  void realCandlesMustPassLiquidityAndPointInTimeRecoveryChecks() {
    long instrument =
        jdbc.sql(
                """
                insert into instrument(exchange, trading_symbol, isin, series, segment, instrument_type,
                                       tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'RISKFIXTURE', 'INRISK000014', 'EQ', 'EQ', 'EQ', 0.05, 1,
                        '2026-11-01', '2026-12-09')
                returning id
                """)
            .query(Long.class)
            .single();
    Instant now = Instant.parse("2026-12-09T05:15:00Z");
    List<Long> ids = List.of(instrument);
    var style = AccountExecutionPolicy.Style.INTRADAY;
    var expected = LocalDate.of(2026, 12, 8);
    assertThat(risk.check(ids, style, now).get(instrument).blocker()).isEqualTo("STALE_DAILY_DATA");

    LocalDate day = expected;
    for (int i = 0; i < 20; i++) {
      bar(
          instrument,
          "DAY",
          provider.name(),
          day.atStartOfDay(MarketZones.IST).toInstant(),
          day.atTime(TradingCalendar.SESSION_CLOSE).atZone(MarketZones.IST).toInstant(),
          200);
      if (i == 0) {
        assertThat(risk.check(ids, style, now).get(instrument).blocker())
            .isEqualTo("LIQUIDITY_HISTORY_INCOMPLETE");
      }
      day = calendar.previousTradingDay(day);
    }
    assertThat(risk.check(ids, style, now).get(instrument).blocker())
        .isEqualTo("BELOW_MINIMUM_TRADED_VALUE");
    jdbc.sql("update candle set volume=100000 where instrument_id=:id and bar_interval='DAY'")
        .param("id", instrument)
        .update();
    assertThat(risk.check(ids, style, now).get(instrument).blocker())
        .isEqualTo("STALE_INTRADAY_DATA");

    Instant newest = now.minusSeconds(60);
    Instant older = newest.minusSeconds(60);
    minute(instrument, newest, now, now, true);
    minute(instrument, older, now, now.plusSeconds(15), true);
    assertThat(risk.check(ids, style, now).get(instrument).blocker())
        .isEqualTo("AWAITING_STABLE_INTRADAY_DATA");
    var stable = risk.check(ids, style, now.plusSeconds(15)).get(instrument);
    assertThat(stable.blocker()).isNull();
    assertThat(stable.latestCompleteMinute()).isEqualTo(now);
    assertThat(stable.averageTradedValue()).isEqualByComparingTo("10000000");
    assertThat(risk.check(ids, style, now.plusSeconds(181)).get(instrument).blocker())
        .isEqualTo("STALE_INTRADAY_DATA");
  }

  private void minute(
      long instrument, Instant start, Instant received, Instant verified, boolean complete) {
    bar(instrument, "MINUTE_1", "UPSTOX_LIVE", start, received, 100);
    jdbc.sql(
            """
            insert into candle_quality(instrument_id,bar_interval,source,ts,volume_complete,recorded_at)
            values(:id,'MINUTE_1','UPSTOX_LIVE',:stamp,:complete,:verified)
            """)
        .param("id", instrument)
        .param("stamp", Timestamp.from(start))
        .param("complete", complete)
        .param("verified", Timestamp.from(verified))
        .update();
  }

  private void bar(
      long instrument,
      String interval,
      String source,
      Instant start,
      Instant received,
      long volume) {
    jdbc.sql(
            """
            insert into candle(instrument_id,bar_interval,source,ts,open,high,low,close,volume,ingested_at)
            values(:id,:interval,:source,:stamp,100,100,100,100,:volume,:received)
            """)
        .param("id", instrument)
        .param("interval", interval)
        .param("source", source)
        .param("stamp", Timestamp.from(start))
        .param("volume", volume)
        .param("received", Timestamp.from(received))
        .update();
  }
}
