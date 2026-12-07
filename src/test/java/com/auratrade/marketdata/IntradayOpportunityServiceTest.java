package com.auratrade.marketdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IntradayOpportunityServiceTest {
  private static final Instant NOW = Instant.parse("2026-12-01T04:30:00Z");

  @Test
  void currentSessionUsesTheIndiaDateAndUnscopedClientsKeepHistory() {
    var repository = mock(IntradayOpportunityRepository.class);
    var clock = Clock.fixed(Instant.parse("2026-12-01T20:00:00Z"), ZoneOffset.UTC);
    var service = new IntradayOpportunityService(repository, clock);

    service.list(null, 200, true);
    service.list("confirmed", 10, false);

    verify(repository).findAll(null, 200, LocalDate.of(2026, 12, 2));
    verify(repository).findAll("CONFIRMED", 10, null);
  }

  @Test
  void advancesDiscoveredOpportunityWithExpectedStateAndActorAudit() {
    IntradayOpportunityRepository repository = mock(IntradayOpportunityRepository.class);
    Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    var opportunity = opportunity("QUALIFIED");
    when(repository.transition(7L, "DISCOVERED", "QUALIFIED", "reviewer", "setup valid", NOW))
        .thenReturn(true);
    when(repository.findById(7L)).thenReturn(Optional.of(opportunity));
    IntradayOpportunityService service = new IntradayOpportunityService(repository, clock);

    var result = service.transition(7L, "discovered", "qualified", " reviewer ", "setup valid");

    assertEquals("QUALIFIED", result.state());
    verify(repository).transition(7L, "DISCOVERED", "QUALIFIED", "reviewer", "setup valid", NOW);
  }

  @Test
  void rejectsSkippingQualificationAndDoesNotTouchRepository() {
    IntradayOpportunityRepository repository = mock(IntradayOpportunityRepository.class);
    IntradayOpportunityService service =
        new IntradayOpportunityService(repository, Clock.fixed(NOW, ZoneOffset.UTC));

    assertThrows(
        IllegalArgumentException.class,
        () -> service.transition(7L, "DISCOVERED", "CONFIRMED", "reviewer", "direct confirm"));
    org.mockito.Mockito.verifyNoInteractions(repository);
  }

  @Test
  void rejectsTransitionWhenExpectedStateIsStale() {
    IntradayOpportunityRepository repository = mock(IntradayOpportunityRepository.class);
    when(repository.transition(7L, "DISCOVERED", "QUALIFIED", "reviewer", null, NOW))
        .thenReturn(false);
    IntradayOpportunityService service =
        new IntradayOpportunityService(repository, Clock.fixed(NOW, ZoneOffset.UTC));

    assertThrows(
        IllegalStateException.class,
        () -> service.transition(7L, "DISCOVERED", "QUALIFIED", "reviewer", null));
  }

  @Test
  void requiresActorForEveryLifecycleTransition() {
    IntradayOpportunityRepository repository = mock(IntradayOpportunityRepository.class);
    IntradayOpportunityService service =
        new IntradayOpportunityService(repository, Clock.fixed(NOW, ZoneOffset.UTC));

    assertThrows(
        IllegalArgumentException.class,
        () -> service.transition(7L, "DISCOVERED", "QUALIFIED", " ", "missing actor"));
  }

  private static IntradayOpportunityRepository.Opportunity opportunity(String state) {
    return new IntradayOpportunityRepository.Opportunity(
        7L,
        42L,
        "ABC",
        "Example Ltd",
        IntradaySignal.Type.OPENING_RANGE_BREAKOUT,
        NOW,
        LocalDate.of(2026, 12, 1),
        BigDecimal.valueOf(101),
        BigDecimal.valueOf(100),
        BigDecimal.valueOf(100),
        BigDecimal.valueOf(2),
        80,
        "breakout",
        state,
        1L,
        NOW,
        NOW);
  }
}
