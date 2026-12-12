package com.auratrade.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/** Regression tests for historical context eligibility and immutable revisions. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JdbcPointInTimeContextRepositoryIT extends PostgresIntegrationTest {

  private static final Instant DECISION = Instant.parse("2026-11-27T10:00:00Z");
  private static final Instant AVAILABLE = Instant.parse("2026-11-27T09:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired JdbcNewsEventContextProvider news;
  @Autowired JdbcExposureContextProvider exposure;

  @Test
  @Transactional
  void eventLedgerUsesStableIdentityAndExcludesEventsRecordedAfterTheDecision() {
    long instrument =
        jdbc.sql(
                """
                insert into instrument
                  (exchange, trading_symbol, isin, series, segment, instrument_type, tick_size,
                   lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'MEMORYFIXTURE', 'INE00000A014', 'EQ', 'EQ', 'EQ', 0.05,
                        1, '2026-11-27', '2026-11-27')
                returning id
                """)
            .query(Long.class)
            .single();
    String trace =
        jdbc.sql(
                """
                with document as (
                  insert into market_intelligence_source_document
                    (source_name, external_id, canonical_url, title, source_seen_at, source_available_at,
                     licence_name, content_hash, raw_payload, ingestion_status, ingested_at)
                  values ('PIT_TEST', 'memory-1', 'https://example.test/memory', 'Memory', :available,
                          :available, 'fixture', repeat('a', 64), '{}', 'NORMALIZED', :available)
                  returning id
                )
                insert into market_intelligence_event
                  (source_document_id, event_type, materiality, subject_name, resolution_status,
                   instrument_id, source_available_at, created_at, interpretation)
                select id, 'CORPORATE', 'HIGH', 'Memory', 'RESOLVED', :instrument, :available,
                       :recorded, '{"private":"draft"}'::jsonb
                from document
                returning trace_id::text
                """)
            .param("instrument", instrument)
            .param("available", Timestamp.from(AVAILABLE))
            .param("recorded", Timestamp.from(DECISION))
            .query(String.class)
            .single();

    var releasedAt = DECISION.plusSeconds(30);
    jdbc.sql(
            """
            with verified as (
              insert into specialist_independent_verification
                (event_id, draft_version, verdict, reason, verified_at, independent_url, qualification_version)
              select id, gen_random_uuid(), 'VERIFIED', 'QUALIFIED_REFERENCE_MATCH', :releasedAt,
                     'https://example.test/independent', 'fixture-qualification'
                from market_intelligence_event where trace_id = cast(:traceId as uuid)
              returning event_id, draft_version, independent_url, qualification_version
            )
            insert into specialist_validated_release
              (event_id, draft_version, released_at, release_mode, released_by, summary,
               independent_url, qualification_version)
            select event_id, draft_version, :releasedAt, 'STRICT', 'fixture-owner',
                   'Validated fixture [E1].', independent_url, qualification_version
            from verified
            """)
        .param("releasedAt", Timestamp.from(releasedAt))
        .param("traceId", trace)
        .update();

    assertThat(news.asOf("NSE:INE00000A014", releasedAt.minusSeconds(1)).evidence())
        .singleElement()
        .satisfies(e -> assertThat(e.provenanceJson()).doesNotContain("validatedRelease"));
    assertThat(news.asOf("NSE:INE00000A014", releasedAt).evidence())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.sourceRecordId()).isEqualTo(trace);
          assertThat(e.provenanceJson()).contains("validatedRelease", "fixture-qualification");
          assertThat(e.payloadJson()).doesNotContain("private", "Validated fixture");
        });

    assertThat(news.asOf("NSE:INE00000A014", DECISION.minusSeconds(1)).evidence()).isEmpty();
    assertThat(news.asOf("NSE:INE00000A014", DECISION).evidence())
        .singleElement()
        .satisfies(evidence -> {
          assertThat(evidence.sourceRecordId()).isEqualTo(trace);
          assertThat(evidence.provenanceJson()).contains("https://example.test/memory");
          assertThat(evidence.payloadJson()).contains("CORPORATE").doesNotContain("draft");
        });
  }

  @Test
  void exposurePreservesProvenanceAndExpiresAtItsEffectiveBoundary() {
    jdbc.sql(
            """
            insert into market_context_observation
              (context_type, subject_type, subject_key, context_key, effective_from, effective_to,
               source_available_at, timestamp_quality, source_name, source_record_id,
               payload_schema_version, payload, provenance)
            values ('EXPOSURE', 'INSTRUMENT', 'NSE:TESTCO-EXPOSURE', 'SUPPLIER',
                    :availableAt, :expiresAt, :availableAt, 'VERIFIED', 'PIT_TEST', 'edge-1',
                    'exposure-v1', '{"target":"NSE:TEST-SUPPLIER"}'::jsonb,
                    '{"record":"fixture-1"}'::jsonb)
            """)
        .param("availableAt", Timestamp.from(AVAILABLE))
        .param("expiresAt", Timestamp.from(DECISION.plusSeconds(60)))
        .update();

    assertThat(exposure.asOf("NSE:TESTCO-EXPOSURE", AVAILABLE.minusSeconds(1)).evidence())
        .isEmpty();
    assertThat(exposure.asOf("NSE:TESTCO-EXPOSURE", DECISION).evidence())
        .singleElement()
        .satisfies(evidence -> {
          assertThat(evidence.sourceRecordId()).isEqualTo("edge-1");
          assertThat(evidence.provenanceJson()).contains("fixture-1");
          assertThat(evidence.payloadJson()).contains("NSE:TEST-SUPPLIER");
        });
    assertThat(exposure.asOf("NSE:TESTCO-EXPOSURE", DECISION.plusSeconds(60)).evidence()).isEmpty();
  }

  private void observation(
      String subjectKey,
      String recordId,
      int revision,
      Instant availableAt,
      String timestampQuality,
      String qualityStatus,
      boolean retraction,
      Instant effectiveFrom,
      Instant effectiveTo) {
    jdbc.sql(
            """
            insert into market_context_observation
              (context_type, subject_type, subject_key, context_key, effective_from, effective_to,
               event_at, published_at, source_available_at, timestamp_quality, source_name,
               source_record_id, revision, is_retraction, payload_schema_version, payload,
               provenance, quality_status, ingested_at)
            values ('NEWS_EVENT', 'INSTRUMENT', :subjectKey, 'CORPORATE_NEWS',
                    :effectiveFrom, :effectiveTo, :availableAt, :availableAt, :availableAt,
                    :timestampQuality, 'PIT_TEST', :recordId, :revision, :retraction,
                    'test-v1', cast(:payload as jsonb), '{}'::jsonb, :qualityStatus,
                    :ingestedAt)
            """)
        .param("subjectKey", subjectKey)
        .param("effectiveFrom", effectiveFrom == null ? null : Timestamp.from(effectiveFrom))
        .param("effectiveTo", effectiveTo == null ? null : Timestamp.from(effectiveTo))
        .param("availableAt", Timestamp.from(availableAt))
        .param("timestampQuality", timestampQuality)
        .param("recordId", recordId)
        .param("revision", revision)
        .param("retraction", retraction)
        .param("payload", "{\"revision\":" + revision + "}")
        .param("qualityStatus", qualityStatus)
        .param("ingestedAt", Timestamp.from(Instant.parse("2026-12-01T00:00:00Z")))
        .update();
  }

  @Test
  void lateCorrectionDoesNotRewriteWhatWasKnownAtDecisionTime() {
    observation(
        "NSE:TESTCO-LATE", "article-1", 1, AVAILABLE, "VERIFIED", "VALID", false, null, null);
    observation(
        "NSE:TESTCO-LATE",
        "article-1",
        2,
        Instant.parse("2026-11-28T08:00:00Z"),
        "VERIFIED",
        "VALID",
        false,
        null,
        null);

    var asOfDecision = news.asOf("NSE:TESTCO-LATE", DECISION);
    var afterCorrection = news.asOf("NSE:TESTCO-LATE", Instant.parse("2026-11-29T12:00:00Z"));

    assertThat(asOfDecision.availability())
        .isEqualTo(PointInTimeContextProvider.Availability.AVAILABLE);
    assertThat(asOfDecision.evidence()).hasSize(1);
    assertThat(asOfDecision.evidence().getFirst().revision()).isEqualTo(1);
    assertThat(afterCorrection.evidence()).hasSize(1);
    assertThat(afterCorrection.evidence().getFirst().revision()).isEqualTo(2);
  }

  @Test
  void aRetractionOnlyRemovesEvidenceFromTheTimeItBecamePublic() {
    observation(
        "NSE:TESTCO-RETRACT", "article-2", 1, AVAILABLE, "VERIFIED", "VALID", false, null, null);
    observation(
        "NSE:TESTCO-RETRACT",
        "article-2",
        2,
        Instant.parse("2026-11-28T08:00:00Z"),
        "VERIFIED",
        "VALID",
        true,
        null,
        null);

    assertThat(news.asOf("NSE:TESTCO-RETRACT", DECISION).evidence())
        .extracting(PointInTimeContextProvider.Evidence::revision)
        .containsExactly(1);
    assertThat(news.asOf("NSE:TESTCO-RETRACT", Instant.parse("2026-11-29T12:00:00Z")).evidence())
        .isEmpty();
  }

  @Test
  void unknownAndDateOnlyTimestampsAreNotEligibleForHistoricalReplay() {
    observation(
        "NSE:TESTCO-UNKNOWN", "article-3", 1, AVAILABLE, "DATE_ONLY", "VALID", false, null, null);
    observation(
        "NSE:TESTCO-UNKNOWN", "article-4", 1, AVAILABLE, "UNKNOWN", "VALID", false, null, null);

    var result = news.asOf("NSE:TESTCO-UNKNOWN", DECISION);

    assertThat(result.availability())
        .isEqualTo(PointInTimeContextProvider.Availability.UNAVAILABLE);
    assertThat(result.evidence()).isEmpty();
    assertThat(result.unavailableReason()).contains("No timestamp-eligible observation");
  }

  @Test
  void effectivePeriodMustIncludeTheDecisionInstant() {
    observation(
        "NSE:TESTCO-EFFECTIVE",
        "article-5",
        1,
        AVAILABLE,
        "VERIFIED",
        "VALID",
        false,
        Instant.parse("2026-11-28T00:00:00Z"),
        null);

    assertThat(news.asOf("NSE:TESTCO-EFFECTIVE", DECISION).evidence()).isEmpty();
  }

  @Test
  void staleAndPartialQualityRemainExplicit() {
    observation(
        "NSE:TESTCO-PARTIAL", "article-6", 1, AVAILABLE, "VERIFIED", "PARTIAL", false, null, null);
    var partial = news.asOf("NSE:TESTCO-PARTIAL", DECISION);
    assertThat(partial.availability()).isEqualTo(PointInTimeContextProvider.Availability.PARTIAL);

    observation(
        "NSE:TESTCO-STALE", "article-7", 1, AVAILABLE, "VERIFIED", "STALE", false, null, null);
    var stale = news.asOf("NSE:TESTCO-STALE", DECISION);
    assertThat(stale.availability()).isEqualTo(PointInTimeContextProvider.Availability.STALE);
  }

  @Test
  void observationRowsCannotBeUpdatedOrDeleted() {
    observation(
        "NSE:TESTCO-APPEND", "article-8", 1, AVAILABLE, "VERIFIED", "VALID", false, null, null);

    assertThatThrownBy(() ->
            jdbc.sql(
                    "update market_context_observation set quality_status='STALE' "
                        + "where source_name='PIT_TEST' and source_record_id='article-8'")
                .update())
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("append-only");
    assertThatThrownBy(() ->
            jdbc.sql(
                    "delete from market_context_observation "
                        + "where source_name='PIT_TEST' and source_record_id='article-8'")
                .update())
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("append-only");
  }
}
