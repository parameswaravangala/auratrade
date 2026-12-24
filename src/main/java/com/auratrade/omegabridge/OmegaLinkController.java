package com.auratrade.omegabridge;

import com.auratrade.omegabridge.OmegaEnvelope.Refused;
import com.auratrade.platform.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Omega link over HTTP. {@code /omega-link/exchange} is for the Omega process: one signed
 * envelope in, one signed envelope out. Everything under {@code /owner/} is for the owner.
 */
@RestController
class OmegaLinkController {

  private static final Logger log = LoggerFactory.getLogger(OmegaLinkController.class);
  private static final String OWNER = "/api/v1/owner/omega-link";

  private final OmegaLinkService link;

  private final TrackB trackB;

  private final LiveNews liveNews;

  OmegaLinkController(OmegaLinkService link, TrackB trackB, LiveNews liveNews) {
    this.link = link;
    this.trackB = trackB;
    this.liveNews = liveNews;
  }

  @PostMapping("/api/v1/omega-link/exchange")
  ResponseEntity<byte[]> exchange(HttpServletRequest request) throws IOException {
    if (!link.enabled()) {
      return ResponseEntity.notFound().build();
    }
    byte[] body = request.getInputStream().readNBytes(OmegaEnvelope.MAX_BYTES + 1);
    try {
      return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(link.exchange(body));
    } catch (Refused e) {
      log.warn("Omega link request refused: {}", e.code());
      return ResponseEntity.status(401).build(); // the reason is for our log, not for the caller
    }
  }

  @GetMapping(OWNER + "/status")
  OmegaLinkService.Status status() {
    return link.status();
  }

  @GetMapping(OWNER + "/recommendations")
  List<OmegaLinkService.RecommendationView> recommendations(
      @RequestParam(defaultValue = "50") int limit) {
    return link.recommendations(Math.clamp(limit, 1, 200));
  }

  @GetMapping(OWNER + "/track-b")
  Map<String, Object> trackB() {
    Map<String, Object> out = new java.util.HashMap<>();
    out.put("activation", trackB.activation().orElse(null));
    out.put("forecasts", trackB.forecasts(30));
    out.put("newsPicks", trackB.newsPicks(30));
    out.put("liveList", trackB.liveList().orElse(null));
    out.put("reviews", trackB.selfReviews(60));
    out.put("news", trackB.latestNews().orElse(null));
    return out;
  }

  /** The last day's news in one feed, newest first. */
  @GetMapping(OWNER + "/live-news")
  LiveNews.View liveNews() {
    return liveNews.view();
  }

  record Shown(List<String> ids) {}

  /** The stories now on the owner's screen; the first time of each is kept. */
  @PostMapping(OWNER + "/live-news/shown")
  Map<String, Integer> newsShown(@org.springframework.web.bind.annotation.RequestBody Shown shown) {
    return Map.of("added", liveNews.shown(shown.ids()));
  }

  record Activate(long accountId, boolean active, String note) {}

  /** The owner's switch for the one paper account that may receive Track B proposals. */
  @PostMapping(OWNER + "/track-b")
  TrackB.Activation activate(@org.springframework.web.bind.annotation.RequestBody Activate r) {
    return trackB.set(r.accountId(), r.active(), r.note(), CurrentUser.username());
  }

  @org.springframework.web.bind.annotation.ExceptionHandler(IllegalStateException.class)
  org.springframework.http.ProblemDetail conflict(IllegalStateException e) {
    return org.springframework.http.ProblemDetail.forStatusAndDetail(
        org.springframework.http.HttpStatus.CONFLICT, e.getMessage());
  }

  @org.springframework.web.bind.annotation.ExceptionHandler(IllegalArgumentException.class)
  org.springframework.http.ProblemDetail badRequest(IllegalArgumentException e) {
    return org.springframework.http.ProblemDetail.forStatusAndDetail(
        org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
  }

  /** Every message about one recommendation, both ways, in order. */
  @GetMapping(OWNER + "/trace/{correlationId}")
  List<OmegaLinkService.TraceRow> trace(@PathVariable String correlationId) {
    return link.trace(correlationId);
  }

  @GetMapping(OWNER + "/dead-letters")
  List<OmegaLinkService.TraceRow> deadLetters() {
    return link.deadLetters();
  }

  @PostMapping(OWNER + "/dead-letters/{direction}/{seq}/replay")
  ResponseEntity<Map<String, String>> replay(
      @PathVariable String direction, @PathVariable long seq) {
    try {
      return ResponseEntity.ok(
          Map.of("result", link.replayDead(direction, seq, CurrentUser.username())));
    } catch (Refused e) {
      return ResponseEntity.status(409).body(Map.of("error", e.code()));
    }
  }
}
