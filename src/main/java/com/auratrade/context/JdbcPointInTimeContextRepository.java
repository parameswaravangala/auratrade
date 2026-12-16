package com.auratrade.context;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Historical context read model. Publication/source-availability time, never ingestion time,
 * controls eligibility. A revision published after the decision instant is invisible to replay.
 */
@Repository
public class JdbcPointInTimeContextRepository {
  private final JdbcClient jdbc;

  public JdbcPointInTimeContextRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public List<PointInTimeContextProvider.Evidence> asOf(
      PointInTimeContextProvider.ContextType type, String subjectKey, Instant decisionAt) {
    return jdbc.sql(
            """
            select o.source_name, o.source_record_id, o.revision, o.event_at, o.published_at,
                   o.source_available_at, o.effective_from, o.effective_to, o.ingested_at,
                   o.timestamp_quality, o.payload_schema_version, o.payload::text,
                   o.provenance::text, o.is_retraction, o.quality_status
            from market_context_observation o
            where o.context_type = :contextType
              and o.subject_key = :subjectKey
              and o.source_available_at <= :decisionAt
              and o.timestamp_quality in ('VERIFIED', 'PROVIDER_ASSERTED')
              and (o.effective_from is null or o.effective_from <= :decisionAt)
              and (o.effective_to is null or o.effective_to > :decisionAt)
              and o.quality_status in ('VALID', 'PARTIAL', 'STALE')
              and not exists (
                select 1
                from market_context_observation newer
                where newer.source_name = o.source_name
                  and newer.source_record_id = o.source_record_id
                  and newer.revision > o.revision
                  and newer.source_available_at <= :decisionAt
                  and newer.timestamp_quality in ('VERIFIED', 'PROVIDER_ASSERTED')
              )
            order by o.source_available_at desc, o.id desc
            """)
        .param("contextType", type.name())
        .param("subjectKey", subjectKey)
        .param("decisionAt", Timestamp.from(decisionAt))
        .query(this::mapEvidence)
        .list();
  }

  public List<PointInTimeContextProvider.Evidence> recordedNewsEventsAsOf(
      String subjectKey, Instant decisionAt) {
    return jdbc.sql(
            """
            select s.source_name, e.trace_id::text as source_record_id, 1 as revision,
                   e.event_at, e.published_at,
                   greatest(e.source_available_at, s.source_available_at) as source_available_at,
                   null::timestamptz as effective_from, null::timestamptz as effective_to,
                   e.created_at as ingested_at, 'PROVIDER_ASSERTED' as timestamp_quality,
                   'event-ledger-v1' as payload_schema_version,
                   jsonb_build_object('eventType', e.event_type, 'materiality', e.materiality,
                                      'facts', e.facts)::text as payload,
                   jsonb_build_object('canonicalUrl', s.canonical_url,
                                      'sourceDocumentId', s.id,
                                      'traceId', e.trace_id,
                                      'contentHash', s.content_hash)
                   || case when released.event_id is null then '{}'::jsonb
                           else jsonb_build_object('validatedRelease',
                               jsonb_build_object('draftVersion', released.draft_version,
                                                  'releasedAt', released.released_at,
                                                  'qualificationVersion', released.qualification_version))
                      end as provenance,
                   false as is_retraction, 'VALID' as quality_status
            from market_intelligence_event e
            join market_intelligence_source_document s on s.id = e.source_document_id
            join instrument_live i on i.id = e.instrument_id
            left join specialist_validated_release released
              on released.event_id = e.id and released.released_at <= :decisionAt
            where concat(i.exchange, ':', i.isin) = :subjectKey
              and e.resolution_status = 'RESOLVED'
              and s.ingestion_status = 'NORMALIZED'
              and s.source_available_at <= s.source_seen_at
              and e.source_available_at <= s.source_seen_at
              and greatest(e.created_at, s.ingested_at, s.source_seen_at) <= :decisionAt
              and (e.event_at is null or e.event_at <= :decisionAt)
              and (e.published_at is null or e.published_at <= :decisionAt)
            order by source_available_at desc, e.id desc
            """)
        .param("subjectKey", subjectKey)
        .param("decisionAt", Timestamp.from(decisionAt))
        .query(this::mapEvidence)
        .list();
  }

  private PointInTimeContextProvider.Evidence mapEvidence(ResultSet rs, int row)
      throws SQLException {
    return new PointInTimeContextProvider.Evidence(
        rs.getString("source_name"),
        rs.getString("source_record_id"),
        rs.getInt("revision"),
        instant(rs, "event_at"),
        instant(rs, "published_at"),
        instant(rs, "source_available_at"),
        instant(rs, "effective_from"),
        instant(rs, "effective_to"),
        instant(rs, "ingested_at"),
        PointInTimeContextProvider.TimestampQuality.valueOf(rs.getString("timestamp_quality")),
        rs.getString("payload_schema_version"),
        rs.getString("payload"),
        rs.getString("provenance"),
        rs.getBoolean("is_retraction"),
        rs.getString("quality_status"));
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp value = rs.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }
}
