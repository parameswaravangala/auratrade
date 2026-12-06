package com.auratrade.api;

import com.auratrade.news.IntelligencePublication;
import com.auratrade.news.IntelligencePublication.Mode;
import com.auratrade.news.IntelligencePublication.Preview;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/operations/intelligence/publication")
class IntelligencePublicationController {
  record PublicationMode(Mode mode) {}

  private final IntelligencePublication publication;

  IntelligencePublicationController(IntelligencePublication publication) {
    this.publication = publication;
  }

  @GetMapping
  PublicationMode mode() {
    return new PublicationMode(publication.mode());
  }

  @PostMapping
  PublicationMode mode(@RequestBody PublicationMode request, Principal actor) {
    if (request.mode() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode is required");
    }
    return new PublicationMode(publication.setMode(request.mode(), actor.getName()));
  }

  @GetMapping("/previews")
  List<Preview> previews() {
    return publication.previews();
  }
}
