package com.auratrade.news;

import com.auratrade.platform.externalfetch.ExternalFetchGate;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Link-first instrument news from the documented Upstox bearer-authenticated REST API. */
@Service
public class UpstoxNewsSource {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration TIMEOUT = Duration.ofSeconds(8);
  private static final Duration CACHE_TIME = Duration.ofSeconds(30);
  private static final int RESPONSE_LIMIT = 500_000;

  public record Story(
      String headline, String sourceUrl, Instant publisherTime, List<String> instrumentKeys) {}

  public record Snapshot(boolean configured, Instant observedAt, List<Story> stories) {}

  private final Clock clock;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  private final String token;
  private final List<String> keys;
  private final ExternalFetchGate gate;
  private Snapshot cached;
  private Instant nextAttempt = Instant.EPOCH;

  public UpstoxNewsSource(
      Clock clock,
      @Value("${UPSTOX_ACCESS_TOKEN:}") String token,
      @Value("${auratrade.news.upstox.instrument-keys:}") String instruments,
      ExternalFetchGate gate) {
    this.clock = clock;
    this.token = token;
    this.gate = gate;
    keys =
        Arrays.stream(instruments.split(","))
            .map(String::strip)
            .filter(key -> !key.isEmpty())
            .distinct()
            .toList();
    if (keys.size() > 30
        || keys.stream().anyMatch(key -> !key.matches("(NSE|BSE)_EQ\\|[A-Z0-9]{12}"))) {
      throw new IllegalArgumentException(
          "Upstox news requires up to 30 NSE or BSE equity instrument keys");
    }
  }

  public synchronized Snapshot latest() throws IOException, InterruptedException {
    gate.require("Upstox news");
    if (token.isBlank() || keys.isEmpty()) {
      return new Snapshot(false, null, List.of());
    }
    Instant now = clock.instant();
    if (now.isBefore(nextAttempt)) {
      if (cached != null) {
        return cached;
      }
      throw new IOException("Upstox news is waiting before retrying");
    }
    nextAttempt = now.plus(CACHE_TIME);
    String encodedKeys = URLEncoder.encode(String.join(",", keys), StandardCharsets.UTF_8);
    URI uri =
        URI.create(
            "https://api.upstox.com/v2/news?category=instrument_keys"
                + "&page_number=1&page_size=20&instrument_keys="
                + encodedKeys);
    var request =
        HttpRequest.newBuilder(uri)
            .timeout(TIMEOUT)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer " + token)
            .build();
    var response =
        http.send(
            request,
            HttpResponse.BodyHandlers.limiting(
                HttpResponse.BodyHandlers.ofByteArray(), RESPONSE_LIMIT));
    if (response.statusCode() == 429) {
      nextAttempt =
          retryAt(clock.instant(), response.headers().firstValue("Retry-After").orElse(""));
      throw new IOException("Upstox news rate limit reached");
    }
    if (response.statusCode() != 200) {
      throw new IOException("Upstox news returned HTTP " + response.statusCode());
    }
    cached = parse(response.body(), keys, clock.instant());
    return cached;
  }

  static Instant retryAt(Instant now, String header) {
    try {
      long seconds = Long.parseLong(header.strip());
      return now.plusSeconds(Math.max(30, seconds));
    } catch (NumberFormatException | java.time.DateTimeException | ArithmeticException ignored) {
      try {
        Instant scheduled =
            ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        return scheduled.isAfter(now.plusSeconds(30)) ? scheduled : now.plusSeconds(30);
      } catch (DateTimeParseException invalidDate) {
        return now.plus(Duration.ofMinutes(2));
      }
    }
  }

  static Snapshot parse(byte[] body, List<String> keys, Instant observedAt) throws IOException {
    try {
      JsonNode root = JSON.readTree(body);
      JsonNode data = root.path("data");
      if (!"success".equals(root.path("status").asString("")) || !data.isObject()) {
        throw new IOException("Unexpected Upstox news payload");
      }
      Map<String, Story> byUrl = new LinkedHashMap<>();
      for (String key : keys) {
        JsonNode records = data.path(key);
        if (!records.isArray()) {
          continue;
        }
        for (JsonNode row : records) {
          String link = row.path("article_link").asString("");
          String title = row.path("heading").asString("").strip();
          if (title.isEmpty() || !isSourceLink(link)) {
            continue;
          }
          long epochMillis = row.path("published_time").asLong(0);
          Instant published = epochMillis > 0 ? Instant.ofEpochMilli(epochMillis) : null;
          byUrl.compute(
              link,
              (url, prior) -> {
                var symbols =
                    new ArrayList<>(prior == null ? List.<String>of() : prior.instrumentKeys());
                if (!symbols.contains(key)) {
                  symbols.add(key);
                }
                return new Story(title, url, published, List.copyOf(symbols));
              });
        }
      }
      return new Snapshot(true, observedAt, List.copyOf(byUrl.values()));
    } catch (tools.jackson.core.JacksonException badJson) {
      throw new IOException("Malformed Upstox news response", badJson);
    }
  }

  private static boolean isSourceLink(String value) {
    try {
      URI uri = URI.create(value);
      return "https".equals(uri.getScheme())
          && uri.getUserInfo() == null
          && ("upstox.com".equalsIgnoreCase(uri.getHost())
              || "www.upstox.com".equalsIgnoreCase(uri.getHost()));
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }
}
