package com.auratrade.api;

import com.auratrade.news.UpstoxNewsSource;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/operations/intelligence/instrument-news")
class InstrumentNewsController {
  private final UpstoxNewsSource source;

  InstrumentNewsController(UpstoxNewsSource source) {
    this.source = source;
  }

  @GetMapping
  UpstoxNewsSource.Snapshot latest() throws IOException, InterruptedException {
    return source.latest();
  }

  @ExceptionHandler(IOException.class)
  ProblemDetail unavailable() {
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.BAD_GATEWAY, "Upstox instrument news is unavailable");
  }
}
