package com.auratrade.marketdata;

import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.CurrentUser;
import com.auratrade.platform.security.Role;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Owner-only controls for synthetic playback preview. No trading or durable market writes. */
@RestController
@Profile("simulation")
@RequestMapping("/api/v1/operations/simulation")
class SimulationController {
  private final SimulationRuntime runtime;
  private final AppUserRepository users;
  private final SimulationHistoricalImport historicalImport;
  private final SimulationMasterData master;
  private final TradingCalendar calendar;
  private final java.time.Clock clock;

  SimulationController(
      SimulationRuntime runtime,
      AppUserRepository users,
      SimulationHistoricalImport historicalImport,
      SimulationMasterData master,
      TradingCalendar calendar,
      java.time.Clock clock) {
    this.runtime = runtime;
    this.users = users;
    this.historicalImport = historicalImport;
    this.master = master;
    this.calendar = calendar;
    this.clock = clock;
  }

  record Start(
      long instrumentId, double baseline, SimulationTickSource.Scenario scenario, int speed) {}

  @GetMapping
  SimulationRuntime.Status status() {
    authorize();
    return runtime.status();
  }

  @PostMapping("/start")
  SimulationRuntime.Status start(@RequestBody Start request) {
    authorize();
    if (request.scenario() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Scenario required");
    }
    try {
      return runtime.start(
          request.instrumentId(), request.baseline(), request.scenario(), request.speed());
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    } catch (IllegalStateException failure) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, failure.getMessage());
    }
  }

  record Replay(long instrumentId, java.time.LocalDate date, String source, int speed) {}

  record HistoricalImport(String symbol, java.time.LocalDate date) {}

  @PostMapping("/universe")
  SimulationMasterData.HistoricalUniverse universe(@RequestBody UniverseRequest request) {
    authorize();
    var date = request.date();
    if (date == null
        || !date.isBefore(
            java.time.LocalDate.now(clock.withZone(com.auratrade.platform.time.MarketZones.IST)))
        || !calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Historical regular session required");
    }
    try {
      return master.universe(date);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
  }

  record UniverseRequest(java.time.LocalDate date) {}

  @PostMapping("/availability")
  SimulationMasterData.Selection availableHistory(@RequestBody HistoricalImport request) {
    authorize();
    try {
      return historicalImport.load(request.symbol(), request.date());
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
  }

  @PostMapping("/replay")
  SimulationRuntime.Status replay(@RequestBody Replay request) {
    authorize();
    try {
      return runtime.startReplay(
          request.instrumentId(), request.date(), request.source(), request.speed());
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    } catch (IllegalStateException failure) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, failure.getMessage());
    }
  }

  record FullMarketRequest(java.time.LocalDate date, int speed) {}

  @PostMapping("/full-market")
  SimulationRuntime.Status fullMarket(@RequestBody FullMarketRequest request) {
    authorize();
    try {
      return runtime.startFullMarket(request.date(), request.speed());
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    } catch (IllegalStateException failure) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, failure.getMessage());
    }
  }

  @PostMapping("/pause")
  SimulationRuntime.Status pause() {
    authorize();
    return runtime.pause();
  }

  @PostMapping("/resume")
  SimulationRuntime.Status resume() {
    authorize();
    return runtime.resume();
  }

  @PostMapping("/stop")
  SimulationRuntime.Status stop() {
    authorize();
    return runtime.stop();
  }

  private void authorize() {
    var actor = CurrentUser.require();
    if (actor.role() != Role.OWNER
        || users
            .find(actor.id())
            .filter(u -> u.active() && !u.mustChangePassword() && u.role() == Role.OWNER)
            .isEmpty()) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
  }
}
