package com.auratrade.news;

import com.auratrade.news.MarketIntelligenceIngestionService.IngestResult;
import com.auratrade.news.OfficialRssAdapter.Publisher;
import com.auratrade.platform.externalfetch.ExternalFetchGate;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.springframework.stereotype.Service;

/** On-demand collection from fixed official feeds. Scheduling and entitlements are separate. */
@Service
public class OfficialRssCollector {

  private static final int MAX_BYTES = 1_000_000;

  /** BSE lists the whole day in one file: 3.2 MB and 9,670 items by 18:14 on 2026-12-23. */
  private static final int MAX_BSE_BYTES = 8_000_000;

  private static final int TIMEOUT_MILLIS = 10_000;

  private final MarketIntelligenceIngestionService ingestion;
  private final MarketIntelligenceAssessmentService assessments;
  private final IntelligencePublication publication;
  private final SpecialistValidationDispatch validation;
  private final Clock clock;
  private final ExternalFetchGate gate;

  public OfficialRssCollector(
      MarketIntelligenceIngestionService ingestion,
      MarketIntelligenceAssessmentService assessments,
      IntelligencePublication publication,
      SpecialistValidationDispatch validation,
      Clock clock,
      ExternalFetchGate gate) {
    this.ingestion = ingestion;
    this.assessments = assessments;
    this.publication = publication;
    this.validation = validation;
    this.clock = clock;
    this.gate = gate;
  }

  static String endpoint(Publisher publisher) {
    return switch (publisher) {
      case RBI -> "https://www.rbi.org.in/pressreleases_rss.xml";
      case SEBI -> "https://www.sebi.gov.in/sebirss.xml";
      // English releases of the Delhi office; the list for Lang=2&Regid=1 is empty.
      case PIB -> "https://www.pib.gov.in/RssMain.aspx?ModId=6&Lang=1&Regid=3&reg=3";
      case NSE_ANNOUNCEMENTS ->
          "https://nsearchives.nseindia.com/content/RSS/Online_announcements.xml";
      case NSE_RESULTS -> "https://nsearchives.nseindia.com/content/RSS/Financial_Results.xml";
      case NSE_ACTIONS -> "https://nsearchives.nseindia.com/content/RSS/Corporate_action.xml";
      case BSE_ANNOUNCEMENTS -> "https://www.bseindia.com/data/xml/announcements.aspx";
    };
  }

  /** Stores a snapshot without treating the time of collection as source availability. */
  public List<IngestResult> collect(Publisher publisher) throws IOException {
    gate.require("Official RSS collection");
    var connection = (HttpsURLConnection) URI.create(endpoint(publisher)).toURL().openConnection();
    connection.setInstanceFollowRedirects(false);
    connection.setConnectTimeout(TIMEOUT_MILLIS);
    connection.setReadTimeout(TIMEOUT_MILLIS);
    // NSE never answers Java's default agent name; it answers a client that says who it is.
    connection.setRequestProperty("User-Agent", "auratrade");
    connection.setRequestProperty("Accept", "application/rss+xml, application/xml, text/xml");
    try {
      int status = connection.getResponseCode();
      if (status == 429 || status == 503 && connection.getHeaderField("Retry-After") != null) {
        throw new RateLimited(retryAt(connection.getHeaderField("Retry-After")));
      }
      if (status != 200) {
        throw new IOException(publisher + " RSS returned HTTP " + status);
      }
      try (var input = connection.getInputStream()) {
        int limit = publisher == Publisher.BSE_ANNOUNCEMENTS ? MAX_BSE_BYTES : MAX_BYTES;
        byte[] payload = input.readNBytes(limit + 1);
        if (payload.length > limit) {
          throw new IOException(publisher + " RSS exceeds the supported payload size");
        }
        return ingestSnapshot(
            publisher, new String(payload, StandardCharsets.UTF_8), clock.instant());
      }
    } finally {
      connection.disconnect();
    }
  }

  List<IngestResult> ingestSnapshot(Publisher publisher, String xml, Instant receivedAt) {
    var deliveries = OfficialRssAdapter.parse(publisher, xml, receivedAt, null);
    String source = publisher.sourceName();
    boolean screen =
        !deliveries.isEmpty()
            && (validation.screensSource(source) || publication.canScreenForPreview(source));
    return deliveries.stream()
        .map(delivery -> {
          IngestResult result = ingestion.ingest(delivery);
          if (screen) {
            assessments.screen(result.traceId());
          }
          return result;
        })
        .toList();
  }

  private OffsetDateTime retryAt(String header) {
    OffsetDateTime now = OffsetDateTime.now(clock);
    if (header != null) {
      try {
        return now.plusSeconds(Math.max(60L, Long.parseLong(header.strip())));
      } catch (RuntimeException invalidSeconds) {
        try {
          var scheduled = OffsetDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME);
          return scheduled.isAfter(now.plusMinutes(1)) ? scheduled : now.plusMinutes(1);
        } catch (java.time.format.DateTimeParseException invalidDate) {
          // Use the default when the provider did not supply a usable value.
        }
      }
    }
    return now.plusMinutes(15);
  }

  static final class RateLimited extends IOException {
    private final OffsetDateTime retryAt;

    RateLimited(OffsetDateTime retryAt) {
      super("Official feed rate limited");
      this.retryAt = retryAt;
    }

    OffsetDateTime retryAt() {
      return retryAt;
    }
  }
}
