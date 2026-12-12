package com.auratrade.news;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Compares the exact draft version against independently qualified reference evidence. */
@Service
class IndependentSpecialistVerification {
  private final JdbcClient jdbc;
  private final Clock clock;

  IndependentSpecialistVerification(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  boolean ready(List<String> sources) {
    return jdbc.sql(
            """
            select exists (
              select 1
                from specialist_verification_reference q
                join market_intelligence_event e on e.id = q.event_id
                join market_intelligence_source_document s on s.id = e.source_document_id
               where s.source_name in (:sources) and q.qualified_at <= :now
                 and s.content_hash = q.source_hash and s.canonical_url <> q.independent_url
            )
            """)
        .param("sources", sources)
        .param("now", Timestamp.from(clock.instant()))
        .query(Boolean.class)
        .single();
  }

  void verifyCompletedDrafts(List<String> sources) {
    jdbc.sql(
            """
            with candidates as (
                select r.event_id, r.lease_token, r.summary, s.canonical_url,
                       s.content_hash, q.source_hash, q.independent_url, q.expected_summary,
                       q.qualification_version, q.qualified_at
                  from market_intelligence_shadow_review r
                  join market_intelligence_event e on e.id = r.event_id
                  join market_intelligence_source_document s on s.id = e.source_document_id
                  left join specialist_verification_reference q on q.event_id = e.id
                  left join specialist_independent_verification v on
                       v.event_id = r.event_id and v.draft_version = r.lease_token
                 where r.automatic and r.state = 'REVIEW_REQUIRED' and s.source_name in (:sources)
                   and (v.event_id is null or (v.verdict = 'REVIEW_REQUIRED' and q.qualified_at <= :now))
                 order by r.finished_at, r.event_id
                 limit 50
            ), evaluated as (
                select *, case
                    when qualification_version is null or qualified_at > :now
                      then 'INDEPENDENT_REFERENCE_REQUIRED'
                    when content_hash <> source_hash or canonical_url = independent_url
                      then 'REFERENCE_REVISION_MISMATCH'
                    when summary is distinct from expected_summary then 'DRAFT_DIFFERS_FROM_REFERENCE'
                    else 'QUALIFIED_REFERENCE_MATCH'
                  end as reason
                from candidates
            )
            insert into specialist_independent_verification
              (event_id, draft_version, verdict, reason, verified_at, independent_url, qualification_version)
            select event_id, lease_token,
                   case reason
                     when 'QUALIFIED_REFERENCE_MATCH' then 'VERIFIED'
                     when 'INDEPENDENT_REFERENCE_REQUIRED' then 'REVIEW_REQUIRED'
                     else 'QUARANTINED'
                   end,
                   reason, :now,
                   case when qualified_at <= :now then independent_url end,
                   case when qualified_at <= :now then qualification_version end
              from evaluated
            on conflict (event_id, draft_version) do update
               set verdict = excluded.verdict, reason = excluded.reason, verified_at = excluded.verified_at,
                   independent_url = excluded.independent_url, qualification_version = excluded.qualification_version
             where specialist_independent_verification.verdict = 'REVIEW_REQUIRED'
               and excluded.verdict <> 'REVIEW_REQUIRED'
            """)
        .param("sources", sources)
        .param("now", Timestamp.from(clock.instant()))
        .update();
  }
}
