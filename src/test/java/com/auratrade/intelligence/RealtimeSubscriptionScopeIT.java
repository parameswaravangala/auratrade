package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.SignedInUser;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;

/**
 * A UI connection cannot subscribe to a HISTORICAL_ONLY identity (OM-27). Exercised through the
 * real PUT endpoint with mixed IDs; the registry is a mock so only the endpoint's decision is
 * observed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class RealtimeSubscriptionScopeIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;

  private RealtimeConnectionRegistry registry;
  private MockMvc mvc;
  private final UUID connection = UUID.randomUUID();
  private long historicalId;
  private long liveId;

  @BeforeEach
  void setUp() {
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
    historicalId =
        jdbc.sql("select id from instrument where isin = 'INE00SUB9991'")
            .query(Long.class)
            .single();
    liveId =
        jdbc.sql("select id from instrument where isin = 'INE00SUB9992'")
            .query(Long.class)
            .single();
    registry = mock(RealtimeConnectionRegistry.class);
    mvc =
        MockMvcBuilders.standaloneSetup(new RealtimeSubscriptionController(registry, jdbc, null))
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                SignedInUser.of(7L, "tester", Role.OWNER), null, AuthorityUtils.NO_AUTHORITIES));
  }

  @AfterEach
  void clearUser() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void aHistoricalIdentityCannotBeSubscribedByAUiConnection() {
    RealtimeSubscriptionController controller =
        new RealtimeSubscriptionController(registry, jdbc, null);

    assertThat(controller.knownLiveInstruments(Set.of(historicalId))).isZero();
    assertThat(controller.knownLiveInstruments(Set.of(liveId))).isEqualTo(1L);
  }

  @Test
  void theEndpointRefusesAMixedRequestAndRegistersNothing() throws Exception {
    mvc.perform(
            put("/api/v1/events/subscriptions/{id}", connection)
                .contentType("application/json")
                .content("{\"instrumentIds\":[" + liveId + "," + historicalId + "]}"))
        .andExpect(status().isBadRequest());

    verify(registry, never()).replace(any(), anyLong(), anySet());
  }

  @Test
  void theEndpointRegistersALiveOnlyRequest() throws Exception {
    mvc.perform(
            put("/api/v1/events/subscriptions/{id}", connection)
                .contentType("application/json")
                .content("{\"instrumentIds\":[" + liveId + "]}"))
        .andExpect(status().isNoContent());

    verify(registry).replace(eq(connection), eq(7L), eq(Set.of(liveId)));
  }
}
