package com.auratrade.api;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleIngestionService;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.UpstoxCompanySource;
import com.auratrade.selection.StockOverviewService;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Everything the stock page shows about one share, for every NSE share and not only for index
 * members. Read-only. What Omega says about a share is under {@code /owner/}, like the rest of
 * Omega.
 */
@RestController
class StockController {

  private static final String STOCK = "/api/v1/market/stocks/{symbol}";
  private static final int STRIKES = 15;
  private static final int PEERS = 10;

  record Peer(
      String symbol,
      String name,
      boolean self,
      BigDecimal marketCapCrore,
      LocalDate asOf,
      BigDecimal close,
      BigDecimal day,
      BigDecimal days20,
      BigDecimal days60,
      Map<String, String> ratios) {}

  private final StockOverviewService overviews;
  private final CandleIngestionService candles;
  private final StockResearchReader research;
  private final UpstoxCompanySource upstox;

  StockController(
      StockOverviewService overviews,
      CandleIngestionService candles,
      StockResearchReader research,
      UpstoxCompanySource upstox) {
    this.overviews = overviews;
    this.candles = candles;
    this.research = research;
    this.upstox = upstox;
  }

  @GetMapping(STOCK + "/overview")
  StockOverviewDevController.View overview(@PathVariable String symbol) {
    return overviews
        .overview(symbol, Optional.empty())
        .map(StockOverviewDevController::view)
        .orElseThrow(() ->
            new ResponseStatusException(
                HttpStatus.NOT_FOUND, "no active share with stored prices for " + symbol));
  }

  @GetMapping(STOCK + "/candles")
  List<Candle> candles(
      @PathVariable String symbol, @RequestParam LocalDate from, @RequestParam LocalDate to) {
    return candles.stored(share(symbol).symbol(), Interval.DAY, from, to);
  }

  @GetMapping(STOCK + "/filings")
  List<StockResearchReader.Filing> filings(@PathVariable String symbol) {
    return research.filings(share(symbol).id(), 60);
  }

  @GetMapping(STOCK + "/ranks")
  List<StockResearchReader.Rank> ranks(@PathVariable String symbol) {
    return research.ranks(share(symbol).id(), 20);
  }

  @GetMapping(STOCK + "/company")
  UpstoxCompanySource.Company company(@PathVariable String symbol) {
    return upstox.company(share(symbol).isin());
  }

  @GetMapping(STOCK + "/options")
  UpstoxCompanySource.Options options(
      @PathVariable String symbol, @RequestParam Optional<LocalDate> expiry) throws IOException {
    return upstox.options(share(symbol).isin(), expiry.orElse(null), STRIKES);
  }

  /** The share itself first, then the provider's competitors that trade on NSE. */
  @GetMapping(STOCK + "/peers")
  List<Peer> peers(@PathVariable String symbol) throws IOException {
    StockResearchReader.Share self = share(symbol);
    Map<String, BigDecimal> caps = new LinkedHashMap<>();
    caps.put(self.isin(), upstox.company(self.isin()).marketCapCrore());
    for (UpstoxCompanySource.Competitor c : upstox.competitors(self.isin())) {
      if (c.instrumentKey().matches("NSE_EQ\\|[A-Z0-9]{12}") && caps.size() <= PEERS) {
        caps.putIfAbsent(c.instrumentKey().substring(7), c.marketCapCrore());
      }
    }
    Map<String, StockResearchReader.Share> shares =
        research.byIsin(caps.keySet()).stream()
            .collect(Collectors.toMap(StockResearchReader.Share::isin, s -> s));
    shares.put(self.isin(), self);
    Map<Long, StockResearchReader.Moves> moves =
        research
            .moves(
                shares.values().stream().map(StockResearchReader.Share::id).toList(),
                candles.source())
            .stream()
            .collect(Collectors.toMap(StockResearchReader.Moves::instrumentId, m -> m));
    List<Peer> out = new ArrayList<>();
    caps.forEach((isin, cap) -> {
      StockResearchReader.Share s = shares.get(isin);
      if (s != null) {
        StockResearchReader.Moves m = moves.get(s.id());
        Map<String, String> ratios = new LinkedHashMap<>();
        upstox.ratios(isin).stream()
            .filter(r -> r.name() != null && r.company() != null)
            .forEach(r -> ratios.put(r.name(), r.company()));
        out.add(
            new Peer(
                s.symbol(),
                s.name(),
                isin.equals(self.isin()),
                cap,
                m == null ? null : m.asOf(),
                m == null ? null : m.close(),
                m == null ? null : m.day(),
                m == null ? null : m.days20(),
                m == null ? null : m.days60(),
                ratios));
      }
    });
    return out;
  }

  @GetMapping("/api/v1/owner/stocks/{symbol}/omega")
  StockResearchReader.OmegaView omega(@PathVariable String symbol) {
    return research.omega(share(symbol).symbol(), 40);
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail unavailable(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  @ExceptionHandler(IOException.class)
  ProblemDetail provider(IOException e) {
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.BAD_GATEWAY, "Upstox did not answer: " + e.getMessage());
  }

  private StockResearchReader.Share share(String symbol) {
    return research
        .share(symbol.strip().toUpperCase(Locale.ROOT))
        .orElseThrow(() ->
            new ResponseStatusException(HttpStatus.NOT_FOUND, "no NSE share called " + symbol));
  }
}
