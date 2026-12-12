package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.news.MarketIntelligenceIngestionService.EventType;
import com.auratrade.news.OfficialRssAdapter.Publisher;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class OfficialRssAdapterTest {

  private static final Instant RECEIVED = Instant.parse("2026-12-06T09:00:00Z");

  @Test
  void mapsOfficialItemsToVersionedEvidenceAcrossPublishers() {
    for (Publisher publisher : Publisher.values()) {
      String host =
          switch (publisher) {
            case RBI -> "rbi.org.in";
            case SEBI -> "www.sebi.gov.in";
            case PIB -> "pib.gov.in";
            case NSE_ANNOUNCEMENTS -> "nsearchives.nseindia.com";
            case NSE_RESULTS, NSE_ACTIONS -> "www.nseindia.com";
            case BSE_ANNOUNCEMENTS -> "www.bseindia.com";
          };
      var item =
          OfficialRssAdapter.parse(
                  publisher,
                  """
                  <rss version="2.0"><channel><item>
                    <title>Synthetic official release</title>
                    <link>https://%s/example</link>
                    <guid>fixture-123</guid>
                    <pubDate>Sun, 6 Dec 2026 14:00:00 +0530</pubDate>
                    <description>Fixture summary</description>
                  </item></channel></rss>
                  """
                      .formatted(host),
                  RECEIVED,
                  null)
              .getFirst();
      assertThat(item.source().externalId()).isEqualTo("fixture-123");
      assertThat(item.source().publishedAt()).isEqualTo(Instant.parse("2026-12-06T08:30:00Z"));
      assertThat(item.source().sourceSeenAt()).isEqualTo(RECEIVED);
      assertThat(item.source().sourceAvailableAt()).isNull();
      assertThat(item.source().rawPayloadJson()).contains("Fixture summary");
      assertThat(item.event().eventType())
          .isEqualTo(
              switch (publisher) {
                case SEBI -> EventType.REGULATORY_ACTION;
                case RBI, PIB -> EventType.MACRO_OR_POLICY;
                case NSE_RESULTS -> EventType.FINANCIAL_RESULTS;
                case NSE_ANNOUNCEMENTS, NSE_ACTIONS, BSE_ANNOUNCEMENTS ->
                    EventType.CORPORATE_ANNOUNCEMENT;
              });
    }
  }

  @Test
  void exchangeItemsSharingAListingLinkHaveDistinctReplayableIdentities() {
    String feed =
        """
        <rss><channel>
          <item><title>Fixture One - Ex-Date: 09-Dec-2026</title>
            <link>https://www.nseindia.com/actions</link><pubDate>06-Dec-2026 14:00:04</pubDate></item>
          <item><title>Fixture Two - Ex-Date: 09-Dec-2026</title>
            <link>https://www.nseindia.com/actions</link><pubDate>06-Dec-2026 14:00:04</pubDate></item>
        </channel></rss>
        """;
    var first = OfficialRssAdapter.parse(Publisher.NSE_ACTIONS, feed, RECEIVED, null);
    var replay =
        OfficialRssAdapter.parse(Publisher.NSE_ACTIONS, feed, RECEIVED.plusSeconds(10), null);
    assertThat(first)
        .extracting(item -> item.event().subjectName())
        .containsExactly("Fixture One", "Fixture Two");
    assertThat(first)
        .extracting(item -> item.source().externalId())
        .doesNotHaveDuplicates()
        .containsExactlyElementsOf(
            replay.stream().map(item -> item.source().externalId()).toList());
    assertThat(first)
        .allSatisfy(item -> {
          assertThat(item.source().publishedAt()).isEqualTo(Instant.parse("2026-12-06T08:30:04Z"));
          assertThat(item.source().sourceAvailableAt()).isNull();
        });
    assertThat(
            OfficialRssAdapter.parse(
                Publisher.BSE_ANNOUNCEMENTS,
                "\uFEFF<rss><channel><title>BSE fixture</title></channel></rss>",
                RECEIVED,
                null))
        .isEmpty();
  }

  @Test
  void acceptsTheObservedBseSnapshotSizeWhileKeepingPublisherLimits() {
    String item =
        """
        <item><title>Synthetic announcement</title>
        <link>https://www.bseindia.com/example</link>
        <guid>synthetic-%d</guid><pubDate>12-Dec-2026 16:13:00</pubDate></item>
        """;
    var observed = bseSnapshot(item, 1_358);
    var items = OfficialRssAdapter.parse(Publisher.BSE_ANNOUNCEMENTS, observed, RECEIVED, null);
    assertThat(items).hasSize(1_358);
    assertThat(items.getLast().source().externalId()).isEqualTo("synthetic-1358");
    assertThatThrownBy(() ->
            OfficialRssAdapter.parse(
                Publisher.BSE_ANNOUNCEMENTS, bseSnapshot(item, 2_001), RECEIVED, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Too many items in official RSS snapshot");
    assertThatThrownBy(() -> OfficialRssAdapter.parse(Publisher.PIB, observed, RECEIVED, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Too many items in official RSS snapshot");
  }

  private static String bseSnapshot(String item, int count) {
    var xml = new StringBuilder("<rss><channel>");
    for (int n = 1; n <= count; n++) {
      xml.append(item.formatted(n));
    }
    return xml.append("</channel></rss>").toString();
  }

  @Test
  void interpretsRbiOffsetFreePublicationTimeAsIstWhileKeepingAvailabilityUnknown() {
    var items =
        OfficialRssAdapter.parse(
            Publisher.RBI,
            """
            <rss><channel><item><title>Survey fixture</title>
              <link>https://www.rbi.org.in/scripts/fixture</link>
              <pubDate>Fri, 04 Dec 2026 17:00:00</pubDate>
            </item></channel></rss>
            """,
            RECEIVED,
            null);
    var source = items.getFirst().source();
    assertThat(source.publishedAt()).isEqualTo(Instant.parse("2026-12-04T11:30:00Z"));
    assertThat(source.sourceAvailableAt()).isNull();
    assertThat(source.rawPayloadJson()).contains("publicationTimezoneAssumed", "Asia/Kolkata");
  }

  @Test
  void retainsAnUnknownPublicationTimeWithoutSubstitutingReceipt() {
    var item =
        OfficialRssAdapter.parse(
                Publisher.PIB,
                """
                <rss><channel><item><title>Fixture without time</title>
                <link>https://pib.gov.in/example</link></item></channel></rss>
                """,
                RECEIVED,
                null)
            .getFirst();
    assertThat(item.source().publishedAt()).isNull();
    assertThat(item.source().externalId()).isEqualTo("https://pib.gov.in/example");
  }

  @Test
  void acceptsBomAndOffsetDatesWithoutInventingMissingPrecision() {
    String template =
        """
        <rss><channel><item><title>Timestamp fixture</title>
        <link>https://www.sebi.gov.in/example</link><pubDate>%s</pubDate></item></channel></rss>
        """;
    var exact =
        OfficialRssAdapter.parse(
                Publisher.SEBI,
                "\uFEFF" + template.formatted("6 Dec 2026 14:00:04 +0530"),
                RECEIVED,
                null)
            .getFirst();
    var dateOnly =
        OfficialRssAdapter.parse(
                Publisher.SEBI, template.formatted("04 Dec, 2026 +0530"), RECEIVED, null)
            .getFirst();
    assertThat(exact.source().publishedAt()).isEqualTo(Instant.parse("2026-12-06T08:30:04Z"));
    assertThat(dateOnly.source().publishedAt()).isNull();
    assertThat(dateOnly.source().rawPayloadJson()).contains("04 Dec, 2026 +0530");
  }

  @Test
  void rejectsDoctypeAndOffDomainLinks() {
    assertThatThrownBy(() ->
            OfficialRssAdapter.parse(
                Publisher.RBI, "<!DOCTYPE rss><rss><channel/></rss>", RECEIVED, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            OfficialRssAdapter.parse(
                Publisher.RBI,
                """
                <rss><channel><item><title>Off-domain fixture</title>
                <link>https://example.test/release</link></item></channel></rss>
                """,
                RECEIVED,
                null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("outside the official publisher domain");
  }
}
