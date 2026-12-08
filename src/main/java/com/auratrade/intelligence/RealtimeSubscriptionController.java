package com.auratrade.intelligence;

import com.auratrade.platform.security.CurrentUser;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Replace UI interest for an existing authenticated stream; no upstream feed changes. */
@RestController
@ConditionalOnProperty(name = "auratrade.realtime.enabled", havingValue = "true")
class RealtimeSubscriptionController {
  private final RealtimeConnectionRegistry connections;
  private final JdbcClient jdbc;

  RealtimeSubscriptionController(RealtimeConnectionRegistry connections, JdbcClient jdbc) {
    this.connections = connections;
    this.jdbc = jdbc;
  }

  record Interest(Set<Long> instrumentIds) {}

  @PutMapping("/api/v1/events/subscriptions/{connectionId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void replace(@PathVariable UUID connectionId, @RequestBody Interest interest) {
    long userId = CurrentUser.require().id();
    Set<Long> ids = interest.instrumentIds();
    if (ids == null || ids.size() > 500 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid instrument interest");
    }
    if (!ids.isEmpty()) {
      long known =
          jdbc.sql("select count(*) from instrument where id in (:ids)")
              .param("ids", ids)
              .query(Long.class)
              .single();
      if (known != ids.size()) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown instrument");
      }
    }
    try {
      connections.replace(connectionId, userId, ids);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown connection");
    }
  }
}
