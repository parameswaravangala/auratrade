package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 full-market replay identity: an unknown ISIN becomes a HISTORICAL_ONLY identity with no
 * master fields, and an existing NSE identity is reused without any change to its master row.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ReplayEquityIdentityIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;
  @Autowired ReplayEquityIdentity identity;

  @Test
  void unknownIsinBecomesHistoricalOnlyWithoutMasterFields() {
    String isin = "INZZRPLTST01";

    long id = identity.idFor(isin);

    Map<String, Object> row =
        jdbc.sql(
                """
                select identity_scope, trading_symbol, series, segment, instrument_type,
                       tick_size, lot_size, first_seen_on, last_seen_on
                from instrument where id = :id
                """)
            .param("id", id)
            .query()
            .singleRow();
    assertThat(row.get("identity_scope")).isEqualTo("HISTORICAL_ONLY");
    for (String field :
        java.util.List.of(
            "trading_symbol",
            "series",
            "segment",
            "instrument_type",
            "tick_size",
            "lot_size",
            "first_seen_on",
            "last_seen_on")) {
      assertThat(row.get(field)).as(field).isNull();
    }
    assertThat(identity.idFor(isin)).isEqualTo(id);
  }

  @Test
  void existingLiveIdentityIsReusedAndNeverChanged() {
    String isin = "INZZRPLTST02";
    long live =
        jdbc.sql(
                """
                insert into instrument (exchange, trading_symbol, series, segment, instrument_type,
                    isin, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'RPLLIVE', 'EQ', 'EQ', 'EQ', :isin, 0.05, 1, :seen, :seen)
                returning id
                """)
            .param("isin", isin)
            .param("seen", LocalDate.of(2026, 12, 1))
            .query(Long.class)
            .single();

    long resolved = identity.idFor(isin);

    assertThat(resolved).isEqualTo(live);
    Map<String, Object> row =
        jdbc.sql(
                "select identity_scope, trading_symbol, tick_size, last_seen_on from instrument"
                    + " where id = :id")
            .param("id", live)
            .query()
            .singleRow();
    assertThat(row.get("identity_scope")).isEqualTo("LIVE_MASTER");
    assertThat(row.get("trading_symbol")).isEqualTo("RPLLIVE");
    assertThat(
            ((java.math.BigDecimal) row.get("tick_size"))
                .compareTo(new java.math.BigDecimal("0.05")))
        .isZero();
    assertThat(row.get("last_seen_on")).isEqualTo(java.sql.Date.valueOf("2026-12-01"));
  }
}
