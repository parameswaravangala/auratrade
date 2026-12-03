package com.auratrade.api;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.auratrade.platform.lifecycle.StrategyLifecycleService;
import com.auratrade.platform.lifecycle.StrategyLifecycleService.Lifecycle;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.SignedInAs;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class StrategyLifecycleDevControllerMvcTest {
  private StrategyLifecycleService service;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    service = mock(StrategyLifecycleService.class);
    mvc = MockMvcBuilders.standaloneSetup(new StrategyLifecycleDevController(service)).build();
    // The actor is the signed-in user; a name in the request body is ignored (ADR 0079).
    SignedInAs.user("reviewer", Role.OWNER);
  }

  @AfterEach
  void signOut() {
    SignedInAs.clear();
  }

  @Test
  void listsPersistedStrategyLifecycle() throws Exception {
    UUID id = UUID.randomUUID();
    UUID job = UUID.randomUUID();
    when(service.list("momentum-breakout"))
        .thenReturn(
            List.of(
                new Lifecycle(
                    id,
                    "momentum-breakout",
                    "momentum-breakout@1.1.0",
                    job,
                    "APPROVED",
                    "reviewer",
                    "validated OOS evidence reviewed",
                    Instant.parse("2026-11-30T10:00:00Z"),
                    null,
                    null,
                    null,
                    Instant.parse("2026-11-30T10:00:00Z"),
                    "a".repeat(64),
                    null)));

    mvc.perform(get("/dev/strategies/momentum-breakout/lifecycle"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].status").value("APPROVED"))
        .andExpect(jsonPath("$[0].strategyRef").value("momentum-breakout@1.1.0"));
  }

  @Test
  void approvesOnlyThroughExplicitHumanDecisionRequest() throws Exception {
    UUID job = UUID.randomUUID();
    UUID lifecycle = UUID.randomUUID();
    when(service.approve(eq("momentum-breakout"), eq(job), eq("reviewer"), eq("evidence reviewed")))
        .thenReturn(
            new Lifecycle(
                lifecycle,
                "momentum-breakout",
                "momentum-breakout@1.1.0",
                job,
                "APPROVED",
                "reviewer",
                "evidence reviewed",
                Instant.parse("2026-11-30T10:00:00Z"),
                null,
                null,
                null,
                Instant.parse("2026-11-30T10:00:00Z"),
                "a".repeat(64),
                null));

    mvc.perform(
            post("/dev/strategies/momentum-breakout/approve")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"validationJobId":"%s","approvedBy":"someone-else","note":"evidence reviewed"}
                    """
                        .formatted(job)))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("APPROVED"));
    verify(service).approve("momentum-breakout", job, "reviewer", "evidence reviewed");
  }

  @Test
  void registersOnlyAnApprovedLifecycleForPaperTrading() throws Exception {
    UUID lifecycle = UUID.randomUUID();
    UUID job = UUID.randomUUID();
    when(service.deploy(eq(lifecycle), eq(7L), eq("reviewer"), eq("paper monitoring approved")))
        .thenReturn(
            new Lifecycle(
                lifecycle,
                "momentum-breakout",
                "momentum-breakout@1.1.0",
                job,
                "PAPER_TRADING",
                "reviewer",
                "approved",
                Instant.parse("2026-11-30T10:00:00Z"),
                "reviewer",
                "paper monitoring approved",
                Instant.parse("2026-11-30T11:00:00Z"),
                Instant.parse("2026-11-30T11:00:00Z"),
                "a".repeat(64),
                7L));

    mvc.perform(
            post("/dev/strategies/lifecycle/" + lifecycle + "/paper-deploy")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"paperAccountId":7,"deployedBy":"someone-else","note":"paper monitoring approved"}
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PAPER_TRADING"));
    verify(service).deploy(lifecycle, 7L, "reviewer", "paper monitoring approved");
  }
}
