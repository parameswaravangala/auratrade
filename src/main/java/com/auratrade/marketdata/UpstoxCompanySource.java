package com.auratrade.marketdata;

import com.auratrade.platform.externalfetch.ExternalFetchGate;
import com.auratrade.platform.time.MarketZones;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Company figures, competitors and option prices from the documented Upstox REST API, read with the
 * read-only Analytics token when somebody opens a share. Nothing is stored; answers are kept in
 * memory for a while. What the provider does not have stays missing.
 */
@Service
public class UpstoxCompanySource {

  /** One dated figure. */
  public record Point(String period, BigDecimal value) {}

  public record Figures(String category, List<Point> points) {}

  /** Company and sector value as the provider writes them, for example {@code 4.87%}. */
  public record Ratio(String name, String company, String sector) {}

  public record Balance(String period, BigDecimal assets, BigDecimal liabilities) {}

  public record Action(String name, String date, BigDecimal amount, String ratio) {}

  /**
   * @param statementType consolidated or standalone, as the provider labels it
   * @param missing the parts that could not be read now; a part that is empty but not listed here
   *     was answered with no data
   */
  public record Company(
      Instant readAt,
      String about,
      String sector,
      BigDecimal marketCapCrore,
      List<Ratio> ratios,
      String statementType,
      List<Figures> income,
      List<Balance> balance,
      List<Figures> cashFlow,
      List<Figures> holdings,
      List<Action> actions,
      List<String> missing) {}

  public record Competitor(String instrumentKey, BigDecimal marketCapCrore) {}

  public record Side(BigDecimal price, BigDecimal openInterest, BigDecimal change, BigDecimal iv) {}

  public record Strike(BigDecimal strike, Side call, Side put) {}

  /** {@code expiry} is null and the lists are empty for a share without options. */
  public record Options(
      Instant readAt,
      List<LocalDate> expiries,
      LocalDate expiry,
      Integer lotSize,
      BigDecimal spot,
      BigDecimal callOpenInterest,
      BigDecimal putOpenInterest,
      List<Strike> strikes) {}

  private record Kept(Instant until, JsonNode data) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration TIMEOUT = Duration.ofSeconds(8);
  private static final Duration SLOW = Duration.ofHours(6);
  private static final Duration FAST = Duration.ofMinutes(1);
  private static final int RESPONSE_LIMIT = 2_000_000;
  private static final int KEPT = 400;

  private final Clock clock;
  private final String token;
  private final String apiBase;
  private final ExternalFetchGate gate;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  private final Map<String, Kept> kept =
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Kept> eldest) {
          return size() > KEPT;
        }
      };
  private Instant notBefore = Instant.EPOCH;

  public UpstoxCompanySource(
      Clock clock,
      @Value("${UPSTOX_ANALYTICS_TOKEN:}") String token,
      @Value("${auratrade.marketdata.upstox.api-base:https://api.upstox.com}") String apiBase,
      ExternalFetchGate gate) {
    this.clock = clock;
    this.token = token;
    this.apiBase = apiBase;
    this.gate = gate;
  }

  public Company company(String isin) {
    List<String> missing = new ArrayList<>();
    JsonNode profile = part(isin, "profile", missing);
    JsonNode income = part(isin, "income-statement", missing);
    return new Company(
        clock.instant(),
        text(profile, "company_profile"),
        text(profile, "sector"),
        // The provider calls it the sector's, but the value is the company's own.
        number(profile.path("sector_market_cap_inr").path("value")),
        ratios(part(isin, "key-ratios", missing)),
        text(income, "type"),
        figures(income.path("income_statement")),
        balance(part(isin, "balance-sheet", missing).path("history")),
        figures(part(isin, "cash-flow", missing).path("cash_flow")),
        figures(part(isin, "share-holdings", missing)),
        actions(part(isin, "corporate-actions", missing)),
        List.copyOf(missing));
  }

  /** The key ratios alone, or an empty list when they cannot be read. */
  public List<Ratio> ratios(String isin) {
    return ratios(part(isin, "key-ratios", new ArrayList<>()));
  }

  public List<Competitor> competitors(String isin) throws IOException {
    List<Competitor> out = new ArrayList<>();
    for (JsonNode row : read("/v2/fundamentals/" + encode(key(isin)) + "/competitors", SLOW)) {
      String key = text(row, "instrument_key");
      if (key != null) {
        out.add(new Competitor(key, number(row.path("sector_market_cap_inr").path("value"))));
      }
    }
    return List.copyOf(out);
  }

  /**
   * Prices of the options of one expiry, the nearest by default.
   *
   * @throws IllegalArgumentException when the share has no such expiry
   */
  public Options options(String isin, LocalDate wanted, int around) throws IOException {
    String key = encode(key(isin));
    LocalDate today = LocalDate.ofInstant(clock.instant(), MarketZones.IST);
    Set<LocalDate> expiries = new TreeSet<>();
    Integer lot = null;
    for (JsonNode row : read("/v2/option/contract?instrument_key=" + key, SLOW)) {
      LocalDate day = LocalDate.parse(row.path("expiry").asString());
      if (!day.isBefore(today)) {
        expiries.add(day);
        lot = lot == null && row.path("lot_size").isNumber() ? row.path("lot_size").asInt() : lot;
      }
    }
    if (wanted != null && !expiries.contains(wanted)) {
      throw new IllegalArgumentException("no options of this share expire on " + wanted);
    }
    if (expiries.isEmpty()) {
      return new Options(clock.instant(), List.of(), null, null, null, null, null, List.of());
    }
    LocalDate expiry = wanted == null ? expiries.iterator().next() : wanted;
    JsonNode chain =
        read("/v2/option/chain?instrument_key=" + key + "&expiry_date=" + expiry, FAST);
    BigDecimal spot = null;
    BigDecimal calls = BigDecimal.ZERO;
    BigDecimal puts = BigDecimal.ZERO;
    List<Strike> strikes = new ArrayList<>();
    for (JsonNode row : chain) {
      BigDecimal strike = number(row.path("strike_price"));
      if (strike == null) {
        continue;
      }
      spot = spot == null ? number(row.path("underlying_spot_price")) : spot;
      Side call = side(row.path("call_options"));
      Side put = side(row.path("put_options"));
      calls = calls.add(call.openInterest() == null ? BigDecimal.ZERO : call.openInterest());
      puts = puts.add(put.openInterest() == null ? BigDecimal.ZERO : put.openInterest());
      strikes.add(new Strike(strike, call, put));
    }
    return new Options(
        clock.instant(),
        List.copyOf(expiries),
        expiry,
        lot,
        spot,
        calls,
        puts,
        nearest(strikes, spot, around));
  }

  /** The {@code count} strikes nearest to the share's price, in order of strike. */
  static List<Strike> nearest(List<Strike> strikes, BigDecimal spot, int count) {
    Comparator<Strike> byStrike = Comparator.comparing(Strike::strike);
    if (spot == null) {
      return strikes.stream().sorted(byStrike).toList();
    }
    return strikes.stream()
        .sorted(
            Comparator.comparing((Strike s) -> s.strike().subtract(spot).abs())
                .thenComparing(byStrike))
        .limit(count)
        .sorted(byStrike)
        .toList();
  }

  private JsonNode part(String isin, String name, List<String> missing) {
    try {
      return read("/v2/fundamentals/" + isin(isin) + "/" + name, SLOW);
    } catch (IOException e) {
      missing.add(name);
      return JSON.createObjectNode();
    }
  }

  private JsonNode read(String path, Duration keep) throws IOException {
    gate.require("Upstox company data");
    Instant now = clock.instant();
    synchronized (kept) {
      Kept old = kept.get(path);
      if (old != null && now.isBefore(old.until())) {
        if (old.data() == null) {
          throw new IOException("Upstox could not be read a moment ago");
        }
        return old.data();
      }
      if (now.isBefore(notBefore)) {
        throw new IOException("Upstox asked us to wait");
      }
    }
    if (token.isBlank()) {
      throw new IOException("UPSTOX_ANALYTICS_TOKEN is not set");
    }
    JsonNode data = null;
    try {
      data = fetch(path);
      return data;
    } finally {
      synchronized (kept) { // a failure is kept for a minute, so a broken part is not hammered
        kept.put(path, new Kept(now.plus(data == null ? FAST : keep), data));
      }
    }
  }

  private JsonNode fetch(String path) throws IOException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(apiBase + path))
            .timeout(TIMEOUT)
            .header("Accept", "application/json")
            .header("User-Agent", "auratrade")
            .header("Authorization", "Bearer " + token)
            .build();
    HttpResponse<byte[]> response;
    try {
      response =
          http.send(
              request,
              HttpResponse.BodyHandlers.limiting(
                  HttpResponse.BodyHandlers.ofByteArray(), RESPONSE_LIMIT));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    }
    if (response.statusCode() == 429) {
      synchronized (kept) {
        notBefore = clock.instant().plus(FAST);
      }
    }
    if (response.statusCode() != 200) {
      throw new IOException("Upstox returned HTTP " + response.statusCode());
    }
    try {
      JsonNode root = JSON.readTree(response.body());
      JsonNode data = root.path("data");
      if (!"success".equals(root.path("status").asString("")) || !data.isContainer()) {
        throw new IOException("Unexpected Upstox answer");
      }
      return data;
    } catch (JacksonException e) {
      throw new IOException("Unexpected Upstox answer", e);
    }
  }

  private static String isin(String isin) {
    if (isin == null || !isin.matches("[A-Z0-9]{12}")) {
      throw new IllegalArgumentException("not an ISIN");
    }
    return isin;
  }

  private static String key(String isin) {
    return "NSE_EQ|" + isin(isin);
  }

  private static String encode(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8);
  }

  private static String text(JsonNode node, String field) {
    JsonNode v = node.path(field);
    return v.isString() && !v.asString().isBlank() ? v.asString().strip() : null;
  }

  private static BigDecimal number(JsonNode node) {
    return node.isNumber() ? node.decimalValue() : null;
  }

  private static <T> List<T> each(JsonNode rows, Function<JsonNode, T> to) {
    List<T> out = new ArrayList<>();
    for (JsonNode row : rows) {
      out.add(to.apply(row));
    }
    return List.copyOf(out);
  }

  private static List<Ratio> ratios(JsonNode rows) {
    return each(
        rows, r -> new Ratio(text(r, "name"), text(r, "company_value"), text(r, "sector_value")));
  }

  private static List<Figures> figures(JsonNode rows) {
    return each(
        rows,
        r ->
            new Figures(
                text(r, "category"),
                each(
                    r.path("history"),
                    h -> new Point(text(h, "period"), number(h.path("value"))))));
  }

  private static List<Balance> balance(JsonNode rows) {
    return each(
        rows,
        r ->
            new Balance(
                text(r, "period"),
                number(r.path("total_asset")),
                number(r.path("total_liability"))));
  }

  private static List<Action> actions(JsonNode rows) {
    return each(
        rows,
        r ->
            new Action(
                text(r, "name"),
                text(r, "expiry_date"),
                number(r.path("amount")),
                text(r, "ratio")));
  }

  private static Side side(JsonNode option) {
    JsonNode m = option.path("market_data");
    BigDecimal now = number(m.path("oi"));
    BigDecimal before = number(m.path("prev_oi"));
    return new Side(
        number(m.path("ltp")),
        now,
        now == null || before == null ? null : now.subtract(before),
        number(option.path("option_greeks").path("iv")));
  }
}
