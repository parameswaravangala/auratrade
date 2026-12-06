package com.auratrade.api;

import com.auratrade.news.FeedMonitoring;
import com.auratrade.news.FeedMonitoring.Feed;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/operations/intelligence/feeds")
class FeedMonitoringController {
  private final FeedMonitoring feeds;

  FeedMonitoringController(FeedMonitoring feeds) {
    this.feeds = feeds;
  }

  @GetMapping
  List<Feed> inventory() {
    return feeds.inventory();
  }
}
