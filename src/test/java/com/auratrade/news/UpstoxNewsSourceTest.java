package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class UpstoxNewsSourceTest {
  @Test
  void respectsRetryAfterWithABoundedDefaultWhenTheHeaderIsMissing() {
    var now = Instant.parse("2026-12-07T05:00:00Z");
    assertThat(UpstoxNewsSource.retryAt(now, "180")).isEqualTo(now.plusSeconds(180));
    assertThat(UpstoxNewsSource.retryAt(now, "Mon, 7 Dec 2026 05:04:00 GMT"))
        .isEqualTo(now.plusSeconds(240));
    assertThat(UpstoxNewsSource.retryAt(now, "")).isEqualTo(now.plusSeconds(120));
  }

  @Test
  void keepsPublisherTimeSeparateAndGroupsSharedArticlesByUrl() throws IOException {
    var observed = Instant.parse("2026-12-07T05:00:00Z");
    String body =
        """
        {"status":"success","data":{
            "NSE_EQ|INE000000001":[
              {"heading":"Synthetic headline","article_link":"https://upstox.com/news/fixture/",
               "published_time":1796619540000},
              {"heading":"External fixture","article_link":"https://example.test/ignored"}],
            "BSE_EQ|INE000000001":[
              {"heading":"Synthetic headline","article_link":"https://upstox.com/news/fixture/",
               "published_time":1796619540000}]
        }}
        """;
    var keys = List.of("NSE_EQ|INE000000001", "BSE_EQ|INE000000001");
    var result = UpstoxNewsSource.parse(body.getBytes(StandardCharsets.UTF_8), keys, observed);
    assertThat(result.observedAt()).isEqualTo(observed);
    assertThat(result.stories())
        .singleElement()
        .satisfies(story -> {
          assertThat(story.instrumentKeys()).containsExactlyElementsOf(keys);
          assertThat(story.publisherTime()).isEqualTo(Instant.ofEpochMilli(1796619540000L));
        });
  }
}
