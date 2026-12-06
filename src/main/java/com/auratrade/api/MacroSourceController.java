package com.auratrade.api;

import com.auratrade.news.MospiCpiSource;
import java.io.IOException;
import java.time.YearMonth;
import java.util.NoSuchElementException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/operations/intelligence/macro")
class MacroSourceController {
  private final MospiCpiSource cpi;

  MacroSourceController(MospiCpiSource cpi) {
    this.cpi = cpi;
  }

  @GetMapping("/india-cpi")
  MospiCpiSource.Observation indiaCpi(
      @RequestParam @DateTimeFormat(pattern = "uuuu-MM") YearMonth period)
      throws IOException, InterruptedException {
    return cpi.read(period);
  }

  @ExceptionHandler(MospiCpiSource.RateLimited.class)
  ResponseEntity<ProblemDetail> rateLimited(MospiCpiSource.RateLimited failure) {
    var response = ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS);
    if (failure.retryAfter() != null) {
      response.header(HttpHeaders.RETRY_AFTER, failure.retryAfter());
    }
    return response.body(
        ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, failure.getMessage()));
  }

  @ExceptionHandler(IOException.class)
  ProblemDetail upstreamFailure() {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "MoSPI CPI is unavailable");
  }

  @ExceptionHandler(NoSuchElementException.class)
  ProblemDetail unavailable(NoSuchElementException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, failure.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail invalid(IllegalArgumentException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
  }
}
