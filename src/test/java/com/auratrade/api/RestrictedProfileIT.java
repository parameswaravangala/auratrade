package com.auratrade.api;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.auratrade.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Restricted profile over HTTP with the real security filters (OM-27, review #11040). It starts the
 * full context with restricted set, then checks the contract: sign-in and role rules, the read-only
 * jobs dashboard, the 409 refusal of Run now, 404 for dev-only endpoints, and 503 for outside
 * fetches. The context closes after the class so it releases its database connections.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = {"spring.datasource.hikari.maximum-pool-size=2"})
@AutoConfigureMockMvc
@ActiveProfiles("restricted")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RestrictedProfileIT extends PostgresIntegrationTest {

  // The local request guard refuses a request without a loopback Host header; MockMvc sends none.
  private static final String LOCAL_HOST = "localhost:8080";

  @Autowired private MockMvc mvc;

  private static MockHttpServletRequestBuilder localGet(String path) {
    return get(path).header("Host", LOCAL_HOST);
  }

  private static MockHttpServletRequestBuilder localPost(String path) {
    return post(path).header("Host", LOCAL_HOST).with(csrf());
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void maintenanceChangesAreAbsentInRestrictedMode() throws Exception {
    mvc.perform(localPost("/api/v1/jobs/maintenance/eod-candles")).andExpect(status().isNotFound());
  }

  @Test
  void dashboardNeedsSignIn() throws Exception {
    mvc.perform(localGet("/api/v1/jobs/dashboard")).andExpect(status().isUnauthorized());
  }

  @Test
  @WithMockUser(roles = "ACCOUNT_USER")
  void accountHoldersCannotReadTheDashboard() throws Exception {
    mvc.perform(localGet("/api/v1/jobs/dashboard")).andExpect(status().isForbidden());
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void ownerReadsTheDashboard() throws Exception {
    mvc.perform(localGet("/api/v1/jobs/dashboard")).andExpect(status().isOk());
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void runNowIsRefusedWithoutStartingAJob() throws Exception {
    mvc.perform(localPost("/api/v1/jobs/eod-candles/run")).andExpect(status().isConflict());
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void devOnlyJobEndpointIsAbsent() throws Exception {
    // Dev-only controllers have no bean under restricted, so the route does not exist.
    mvc.perform(localGet("/dev/jobs/runs")).andExpect(status().isNotFound());
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void exchangeFeedCollectIsRefusedBeforeAnyFetch() throws Exception {
    mvc.perform(localPost("/api/v1/operations/intelligence/exchange-feeds/NSE_ACTIONS/collect"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(content().string(containsString("external fetches are disabled")));
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void manualFeedPollIsRefusedBeforeAnyFetch() throws Exception {
    mvc.perform(localPost("/api/v1/operations/intelligence/feeds/NSE_ACTIONS/poll"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(content().string(containsString("external fetches are disabled")));
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void instrumentNewsIsRefusedBeforeAnyCall() throws Exception {
    mvc.perform(localGet("/api/v1/operations/intelligence/instrument-news"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(content().string(containsString("external fetches are disabled")));
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void macroReadIsRefusedBeforeAnyRequest() throws Exception {
    mvc.perform(
            localGet("/api/v1/operations/intelligence/macro/india-cpi").param("period", "2025-01"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(content().string(containsString("external fetches are disabled")));
  }
}
