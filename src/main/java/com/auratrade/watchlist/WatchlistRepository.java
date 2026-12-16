package com.auratrade.watchlist;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Watchlist rows. Plain SQL through {@link JdbcClient}; no business rules here. */
public class WatchlistRepository {

  public record Watchlist(long id, long accountId) {}

  /** A stored item. {@code addedSession} and {@code addedClose} are null when no bar existed. */
  public record Item(
      long instrumentId,
      String symbol,
      Instant addedAt,
      String addedBy,
      String addedFrom,
      LocalDate addedSession,
      BigDecimal addedClose,
      BigDecimal scoreAtAdd,
      List<String> tagsAtAdd,
      String note) {}

  private final JdbcClient jdbc;

  public WatchlistRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** The account's list, created on first use. The account must exist (foreign key). */
  public Watchlist forAccount(long accountId, java.time.Instant now) {
    jdbc.sql(
            """
            insert into watchlist (account_id, created_at) values (:account, :now)
            on conflict (account_id) do nothing
            """)
        .param("account", accountId)
        .param("now", Timestamp.from(now))
        .update();
    return jdbc.sql("select id, account_id from watchlist where account_id = :account")
        .param("account", accountId)
        .query((rs, n) -> new Watchlist(rs.getLong(1), rs.getLong(2)))
        .single();
  }

  /** Oldest first, so the list keeps the order the owner built it in. */
  public List<Item> items(long watchlistId) {
    return jdbc.sql(
            """
            select instrument_id, symbol, added_at, added_by, added_from, added_session, added_close,
                   score_at_add, tags_at_add, note
            from watchlist_item w where w.watchlist_id = :id
              and exists (select 1 from instrument_live il where il.id = w.instrument_id)
            order by added_at, symbol
            """)
        .param("id", watchlistId)
        .query(WatchlistRepository::item)
        .list();
  }

  public int count(long watchlistId) {
    return jdbc.sql(
            """
            select count(*) from watchlist_item w where w.watchlist_id = :id
              and exists (select 1 from instrument_live il where il.id = w.instrument_id)
            """)
        .param("id", watchlistId)
        .query(Integer.class)
        .single();
  }

  /** Shares on an account's list; 0 when it has none yet. */
  public int countForAccount(long accountId) {
    return jdbc.sql(
            """
            select count(*) from watchlist_item i join watchlist w on w.id = i.watchlist_id
            where w.account_id = :account
              and exists (select 1 from instrument_live il where il.id = i.instrument_id)
            """)
        .param("account", accountId)
        .query(Integer.class)
        .single();
  }

  /** False when the share is already on the list (the existing row is kept as it was). */
  public boolean add(long watchlistId, Item item) {
    return jdbc.sql(
                """
                insert into watchlist_item (watchlist_id, instrument_id, symbol, added_at, added_by,
                    added_from, added_session, added_close, score_at_add, tags_at_add, note)
                select :list, il.id, :symbol, :addedAt, :by, :from, :session, :close, :score,
                       cast(:tags as text[]), :note
                from instrument_live il
                where il.id = :instrument
                on conflict (watchlist_id, instrument_id) do nothing
                """)
            .param("list", watchlistId)
            .param("instrument", item.instrumentId())
            .param("symbol", item.symbol())
            .param("addedAt", Timestamp.from(item.addedAt()))
            .param("by", item.addedBy())
            .param("from", item.addedFrom())
            .param("session", item.addedSession())
            .param("close", item.addedClose())
            .param("score", item.scoreAtAdd())
            .param("tags", pgArray(item.tagsAtAdd()))
            .param("note", item.note())
            .update()
        == 1;
  }

  public boolean remove(long watchlistId, long instrumentId) {
    return jdbc.sql("delete from watchlist_item where watchlist_id = :list and instrument_id = :id")
            .param("list", watchlistId)
            .param("id", instrumentId)
            .update()
        == 1;
  }

  /** Tags are lower-case words and hyphens (scorer ids), so no quoting is needed. */
  private static String pgArray(List<String> tags) {
    for (String t : tags) {
      if (!t.matches("[a-z0-9-]+")) {
        throw new IllegalArgumentException("unexpected tag: " + t);
      }
    }
    return "{" + String.join(",", tags) + "}";
  }

  private static Item item(ResultSet rs, int n) throws SQLException {
    Array tags = rs.getArray("tags_at_add");
    return new Item(
        rs.getLong("instrument_id"),
        rs.getString("symbol"),
        rs.getTimestamp("added_at").toInstant(),
        rs.getString("added_by"),
        rs.getString("added_from"),
        rs.getObject("added_session", LocalDate.class),
        rs.getBigDecimal("added_close"),
        rs.getBigDecimal("score_at_add"),
        tags == null ? List.of() : Arrays.asList((String[]) tags.getArray()),
        rs.getString("note"));
  }
}
