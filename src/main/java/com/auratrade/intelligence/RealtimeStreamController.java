package com.auratrade.intelligence;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Opt-in same-origin stream; existing session security protects this route. */
@RestController
@ConditionalOnProperty(name = "auratrade.realtime.enabled", havingValue = "true")
class RealtimeStreamController {
  private final RealtimeConnectionRegistry connections;

  RealtimeStreamController(RealtimeConnectionRegistry connections) {
    this.connections = connections;
  }

  @GetMapping(value = "/api/v1/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter stream() {
    return connections.open();
  }
}
