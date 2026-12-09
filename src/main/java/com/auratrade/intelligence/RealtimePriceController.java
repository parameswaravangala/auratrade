package com.auratrade.intelligence;

import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.platform.security.CurrentUser;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Informational price snapshot limited to an authenticated stream's registered instruments. */
@RestController
@ConditionalOnProperty(name = "auratrade.realtime.enabled", havingValue = "true")
class RealtimePriceController {
  private final RealtimeConnectionRegistry connections;
  private final RealtimeDisplayPrices prices;

  RealtimePriceController(
      RealtimeConnectionRegistry connections,
      LiveQuoteCache cache,
      JdbcClient jdbc,
      Clock clock,
      @Value("${auratrade.realtime.price-source:upstox}") String source) {
    this.connections = connections;
    this.prices =
        new RealtimeDisplayPrices(
            new RealtimeQuoteSnapshot(cache, clock),
            new RealtimeHistoricalPrices(jdbc),
            clock,
            source);
  }

  @GetMapping("/api/v1/events/subscriptions/{connectionId}/quotes")
  List<RealtimeDisplayPrices.Price> quotes(@PathVariable UUID connectionId) {
    long userId = CurrentUser.require().id();
    Set<Long> instruments;
    try {
      instruments = connections.instruments(connectionId, userId);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown connection");
    }
    return prices.read(instruments);
  }
}
