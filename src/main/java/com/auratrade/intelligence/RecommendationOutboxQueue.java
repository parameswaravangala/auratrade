package com.auratrade.intelligence;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Durable lease operations; no network I/O occurs while claiming rows. */
final class RecommendationOutboxQueue {
  private final JdbcClient jdbc;

  RecommendationOutboxQueue(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Event(long id, long recommendationId, int revision, int attempt, UUID token) {}

  /**
   * Atomically claim a bounded batch. Expired leases are reclaimable; the token fences old workers.
   * Database time is authoritative for lease expiry.
   */
  List<Event> claim(int limit, int leaseSeconds) {
    if (limit < 1 || limit > 100 || leaseSeconds < 1 || leaseSeconds > 300) {
      throw new IllegalArgumentException("invalid outbox claim bounds");
    }
    UUID token = UUID.randomUUID();
    return jdbc.sql(
            """
            with pending as (
              select id from recommendation_outbox
              where delivered_at is null and next_attempt_at <= statement_timestamp()
                and (lease_until is null or lease_until <= statement_timestamp())
              order by next_attempt_at,id
              limit :limit for update skip locked
            )
            update recommendation_outbox o
            set lease_token=:token,
                lease_until=statement_timestamp()+make_interval(secs=>:seconds),
                delivery_attempts=o.delivery_attempts+1
            from pending where o.id=pending.id
            returning o.id,o.recommendation_id,o.revision,o.delivery_attempts
            """)
        .param("limit", limit)
        .param("seconds", leaseSeconds)
        .param("token", token)
        .query(
            (rs, n) -> new Event(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getInt(4), token))
        .list();
  }

  boolean acknowledge(Event event) {
    return jdbc.sql(
                """
                update recommendation_outbox
                set delivered_at=statement_timestamp(),lease_token=null,lease_until=null
                where id=:id and lease_token=:token and delivered_at is null
                  and lease_until>statement_timestamp()
                """)
            .param("id", event.id())
            .param("token", event.token())
            .update()
        == 1;
  }

  boolean retry(Event event) {
    int delay = 1 << Math.min(8, Math.max(0, event.attempt() - 1));
    return jdbc.sql(
                """
                update recommendation_outbox
                set next_attempt_at=statement_timestamp()+make_interval(secs=>:delay),
                    lease_token=null,lease_until=null
                where id=:id and lease_token=:token and delivered_at is null
                  and lease_until>statement_timestamp()
                """)
            .param("id", event.id())
            .param("token", event.token())
            .param("delay", delay)
            .update()
        == 1;
  }
}
