package com.auratrade.api;

import com.auratrade.news.MarketIntelligenceIngestionService.IngestResult;
import com.auratrade.news.OfficialRssAdapter.Publisher;
import com.auratrade.news.OfficialRssCollector;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/operations/intelligence/exchange-feeds")
class ExchangeRssController {
  private final OfficialRssCollector collector;

  ExchangeRssController(OfficialRssCollector collector) {
    this.collector = collector;
  }

  @PostMapping("/{feed}/collect")
  List<IngestResult> collect(@PathVariable Publisher feed) throws IOException {
    if (feed == Publisher.RBI || feed == Publisher.SEBI || feed == Publisher.PIB) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select an exchange RSS feed");
    }
    return collector.collect(feed);
  }

  @ExceptionHandler({IOException.class, IllegalArgumentException.class})
  ProblemDetail upstreamFailure() {
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.BAD_GATEWAY, "Exchange RSS was unavailable or invalid");
  }
}
