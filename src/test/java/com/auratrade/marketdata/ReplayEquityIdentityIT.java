package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 full-market replay identity (review of PR #244). The replay resolves only validated,
 * existing NSE equity identities, creates nothing, and refuses every other ISIN.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ReplayEquityIdentityIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;
  @Autowired ReplayEquityIdentity identity;

  /** A structurally valid ISIN: the eleven-character body plus its computed check digit. */
  private static String isin(String first11) {
    return first11 + Isin.checkDigit(first11);
  }

  private void liveEquity(String isin, String series) {
    jdbc.sql(
            """
            insert into instrument (exchange, trading_symbol, series, segment, instrument_type,
                isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'RPLLIVE', :series, 'EQ', 'EQ', :isin, 0.05, 1, :seen, :seen)
            """)
        .param("isin", isin)
        .param("series", series)
        .param("seen", LocalDate.of(2026, 12, 1))
        .update();
  }

  private long historicalWithEquityObservation(String isin) {
    long id =
        jdbc.sql(
                """
                insert into instrument (exchange, isin, identity_scope)
                values ('NSE', :isin, 'HISTORICAL_ONLY') returning id
                """)
            .param("isin", isin)
            .query(Long.class)
            .single();
    long archive =
        jdbc.sql(
                """
                insert into nse_bhavcopy_archive (trading_date, file_name, file_sha256, file_bytes,
                    data_rows, first_ingested_at)
                values (:date, :name, :sha, 1, 1, now()) returning id
                """)
            .param("date", LocalDate.of(2001, 1, 2))
            .param("name", "replay-identity-" + isin + ".csv")
            .param("sha", "b".repeat(64))
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into historical_identity_observation
                (archive_id, instrument_id, exchange, isin, series, symbol, row_count)
            values (:archive, :id, 'NSE', :isin, 'EQ', 'RPLHIST', 1)
            """)
        .param("archive", archive)
        .param("id", id)
        .param("isin", isin)
        .update();
    return id;
  }

  private long instrumentCount() {
    return jdbc.sql("select count(*) from instrument").query(Long.class).single();
  }

  @Test
  void existingLiveEquityIsReturnedAndItsMasterRowIsUnchanged() {
    String code = isin("INZZRPLT101");
    liveEquity(code, "EQ");
    long before = instrumentCount();

    long id = identity.existingIdFor(code);

    assertThat(instrumentCount()).isEqualTo(before);
    Map<String, Object> row =
        jdbc.sql(
                "select trading_symbol, identity_scope, last_seen_on from instrument where id = :id")
            .param("id", id)
            .query()
            .singleRow();
    assertThat(row.get("trading_symbol")).isEqualTo("RPLLIVE");
    assertThat(row.get("identity_scope")).isEqualTo("LIVE_MASTER");
    assertThat(row.get("last_seen_on")).isEqualTo(java.sql.Date.valueOf("2026-12-01"));
  }

  @Test
  void historicalIdentityWithEquityObservationIsAccepted() {
    String code = isin("INZZRPLT102");
    long id = historicalWithEquityObservation(code);

    assertThat(identity.existingIdFor(code)).isEqualTo(id);
  }

  @Test
  void historicalIdentityWithoutEquityObservationIsRefused() {
    String code = isin("INZZRPLT103");
    jdbc.sql(
            "insert into instrument (exchange, isin, identity_scope) values ('NSE', :isin, 'HISTORICAL_ONLY')")
        .param("isin", code)
        .update();

    assertThatThrownBy(() -> identity.existingIdFor(code))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no validated NSE equity identity");
  }

  @Test
  void liveNonEquitySeriesIsRefused() {
    String code = isin("INZZRPLT104");
    liveEquity(code, "BE");

    assertThatThrownBy(() -> identity.existingIdFor(code))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no validated NSE equity identity");
  }

  @Test
  void unknownIsinIsRefusedAndWritesNothing() {
    String code = isin("INZZRPLT105");
    long instruments = instrumentCount();
    long providerKeys =
        jdbc.sql("select count(*) from instrument_provider_key").query(Long.class).single();

    assertThatThrownBy(() -> identity.existingIdFor(code))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(instrumentCount()).isEqualTo(instruments);
    assertThat(jdbc.sql("select count(*) from instrument_provider_key").query(Long.class).single())
        .isEqualTo(providerKeys);
  }

  @Test
  void invalidIsinIsRefused() {
    assertThatThrownBy(() -> identity.existingIdFor("INZZRPLT106"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("invalid ISIN");
  }
}
