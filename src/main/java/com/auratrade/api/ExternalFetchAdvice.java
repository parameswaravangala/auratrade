package com.auratrade.api;

import com.auratrade.platform.externalfetch.ExternalFetchGate.ExternalFetchDisabled;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** A refused outside fetch (restricted mode) answers 503 with nothing fetched or written. */
@RestControllerAdvice
class ExternalFetchAdvice {

  @ExceptionHandler(ExternalFetchDisabled.class)
  ProblemDetail disabled(ExternalFetchDisabled e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
  }
}
