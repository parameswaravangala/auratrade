package com.auratrade.intelligence;

import java.io.IOException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Opt-in same-origin transport probe; existing session security protects this route. */
@RestController
@ConditionalOnProperty(name = "auratrade.realtime.enabled", havingValue = "true")
class RealtimeStreamController {
  @GetMapping(value = "/api/v1/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter stream() {
    var emitter = new SseEmitter(15000L);
    try {
      emitter.send(
          SseEmitter.event().name("snapshot.required").data("{}", MediaType.APPLICATION_JSON));
      emitter.complete();
    } catch (IOException failure) {
      emitter.completeWithError(failure);
    }
    return emitter;
  }
}
