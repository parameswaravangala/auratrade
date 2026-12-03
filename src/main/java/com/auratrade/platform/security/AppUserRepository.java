package com.auratrade.platform.security;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code app_user} over JdbcClient. Only this package reads password hashes. */
public class AppUserRepository {

  /** After this many failed sign-ins in a row a username is locked. */
  public static final int MAX_FAILED_ATTEMPTS = 5;

  private static final String COLUMNS =
      "id, username, display_name, role, status, must_change_password, locked_until,"
          + " last_sign_in_at, created_at, created_by";

  private final JdbcClient jdbc;

  public AppUserRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<AppUser> find(String username) {
    return jdbc.sql("select " + COLUMNS + " from app_user where username = :u")
        .param("u", PasswordPolicy.normaliseUsername(username))
        .query(AppUserRepository::map)
        .optional();
  }

  public Optional<AppUser> find(long id) {
    return jdbc.sql("select " + COLUMNS + " from app_user where id = :id")
        .param("id", id)
        .query(AppUserRepository::map)
        .optional();
  }

  public List<AppUser> all() {
    return jdbc.sql("select " + COLUMNS + " from app_user order by id")
        .query(AppUserRepository::map)
        .list();
  }

  public boolean anyActiveOwner() {
    return jdbc.sql(
            "select exists (select 1 from app_user where role = 'OWNER' and status = 'ACTIVE')")
        .query(Boolean.class)
        .single();
  }

  /** The hash, for authentication only. */
  Optional<String> passwordHash(String username) {
    return jdbc.sql("select password_hash from app_user where username = :u")
        .param("u", PasswordPolicy.normaliseUsername(username))
        .query(String.class)
        .optional();
  }

  long insert(
      String username,
      String displayName,
      String passwordHash,
      Role role,
      boolean mustChangePassword,
      Instant at,
      String by) {
    return jdbc.sql(
            """
            insert into app_user (username, display_name, password_hash, role,
                                  must_change_password, created_at, created_by)
            values (:u, :d, :h, :r, :m, :t, :by)
            returning id
            """)
        .param("u", username)
        .param("d", displayName)
        .param("h", passwordHash)
        .param("r", role.name())
        .param("m", mustChangePassword)
        .param("t", Timestamp.from(at))
        .param("by", by)
        .query(Long.class)
        .single();
  }

  void setPassword(long id, String hash, boolean mustChange, Instant at) {
    jdbc.sql(
            """
            update app_user set password_hash = :h, must_change_password = :m,
                   password_changed_at = :t, failed_attempts = 0, locked_until = null
             where id = :id
            """)
        .param("h", hash)
        .param("m", mustChange)
        .param("t", Timestamp.from(at))
        .param("id", id)
        .update();
  }

  void setStatus(long id, boolean active) {
    jdbc.sql("update app_user set status = :s where id = :id")
        .param("s", active ? "ACTIVE" : "DISABLED")
        .param("id", id)
        .update();
  }

  void setDisplayName(long id, String displayName) {
    jdbc.sql("update app_user set display_name = :d where id = :id")
        .param("d", displayName)
        .param("id", id)
        .update();
  }

  /** A good sign-in: clears the failure count and any lockout. */
  void recordSuccess(String username, Instant at) {
    jdbc.sql(
            "update app_user set failed_attempts = 0, locked_until = null, last_sign_in_at = :t"
                + " where username = :u")
        .param("t", Timestamp.from(at))
        .param("u", PasswordPolicy.normaliseUsername(username))
        .update();
  }

  /**
   * A failed sign-in. The fifth failure in a row locks the username until {@code lockUntil} and
   * resets the count. Unknown usernames change nothing. Returns true if this failure locked it.
   */
  boolean recordFailure(String username, Instant lockUntil) {
    return jdbc.sql(
            """
            update app_user
               set failed_attempts = case when failed_attempts + 1 >= :max then 0
                                          else failed_attempts + 1 end,
                   locked_until = case when failed_attempts + 1 >= :max then :until
                                       else locked_until end
             where username = :u
            returning locked_until = :until
            """)
        .param("max", MAX_FAILED_ATTEMPTS)
        .param("until", Timestamp.from(lockUntil))
        .param("u", PasswordPolicy.normaliseUsername(username))
        .query(Boolean.class)
        .optional()
        .orElse(false);
  }

  private static AppUser map(ResultSet rs, int n) throws SQLException {
    return new AppUser(
        rs.getLong("id"),
        rs.getString("username"),
        rs.getString("display_name"),
        Role.valueOf(rs.getString("role")),
        "ACTIVE".equals(rs.getString("status")),
        rs.getBoolean("must_change_password"),
        instant(rs.getTimestamp("locked_until")),
        instant(rs.getTimestamp("last_sign_in_at")),
        instant(rs.getTimestamp("created_at")),
        rs.getString("created_by"));
  }

  private static Instant instant(Timestamp t) {
    return t == null ? null : t.toInstant();
  }
}
