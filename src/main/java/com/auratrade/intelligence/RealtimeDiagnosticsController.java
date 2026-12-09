package com.auratrade.intelligence;

import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.CurrentUser;
import com.auratrade.platform.security.Role;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Aggregate operational metrics only; no account, instrument or session identifiers. */
@RestController
@ConditionalOnProperty(
    name = {"auratrade.realtime.enabled", "auratrade.realtime.broadcast-enabled"},
    havingValue = "true")
class RealtimeDiagnosticsController {
  private final RealtimeBroadcastRuntime runtime;
  private final JdbcClient jdbc;
  private final AppUserRepository users;

  RealtimeDiagnosticsController(
      RealtimeBroadcastRuntime runtime, JdbcClient jdbc, AppUserRepository users) {
    this.runtime = runtime;
    this.jdbc = jdbc;
    this.users = users;
  }

  record Diagnostics(
      int connections, RealtimeDeliveryPool.Metrics delivery, long pendingRecommendationEvents) {}

  @GetMapping("/api/v1/events/diagnostics")
  Diagnostics diagnostics() {
    var actor = CurrentUser.require();
    if (actor.role() != Role.OWNER
        || users
            .find(actor.id())
            .filter(u -> u.active() && !u.mustChangePassword() && u.role() == Role.OWNER)
            .isEmpty()) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
    long pending =
        jdbc.sql("select count(*) from recommendation_outbox where delivered_at is null")
            .query(Long.class)
            .single();
    return new Diagnostics(runtime.connectionCount(), runtime.metrics(), pending);
  }
}
