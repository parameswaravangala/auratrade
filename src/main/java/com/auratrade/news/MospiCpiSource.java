package com.auratrade.news;

import com.auratrade.platform.externalfetch.ExternalFetchGate;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads India's national headline CPI from the Ministry's documented guest API. */
@Service
public class MospiCpiSource {
  public static final String ATTRIBUTION = "MoSPI, National Statistical Office, e-Sankhyiki CPI";
  public static final String SOURCE_URL =
      "https://esankhyiki.mospi.gov.in/macroindicators?product=cpi&tab=api";
  private static final String ENDPOINT = "https://api.mospi.gov.in/api/cpi/getCPIData";
  private static final int MAX_BYTES = 128_000;
  private static final Duration TIMEOUT = Duration.ofSeconds(8);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public record Observation(
      YearMonth period,
      BigDecimal index,
      BigDecimal inflationPercent,
      Instant observedAt,
      String attribution,
      String sourceUrl) {}

  private final Clock clock;
  private final ExternalFetchGate gate;
  private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

  public MospiCpiSource(Clock clock, ExternalFetchGate gate) {
    this.clock = clock;
    this.gate = gate;
  }

  public Observation read(YearMonth period) throws IOException, InterruptedException {
    gate.require("MOSPI CPI");
    if (period.getYear() < 2024 || period.isAfter(YearMonth.now(clock))) {
      throw new IllegalArgumentException("Request a current-series month from 2024 through today");
    }
    URI uri =
        URI.create(
            ENDPOINT
                + "?base_year=2024&series=Current&year="
                + period.getYear()
                + "&month_code="
                + period.getMonthValue()
                + "&division_code=0&limit=10&page=1");
    var request =
        HttpRequest.newBuilder(uri).header("Accept", "application/json").timeout(TIMEOUT).build();
    var response =
        client.send(
            request,
            HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_BYTES));
    if (response.statusCode() == 429) {
      throw new RateLimited(response.headers().firstValue("Retry-After").orElse(null));
    }
    if (response.statusCode() != 200) {
      throw new IOException("Unexpected MoSPI CPI response");
    }
    return parse(period, response.body(), clock.instant());
  }

  static Observation parse(YearMonth period, byte[] payload, Instant observedAt)
      throws IOException {
    try {
      JsonNode root = JSON.readTree(payload);
      JsonNode data = root.path("data");
      if (!root.path("statusCode").asBoolean(false) || !data.isArray()) {
        throw new IOException("MoSPI CPI response did not contain a successful data page");
      }
      String month = period.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
      for (JsonNode row : data) {
        if (matches(row, "base_year", "2024")
            && matches(row, "series", "Current")
            && matches(row, "year", Integer.toString(period.getYear()))
            && matches(row, "month", month)
            && matches(row, "state", "All India")
            && matches(row, "sector", "Combined")
            && matches(row, "division", "CPI (General)")
            && row.path("group").isNull()) {
          var index = new BigDecimal(row.path("index").asString(""));
          String inflation = row.path("inflation").asString("");
          return new Observation(
              period,
              index,
              inflation.isBlank() ? null : new BigDecimal(inflation),
              observedAt,
              ATTRIBUTION,
              SOURCE_URL);
        }
      }
      throw new NoSuchElementException(
          "No national headline CPI was present for the requested month");
    } catch (tools.jackson.core.JacksonException | NumberFormatException invalid) {
      throw new IOException("Malformed MoSPI CPI response", invalid);
    }
  }

  private static boolean matches(JsonNode row, String field, String expected) {
    return expected.equals(row.path(field).asString(""));
  }

  public static final class RateLimited extends IOException {
    private final transient String retryAfter;

    RateLimited(String retryAfter) {
      super("MoSPI CPI rate limit reached");
      this.retryAfter = retryAfter;
    }

    public String retryAfter() {
      return retryAfter;
    }
  }
}
