package com.auratrade.marketdata;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Resolves the instrument ID for an NSE equity used by the full-market replay.
 *
 * <p>The replay never writes to the live master. An ISIN that already has an NSE row (live or
 * historical) keeps that row unchanged. An unknown ISIN is recorded as {@code HISTORICAL_ONLY} with
 * no master fields (V79 and V80 rules), so it cannot enter any live reader.
 */
@Component
public class ReplayEquityIdentity {

  private final JdbcClient jdbc;

  public ReplayEquityIdentity(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Returns the existing NSE instrument for {@code isin}, creating a historical-only one if none.
   */
  public long idFor(String isin) {
    jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', :isin, 'HISTORICAL_ONLY')
            on conflict (exchange, isin) where isin is not null do nothing
            """)
        .param("isin", isin)
        .update();
    return jdbc.sql("select id from instrument where exchange = 'NSE' and isin = :isin")
        .param("isin", isin)
        .query(Long.class)
        .single();
  }
}
