package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/** A UI connection cannot subscribe to a HISTORICAL_ONLY identity (OM-27 review of PR #242). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class RealtimeSubscriptionScopeIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;

  @Test
  void aHistoricalIdentityCannotBeSubscribedByAUiConnection() {
    jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', 'INE00SUB9991', 'HISTORICAL_ONLY')
            """)
        .update();
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', 'SYNSUBLIVE', 'EQ', 'EQ', 'SYNTHETIC', 'INE00SUB9992', 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .update();
    long historicalId =
        jdbc.sql("select id from instrument where isin = 'INE00SUB9991'")
            .query(Long.class)
            .single();
    long liveId =
        jdbc.sql("select id from instrument where isin = 'INE00SUB9992'")
            .query(Long.class)
            .single();
    RealtimeSubscriptionController controller =
        new RealtimeSubscriptionController(null, jdbc, null);

    assertThat(controller.knownLiveInstruments(Set.of(historicalId))).isZero();
    assertThat(controller.knownLiveInstruments(Set.of(liveId))).isEqualTo(1L);
  }
}
