package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.SymbolResolverService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MarketIntelligenceIngestionServiceIT extends PostgresIntegrationTest {

  @Autowired MarketIntelligenceIngestionService ingestion;
  @Autowired SymbolResolverService resolver;
  @Autowired JdbcClient jdbc;
  @Autowired MarketIntelligenceTraceService traces;
  @Autowired OfficialSourceCoverageAudit coverage;

  @Test
  void persistsSourceEvidenceDeduplicatesDeliveryAndResolvesOnlyCanonicalShares() {
    String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
    String symbol = "MI" + suffix;
    long instrumentId =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'Market Intelligence Test Company',
                        :isin, 0.05, 1,
                        (select coalesce(max(last_seen_on), date '2026-01-01') from instrument where exchange = 'NSE'),
                        (select coalesce(max(last_seen_on), date '2026-01-01') from instrument where exchange = 'NSE'))
                returning id
                """)
            .param("symbol", symbol)
            .param("isin", "INE" + suffix.substring(0, 6) + "001")
            .query(Long.class)
            .single();
    resolver.refresh();

    String externalId = UUID.randomUUID().toString();
    var source =
        new MarketIntelligenceIngestionService.SourceDocument(
            "test-source",
            externalId,
            "https://example.test/news/" + externalId,
            "Test company announces a new manufacturing facility",
            Instant.parse("2026-12-01T05:00:00Z"),
            Instant.parse("2026-12-01T05:01:00Z"),
            Instant.parse("2026-12-01T05:00:00Z"),
            "Test licence",
            "https://example.test/licence",
            "{\"headline\":\"facility announcement\"}",
            "Test company announces a new manufacturing facility");
    var event =
        new MarketIntelligenceIngestionService.EventInput(
            MarketIntelligenceIngestionService.EventType.CORPORATE_ANNOUNCEMENT,
            MarketIntelligenceIngestionService.Materiality.MEDIUM,
            symbol,
            "{\"facilityCount\":1}",
            Instant.parse("2026-12-01T04:55:00Z"));

    var first = ingestion.ingest(source, event);
    var duplicate = ingestion.ingest(source, event);

    assertThat(first.sourceDocumentCreated()).isTrue();
    assertThat(first.eventCreated()).isTrue();
    assertThat(first.resolutionStatus()).isEqualTo("RESOLVED");
    assertThat(first.instrumentId()).isEqualTo(instrumentId);
    assertThat(duplicate.sourceDocumentCreated()).isFalse();
    assertThat(duplicate.eventCreated()).isFalse();
    assertThat(duplicate.sourceDocumentId()).isEqualTo(first.sourceDocumentId());
    assertThat(duplicate.eventId()).isEqualTo(first.eventId());
    assertThat(duplicate.resolutionStatus()).isEqualTo(first.resolutionStatus());
    assertThat(duplicate.instrumentId()).isEqualTo(first.instrumentId());
    assertThat(first.traceId()).isNotNull().isEqualTo(duplicate.traceId());
    jdbc.sql(
            """
            insert into official_source_expected_event
                (source_name, external_id, available_at, qualified_at, reference_url,
                 qualification_version, allowed_delay_seconds)
            values ('test-source', :detected, '2026-12-01T05:00:00Z', now(), 'https://example.test/ref-1', 'fixture', 30),
                   ('test-source', :absent, '2026-12-01T05:00:00Z', now(), 'https://example.test/ref-2', 'fixture', 30)
            """)
        .param("detected", externalId)
        .param("absent", UUID.randomUUID().toString())
        .update();
    assertThat(coverage.qualifiedCoverage(java.time.LocalDate.of(2026, 12, 1)).sources())
        .singleElement()
        .satisfies(report -> {
          assertThat(report.references()).isEqualTo(2);
          assertThat(report.detected()).isEqualTo(1);
          assertThat(report.outcomes())
              .containsEntry(OfficialSourceCoverageAudit.Outcome.LATE, 1L)
              .containsEntry(OfficialSourceCoverageAudit.Outcome.MISSING, 1L);
        });
    assertThat(
            jdbc.sql(
                    "select count(*) from market_intelligence_duplicate_delivery where event_id = :id")
                .param("id", first.eventId())
                .query(Long.class)
                .single())
        .isEqualTo(1);
    assertThat(traces.recentLatency())
        .anySatisfy(row -> {
          assertThat(row.source()).isEqualTo("test-source");
          assertThat(row.eventType()).isEqualTo("CORPORATE_ANNOUNCEMENT");
          assertThat(row.stage()).isEqualTo("PUBLICATION_TO_DETECTION");
          assertThat(row.samples()).isPositive();
          assertThat(row.p50Ms()).isEqualTo(60_000.0);
        });
  }

  @Test
  void unknownSourceAvailabilityIsRetainedButQuarantined() {
    String externalId = UUID.randomUUID().toString();
    var source =
        new MarketIntelligenceIngestionService.SourceDocument(
            "test-source",
            externalId,
            "https://example.test/news/" + externalId,
            "Timestamp quality test",
            null,
            Instant.parse("2026-12-01T05:01:00Z"),
            null,
            "Test licence",
            null,
            "{\"headline\":\"timestamp quality test\"}",
            null);
    var event =
        new MarketIntelligenceIngestionService.EventInput(
            MarketIntelligenceIngestionService.EventType.OTHER,
            MarketIntelligenceIngestionService.Materiality.UNKNOWN,
            "Unknown Issuer",
            "{}",
            null);

    var result = ingestion.ingest(source, event);
    String documentStatus =
        jdbc.sql("select ingestion_status from market_intelligence_source_document where id=:id")
            .param("id", result.sourceDocumentId())
            .query(String.class)
            .single();
    String interpretationStatus =
        jdbc.sql("select interpretation_status from market_intelligence_event where id=:id")
            .param("id", result.eventId())
            .query(String.class)
            .single();

    assertThat(documentStatus).isEqualTo("QUARANTINED");
    assertThat(interpretationStatus).isEqualTo("QUARANTINED");
    assertThat(result.resolutionStatus()).isEqualTo("UNRESOLVED");

    var laterDelivery =
        new MarketIntelligenceIngestionService.SourceDocument(
            source.sourceName(),
            source.externalId(),
            source.canonicalUrl(),
            source.title(),
            source.sourceSeenAt(),
            source.sourceSeenAt().plusSeconds(60),
            source.sourceSeenAt(),
            source.licenceName(),
            source.licenceUrl(),
            source.rawPayloadJson(),
            source.normalizedText());
    var anotherSubject =
        new MarketIntelligenceIngestionService.EventInput(
            event.eventType(), event.materiality(), "Another Unknown Issuer", "{}", null);

    MarketIntelligenceSourceAdapter<MarketIntelligenceIngestionService.SourceDocument> adapter =
        document -> new MarketIntelligenceSourceAdapter.DeliveryV1(document, anotherSubject);
    var replay = ingestion.ingest(adapter.normalize(laterDelivery));
    var stored =
        jdbc.sql(
                """
                select published_at, source_available_at, interpretation_status
                from market_intelligence_event where id = :id
                """)
            .param("id", replay.eventId())
            .query((rs, rowNum) -> {
              assertThat(rs.getTimestamp("published_at")).isNull();
              assertThat(rs.getTimestamp("source_available_at")).isNull();
              return rs.getString("interpretation_status");
            })
            .single();

    assertThat(replay.sourceDocumentId()).isEqualTo(result.sourceDocumentId());
    assertThat(replay.sourceDocumentCreated()).isFalse();
    assertThat(replay.eventCreated()).isTrue();
    assertThat(stored).isEqualTo("QUARANTINED");
    assertThat(replay.traceId()).isNotEqualTo(result.traceId());
    assertThat(
            jdbc.sql(
                    "select count(*) from market_intelligence_duplicate_delivery where event_id in (:ids)")
                .param("ids", java.util.List.of(result.eventId(), replay.eventId()))
                .query(Long.class)
                .single())
        .isZero();
    assertThat(traces.recentLatency())
        .anySatisfy(row -> {
          assertThat(row.source()).isEqualTo("test-source");
          assertThat(row.eventType()).isEqualTo("OTHER");
          assertThat(row.stage()).isEqualTo("AVAILABILITY_TO_DETECTION");
          assertThat(row.samples()).isZero();
          assertThat(row.missing()).isPositive();
          assertThat(row.p95Ms()).isNull();
        });
  }
}
