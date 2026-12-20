package com.auratrade.api;

import com.auratrade.news.FeedMonitoring;
import com.auratrade.news.FeedMonitoring.Feed;
import com.auratrade.news.OfficialRssAdapter.Publisher;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/operations/intelligence/feeds")
class FeedMonitoringController {
  record FeedSettings(boolean enabled, int intervalMinutes) {}

  private final FeedMonitoring feeds;

  FeedMonitoringController(FeedMonitoring feeds) {
    this.feeds = feeds;
  }

  @GetMapping
  List<Feed> inventory() {
    return feeds.inventory();
  }

  @PostMapping("/{feed}/settings")
  Feed configure(
      @PathVariable Publisher feed, @RequestBody FeedSettings settings, Principal actor) {
    return feeds.configure(feed, settings.enabled(), settings.intervalMinutes(), actor.getName());
  }

  @PostMapping("/{feed}/poll")
  Feed poll(@PathVariable String feed, Principal actor) {
    if (FeedMonitoring.isGlobal(feed)) return feeds.runSource(feed, actor.getName());
    return feeds.runNow(Publisher.valueOf(feed), actor.getName());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail invalid(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail unavailable(IllegalStateException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
  }
}
