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
              publisher == Publisher.SEBI
                  ? EventType.REGULATORY_ACTION
                  : EventType.MACRO_OR_POLICY);
    }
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
