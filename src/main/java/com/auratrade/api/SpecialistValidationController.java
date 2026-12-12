package com.auratrade.api;

import com.auratrade.news.SpecialistValidationControl;
import com.auratrade.news.SpecialistValidationDispatch;
import java.security.Principal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/operations/intelligence/specialist-validation")
class SpecialistValidationController {
  record Request(Boolean enabled) {}

  record Status(
      SpecialistValidationControl.Setting setting,
      boolean available,
      SpecialistValidationDispatch.Workload workload) {}

  private final SpecialistValidationControl control;
  private final SpecialistValidationDispatch dispatch;

  SpecialistValidationController(
      SpecialistValidationControl control, SpecialistValidationDispatch dispatch) {
    this.control = control;
    this.dispatch = dispatch;
  }

  @GetMapping
  Status status() {
    return status(control.setting());
  }

  @PostMapping
  Status set(@RequestBody Request request, Principal actor) {
    if (request.enabled() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "enabled is required");
    }
    if (request.enabled() && !dispatch.available()) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT,
          "Automatic validation is unavailable without qualified sources and configured handlers");
    }
    return status(control.setEnabled(request.enabled(), actor.getName()));
  }

  private Status status(SpecialistValidationControl.Setting setting) {
    return new Status(setting, dispatch.available(), dispatch.workload());
  }
}
