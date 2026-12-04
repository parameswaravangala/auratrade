package com.auratrade.platform.notifications;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Stores and reads in-app notifications. Messages are written by code, never by a model. */
public class Notifications {

  public record Notification(
      long id,
      NotificationKind kind,
      String message,
      String link,
      Instant createdAt,
      Instant readAt) {}

  private final JdbcClient jdbc;
  private final Clock clock;

  public Notifications(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  public void notify(long userId, NotificationKind kind, String message, String link) {
    jdbc.sql(
            """
            insert into user_notification (user_id, kind, message, link, created_at)
            values (:u, :k, :m, :l, :t)
            """)
        .param("u", userId)
        .param("k", kind.name())
        .param("m", message.length() > 1000 ? message.substring(0, 1000) : message)
        .param("l", link)
        .param("t", Timestamp.from(clock.instant()))
        .update();
  }

  /** Newest first. */
  public List<Notification> list(long userId, int limit) {
    return jdbc.sql(
            """
            select id, kind, message, link, created_at, read_at from user_notification
             where user_id = :u order by created_at desc, id desc limit :limit
            """)
        .param("u", userId)
        .param("limit", Math.max(1, Math.min(limit, 200)))
        .query((rs, n) ->
            new Notification(
                rs.getLong(1),
                NotificationKind.valueOf(rs.getString(2)),
                rs.getString(3),
                rs.getString(4),
                rs.getTimestamp(5).toInstant(),
                rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant()))
        .list();
  }

  public int unread(long userId) {
    return jdbc.sql("select count(*) from user_notification where user_id = :u and read_at is null")
        .param("u", userId)
        .query(Integer.class)
        .single();
  }

  /** Marks one of the user's own notifications read; another user's id changes nothing. */
  public void markRead(long userId, long id) {
    jdbc.sql(
            "update user_notification set read_at = :t where id = :id and user_id = :u"
                + " and read_at is null")
        .param("t", Timestamp.from(clock.instant()))
        .param("id", id)
        .param("u", userId)
        .update();
  }

  public void markAllRead(long userId) {
    jdbc.sql("update user_notification set read_at = :t where user_id = :u and read_at is null")
        .param("t", Timestamp.from(clock.instant()))
        .param("u", userId)
        .update();
  }
}
