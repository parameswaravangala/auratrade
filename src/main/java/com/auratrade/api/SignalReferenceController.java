package com.auratrade.api;

import com.auratrade.paperbroker.SignalReference;
import java.time.LocalDate;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only signal reference for a completed session (OM-27 Friday references). Writes nothing; the
 * service behind it has no access to the paper repository.
 */
@RestController
@RequestMapping("/api/v1/paper")
class SignalReferenceController {

  private final SignalReference reference;

  SignalReferenceController(SignalReference reference) {
    this.reference = reference;
  }

  @GetMapping("/signal-reference")
  SignalReference.Reference signalReference(
      @RequestParam String screen, @RequestParam LocalDate signal) {
    try {
      return reference.of(screen, signal);
    } catch (IllegalArgumentException e) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
    } catch (IllegalStateException e) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
    }
  }
}
