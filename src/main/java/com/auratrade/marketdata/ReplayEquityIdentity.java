package com.auratrade.marketdata;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Read-only resolution of the instrument ID for an NSE equity used by the full-market replay.
 *
 * <p>The replay never creates or changes an instrument. It accepts an ISIN only when it is valid
 * and maps to an existing NSE equity identity: a LIVE_MASTER row in series and segment EQ, or a
 * HISTORICAL_ONLY row with at least one EQ observation in the archives. Anything else is refused.
 * Creating historical identities stays with the reviewed OM-27 insertion gate.
 */
@Component
public class ReplayEquityIdentity {

  private final JdbcClient jdbc;

  public ReplayEquityIdentity(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** The existing validated NSE equity identity for {@code isin}; refuses otherwise. */
  public long existingIdFor(String isin) {
    if (isin == null || !Isin.isValid(isin)) {
      throw new IllegalArgumentException("replay refused: invalid ISIN " + isin);
    }
    return jdbc.sql(
            """
            select i.id from instrument i
            where i.exchange = 'NSE' and i.isin = :isin
              and (
                (i.identity_scope = 'LIVE_MASTER' and i.segment = 'EQ' and i.series = 'EQ')
                or (i.identity_scope = 'HISTORICAL_ONLY' and exists (
                      select 1 from historical_identity_observation o
                      where o.instrument_id = i.id and o.series = 'EQ')))
            """)
        .param("isin", isin)
        .query(Long.class)
        .optional()
        .orElseThrow(() ->
            new IllegalArgumentException(
                "replay refused: no validated NSE equity identity for ISIN " + isin));
  }
}
