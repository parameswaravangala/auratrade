package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists research candidates and enforces audited lifecycle transitions; never creates orders.
 */
@Service
public class IntradayOpportunityService {
  private static final Map<String, Set<String>> TRANSITIONS =
      Map.of(
          "DISCOVERED", Set.of("QUALIFIED", "INVALIDATED", "EXPIRED"),
          "QUALIFIED", Set.of("CONFIRMED", "INVALIDATED", "EXPIRED"),
          "CONFIRMED", Set.of("INVALIDATED", "EXPIRED"),
          "INVALIDATED", Set.of(),
          "EXPIRED", Set.of());

  private final IntradayOpportunityRepository repository;
  private final Clock clock;

  public IntradayOpportunityService(IntradayOpportunityRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  @Async("intradayOpportunityExecutor")
  @EventListener
  public void onSignal(IntradaySignal signal) {
    LocalDate session = signal.candleTime().atZone(MarketZones.IST).toLocalDate();
    repository.save(signal, session, clock.instant());
  }

  public List<IntradayOpportunityRepository.TransitionAudit> transitions(long id) {
    if (repository.findById(id).isEmpty()) {
      throw new IllegalArgumentException("no opportunity " + id);
    }
    return repository.transitions(id);
  }

  public List<IntradayOpportunityRepository.Opportunity> list(
      String state, int limit, boolean currentSession) {
    if (limit < 1 || limit > 500) {
      throw new IllegalArgumentException("limit must be between 1 and 500");
    }
    String normalized = normalizeState(state);
    if (normalized != null && !TRANSITIONS.containsKey(normalized)) {
      throw new IllegalArgumentException("unknown opportunity state " + normalized);
    }
    LocalDate session = currentSession ? LocalDate.now(clock.withZone(MarketZones.IST)) : null;
    return repository.findAll(normalized, limit, session);
  }

  @Transactional
  public IntradayOpportunityRepository.Opportunity transition(
      long id, String expectedState, String targetState, String actor, String note) {
    String expected = normalizeState(expectedState);
    String target = normalizeState(targetState);
    if (expected == null || target == null) {
      throw new IllegalArgumentException("expectedState and targetState are required");
    }
    if (actor == null || actor.isBlank()) {
      throw new IllegalArgumentException("actor is required");
    }
    if (!TRANSITIONS.getOrDefault(expected, Set.of()).contains(target)) {
      throw new IllegalArgumentException(
          "transition " + expected + " -> " + target + " is not allowed");
    }
    Instant at = clock.instant();
    if (!repository.transition(id, expected, target, actor.trim(), note, at)) {
      throw new IllegalStateException(
          "opportunity not found or state changed; refresh before retrying");
    }
    return repository
        .findById(id)
        .orElseThrow(() -> new IllegalStateException("opportunity disappeared after transition"));
  }

  private static String normalizeState(String state) {
    return state == null || state.isBlank() ? null : state.trim().toUpperCase(Locale.ROOT);
  }
}
