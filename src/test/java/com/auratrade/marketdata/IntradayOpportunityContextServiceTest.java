package com.auratrade.marketdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.auratrade.context.FundamentalContextProvider;
import com.auratrade.context.InstitutionalContextProvider;
import com.auratrade.context.NewsEventContextProvider;
import com.auratrade.context.PointInTimeContextProvider;
import com.auratrade.context.SectorContextProvider;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IntradayOpportunityContextServiceTest {
  private static final Instant SIGNAL_AT = Instant.parse("2026-12-01T04:30:00Z");
  private static final LocalDate SESSION = LocalDate.of(2026, 12, 1);

  @Test
  void queriesAllEvidenceAtSignalTimeAndExcludesSameSessionDailyClose() {
    IntradayOpportunityRepository opportunities = mock(IntradayOpportunityRepository.class);
    SectorContextProvider sector = mock(SectorContextProvider.class);
    InstitutionalContextProvider institutional = mock(InstitutionalContextProvider.class);
    FundamentalContextProvider fundamental = mock(FundamentalContextProvider.class);
    NewsEventContextProvider news = mock(NewsEventContextProvider.class);
    CandleSeriesReader candles = mock(CandleSeriesReader.class);
    MarketDataProvider provider = mock(MarketDataProvider.class);
    var opportunity =
        new IntradayOpportunityRepository.Opportunity(
            9L,
            42L,
            "ABC",
            "ABC Industries",
            IntradaySignal.Type.OPENING_RANGE_BREAKOUT,
            SIGNAL_AT,
            SESSION,
            BigDecimal.valueOf(101),
            BigDecimal.valueOf(100),
            BigDecimal.valueOf(100),
            BigDecimal.valueOf(2),
            80,
            "opening range breakout",
            "DISCOVERED",
            0L,
            SIGNAL_AT,
            SIGNAL_AT);
    var unavailable =
        new PointInTimeContextProvider.ContextResult(
            PointInTimeContextProvider.ContextType.SECTOR,
            "ABC",
            SIGNAL_AT,
            PointInTimeContextProvider.Availability.UNAVAILABLE,
            List.of(),
            "no eligible evidence");
    when(opportunities.findById(9L)).thenReturn(Optional.of(opportunity));
    when(sector.asOf("ABC", SIGNAL_AT)).thenReturn(unavailable);
    when(institutional.asOf("ABC", SIGNAL_AT)).thenReturn(unavailable);
    when(fundamental.asOf("ABC", SIGNAL_AT)).thenReturn(unavailable);
    when(opportunities.newsSubject(42L)).thenReturn(Optional.of("NSE:INE111A01010"));
    when(news.asOf("NSE:INE111A01010", SIGNAL_AT)).thenReturn(unavailable);
    when(provider.supportedIntervals()).thenReturn(Set.of(Interval.DAY));
    when(provider.name()).thenReturn("test-feed");
    when(candles.index("test-feed", Interval.DAY, "NIFTY 50", SESSION.minusDays(1), 221))
        .thenReturn(Optional.empty());

    var service =
        new IntradayOpportunityContextService(
            opportunities, sector, institutional, fundamental, news, candles, List.of(provider));

    var bundle = service.forOpportunity(9L);

    assertEquals("ABC", bundle.symbol());
    assertEquals(
        PointInTimeContextProvider.Availability.UNAVAILABLE, bundle.sector().availability());
    assertEquals("UNAVAILABLE", bundle.marketRegime().status());
    verify(sector).asOf("ABC", SIGNAL_AT);
    verify(institutional).asOf("ABC", SIGNAL_AT);
    verify(fundamental).asOf("ABC", SIGNAL_AT);
    verify(news).asOf("NSE:INE111A01010", SIGNAL_AT);
    verify(candles).index("test-feed", Interval.DAY, "NIFTY 50", SESSION.minusDays(1), 221);
  }
}
