package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Re-sync and detection against a scripted provider (ADR 0068). Made-up shares and prices:
 * SPLITCO's stored bars are at the old scale while the provider serves adjusted history; CRASHCO's
 * gap is in the provider's history too.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PriceAdjustmentServiceIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;
  @Autowired CandleRepository candles;
  @Autowired CandleSeriesReader reader;
  @Autowired PriceAdjustmentRepository adjustments;
  @Autowired TradingCalendar calendar;

  private final Clock clock = Clock.fixed(Instant.parse("2025-04-05T12:00:00Z"), ZoneOffset.UTC);
  private final Map<String, List<Candle>> served = new HashMap<>();
  private int calls;

  private final MarketDataProvider provider =
      new MarketDataProvider() {
        @Override
        public String name() {
          return "FAKE";
        }

        @Override
        public Set<Interval> supportedIntervals() {
          return Set.of(Interval.DAY);
        }

        @Override
        public List<Candle> candles(String key, Interval interval, LocalDate from, LocalDate to) {
          calls++;
          return served.get(key).stream()
              .filter(c -> !c.tradingDate().isBefore(from) && !c.tradingDate().isAfter(to))
              .toList();
        }
      };

  private PriceAdjustmentService service;
  private List<LocalDate> days;

  private long share(String symbol, int n) {
    long id =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series,
                                        instrument_type, name, isin, tick_size, lot_size,
                                        first_seen_on, last_seen_on)
                values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', :symbol, :isin, 0.05, 1,
                        '2025-04-01', '2025-04-01')
                returning id
                """)
            .param("symbol", symbol)
            .param("isin", InstrumentLoaderIT.isin(n))
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into instrument_provider_key (provider, provider_key, instrument_id,
                                                 first_seen_on, last_seen_on)
            values ('FAKE', :key, :id, '2025-04-01', '2025-04-01')
            """)
        .param("key", symbol)
        .param("id", id)
        .update();
    return id;
  }

  /** Price {@code before} up to session 40, then {@code after}; volume likewise. */
  private List<Candle> history(String before, long volBefore, String after, long volAfter) {
    List<Candle> out = new ArrayList<>();
    for (int i = 0; i < days.size(); i++) {
      BigDecimal p = new BigDecimal(i < 40 ? before : after);
      out.add(Candle.daily(days.get(i), p, p, p, p, i < 40 ? volBefore : volAfter));
    }
    return out;
  }

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate price_adjustment, paper_review, paper_equity, paper_signal_snapshot,"
                + " paper_trade, paper_position, paper_order, paper_account_settings, paper_account_event, paper_account, candle_quality,"
                + " historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias,"
                + " instrument_provider_key, instrument restart identity cascade")
        .update();
    days = calendar.tradingDaysBetween(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 4, 4));
    Instant stored = Instant.parse("2025-04-04T15:00:00Z");

    long split = share("SPLITCO", 1);
    candles.upsert(split, Interval.DAY, "FAKE", history("1000", 100, "500", 200), stored);
    served.put("SPLITCO", history("500", 200, "500", 200));

    long crash = share("CRASHCO", 2);
    candles.upsert(crash, Interval.DAY, "FAKE", history("800", 100, "400", 100), stored);
    served.put("CRASHCO", history("800", 100, "400", 100));

    var ingestion =
        new CandleIngestionService(
            provider, candles, new CandleValidator(calendar, QualityRules.defaults()), clock);
    service =
        new PriceAdjustmentService(
            reader.raw(), adjustments, candles, ingestion, provider, clock, 300);
  }

  @Test
  void reSyncsRescaledHistoryAndKeepsGapsTheProviderAlsoShows() {
    var result = service.detectAll();

    assertThat(result.resynced()).containsExactly("SPLITCO");
    assertThat(result.resyncFailed()).isEmpty();
    // SPLITCO's stored bars are now the provider's: no gap left, so no row.
    var rows = adjustments.list("");
    assertThat(rows).extracting(PriceAdjustmentRepository.Row::symbol).containsExactly("CRASHCO");
    var crash = rows.get(0);
    assertThat(crash.status()).isEqualTo("UNCONFIRMED"); // halved, but volume did not rise
    assertThat(crash.providerCheckedOn()).isEqualTo(LocalDate.of(2025, 4, 5));
    assertThat(
            jdbc.sql(
                    "select close from candle c join instrument i on i.id = c.instrument_id"
                        + " where i.trading_symbol = 'SPLITCO' order by ts limit 1")
                .query(BigDecimal.class)
                .single())
        .isEqualByComparingTo("500");
  }

  @Test
  void aGapIsCheckedWithTheProviderOnlyOnceAndReviewsSurvive() {
    service.detectAll();
    int afterFirst = calls;
    var crash = adjustments.list("").get(0);
    adjustments.review(crash.instrumentId(), "FAKE", crash.exDate(), "REJECTED", "a real fall");

    var second = service.detectAll();

    assertThat(calls).isEqualTo(afterFirst);
    assertThat(second.providerChecks()).isZero();
    assertThat(second.keptReviewed()).isEqualTo(1);
    assertThat(adjustments.list("").get(0).status()).isEqualTo("REJECTED");
  }
}
