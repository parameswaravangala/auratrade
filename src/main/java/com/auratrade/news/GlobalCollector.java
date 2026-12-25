package com.auratrade.news;

import com.auratrade.news.MarketIntelligenceIngestionService.*;
import com.auratrade.news.MarketIntelligenceSourceAdapter.DeliveryV1;
import com.auratrade.platform.externalfetch.ExternalFetchGate;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Fixed-host public metadata only. Never follow article URLs or infer availability from discovery.
 */
@Service
public class GlobalCollector {
  public enum Source {
    WORLD_BANK(
        "World Bank Indicators", "Macro", "https://data.worldbank.org/indicator/FP.CPI.TOTL.ZG"),
    GDELT("GDELT DOC", "Financial news discovery", "https://gdeltproject.org/data.html");
    final String title, type, reference;

    Source(String title, String type, String reference) {
      this.title = title;
      this.type = type;
      this.reference = reference;
    }
  }

  public enum Economy {
    WLD,
    IND,
    USA,
    CHN,
    GBR,
    JPN
  }

  public enum Topic {
    INFLATION,
    ENERGY,
    TRADE,
    TECHNOLOGY,
    MONETARY_POLICY
  }

  public record Policy(Economy economy, Topic topic, int lookbackHours, int articleLimit) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration TIMEOUT = Duration.ofSeconds(10);

  /** GDELT took 13 seconds to answer on 2026-12-25, even to say no. */
  private static final Duration GDELT_TIMEOUT = Duration.ofSeconds(30);

  private final HttpClient client =
      HttpClient.newBuilder()
          .connectTimeout(TIMEOUT)
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final ExternalFetchGate gate;
  private final MarketIntelligenceIngestionService ingestion;
  private final JdbcClient db;
  private final Clock clock;

  public GlobalCollector(
      ExternalFetchGate gate,
      MarketIntelligenceIngestionService ingestion,
      JdbcClient db,
      Clock clock) {
    this.gate = gate;
    this.ingestion = ingestion;
    this.db = db;
    this.clock = clock;
  }

  static URI endpoint(Source source, Policy p) {
    return URI.create(
        source == Source.WORLD_BANK
            ? "https://api.worldbank.org/v2/country/"
                + p.economy()
                + "/indicator/FP.CPI.TOTL.ZG?source=2&format=json&mrnev=3"
            : "https://api.gdeltproject.org/api/v2/doc/doc?mode=artlist&format=json&sort=datedesc&query=%22"
                + p.topic().name().replace("_", "%20")
                + "%22&timespan="
                + p.lookbackHours()
                + "h&maxrecords="
                + p.articleLimit());
  }

  List<IngestResult> collect(Source source) throws IOException {
    gate.require("Global intelligence");
    Policy p =
        JSON.readValue(
            db.sql(
                    "select settings::text from workspace_config_revision where scope='discovery' order by revision desc limit 1")
                .query(String.class)
                .single(),
            Policy.class);
    var request =
        HttpRequest.newBuilder(endpoint(source, p))
            .timeout(source == Source.GDELT ? GDELT_TIMEOUT : TIMEOUT)
            .header("Accept", "application/json")
            .build();
    try {
      var response =
          client.send(
              request,
              HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), 512000));
      if (response.statusCode() == 429)
        throw new OfficialRssCollector.RateLimited(
            retryAt(response.headers().firstValue("Retry-After").orElse("")));
      if (response.statusCode() != 200) throw new IOException("Global discovery unavailable");
      return ingest(source, p, response.body(), clock.instant());
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IOException("Collection interrupted", ex);
    }
  }

  private OffsetDateTime retryAt(String header) {
    var now = OffsetDateTime.now(clock);
    try {
      return now.plusSeconds(Math.max(60, Long.parseLong(header.strip())));
    } catch (RuntimeException bad) {
      try {
        var at = OffsetDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME);
        if (at.isAfter(now)) return at;
      } catch (RuntimeException ignored) {
        /* fall back below */
      }
      return now.plusMinutes(30);
    }
  }

  List<IngestResult> ingest(Source source, Policy p, byte[] body, Instant seen) throws IOException {
    return parse(source, p, body, seen).stream().map(ingestion::ingest).toList();
  }

  static List<DeliveryV1> parse(Source source, Policy p, byte[] body, Instant seen)
      throws IOException {
    try {
      JsonNode root = JSON.readTree(body);
      boolean bank = source == Source.WORLD_BANK;
      JsonNode rows = bank ? root.path(1) : root.path("articles");
      if (!rows.isArray()
          || rows.size() > (bank ? 3 : p.articleLimit())
          || (bank && rows.isEmpty())) throw new IOException("Unexpected discovery page");
      List<DeliveryV1> result = new ArrayList<>();
      for (JsonNode row : rows) {
        String title, id, url, subject, terms;
        String raw = JSON.writeValueAsString(row);
        if (bank) {
          String year = row.path("date").asString("");
          if (!year.matches("[0-9]{4}")
              || !p.economy().name().equals(row.path("countryiso3code").asString(""))
              || !"FP.CPI.TOTL.ZG".equals(row.path("indicator").path("id").asString(""))
              || !row.path("value").isNumber())
            throw new IOException("Unexpected indicator series");
          subject = "Annual consumer price inflation · " + p.economy();
          title = subject + " · " + year + " · " + row.path("value").asString() + "%";
          id = p.economy() + ":FP.CPI.TOTL.ZG:" + year;
          url = source.reference + "?locations=" + p.economy();
          terms = "World Bank WDI · annual CPI inflation · see indicator metadata";
        } else {
          title = row.path("title").asString("").strip();
          url = row.path("url").asString("");
          if (title.isBlank()
              || title.length() > 512
              || title.chars().anyMatch(Character::isISOControl)
              || url.length() > 2000) throw new IOException("Invalid headline metadata");
          URI uri = URI.create(url);
          if (!"https".equals(uri.getScheme())
              || uri.getHost() == null
              || uri.getUserInfo() != null
              || uri.getPort() != -1
              || !uri.getHost().matches("(?i)[a-z0-9.-]+[.][a-z]{2,}")
              || uri.getHost().endsWith(".local")) continue;
          subject = "Global news · " + uri.getHost();
          id = url;
          terms = "GDELT discovery metadata · publisher terms apply";
        }
        result.add(
            new DeliveryV1(
                new SourceDocument(
                    source.title,
                    id,
                    url,
                    title,
                    null,
                    seen,
                    null,
                    terms,
                    source.reference,
                    raw,
                    title),
                new EventInput(
                    bank ? EventType.MACRO_OR_POLICY : EventType.OTHER,
                    Materiality.UNKNOWN,
                    subject,
                    JSON.writeValueAsString(Map.of("discoveryOnly", true, "source", source.name())),
                    null)));
      }
      if (!rows.isEmpty() && result.isEmpty())
        throw new IOException("No usable discovery metadata");
      return result;
    } catch (RuntimeException ex) {
      throw new IOException("Malformed discovery response", ex);
    }
  }
}
