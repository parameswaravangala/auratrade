package com.auratrade.intelligence;

import com.auratrade.paperbroker.AccountAccess;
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
  private final AccountAccess access;

  RealtimeSubscriptionController(
      RealtimeConnectionRegistry connections, JdbcClient jdbc, AccountAccess access) {
    this.connections = connections;
    this.jdbc = jdbc;
    this.access = access;
  }

  record Interest(Set<Long> instrumentIds) {}

  record AccountInterest(Set<Long> accountIds) {}

  @PutMapping("/api/v1/events/subscriptions/{connectionId}/accounts")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void replaceAccounts(@PathVariable UUID connectionId, @RequestBody AccountInterest interest) {
    long userId = CurrentUser.require().id();
    Set<Long> ids = interest.accountIds();
    if (ids == null || ids.size() > 4 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid account interest");
    }
    ids.forEach(id -> access.require(id, AccountAccess.Action.VIEW));
    try {
      connections.replaceAccounts(connectionId, userId, ids);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown connection");
    }
  }

  @PutMapping("/api/v1/events/subscriptions/{connectionId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void replace(@PathVariable UUID connectionId, @RequestBody Interest interest) {
    long userId = CurrentUser.require().id();
    Set<Long> ids = interest.instrumentIds();
    if (ids == null || ids.size() > 500 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid instrument interest");
    }
    if (!ids.isEmpty()) {
      long known = knownLiveInstruments(ids);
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

  /**
   * Live-master instruments among {@code ids}. Historical-only identities are never subscribable.
   */
  long knownLiveInstruments(Set<Long> ids) {
    return jdbc.sql(
            "select count(*) from instrument_live where id in (:ids) and identity_scope = 'LIVE_MASTER'")
        .param("ids", ids)
        .query(Long.class)
        .single();
  }
}
