package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;

class MospiCpiSourceTest {
  @Test
  void selectsOnlyTheNationalCombinedHeadlineAndPreservesObservationTime() throws IOException {
    var period = YearMonth.of(2026, 10);
    var observedAt = Instant.parse("2026-12-01T12:00:00Z");
    String page =
        """
        {"statusCode":true,"data":[
          {"base_year":"2024","series":"Current","year":"2026","month":"October",
           "state":"All India","sector":"Rural","division":"CPI (General)","group":null,
           "index":"111.25","inflation":"6.20"},
          {"base_year":"2024","series":"Current","year":"2026","month":"October",
           "state":"All India","sector":"Combined","division":"CPI (General)","group":null,
           "index":"110.25","inflation":"5.40"}
        ]}
        """;
    var observation =
        MospiCpiSource.parse(period, page.getBytes(StandardCharsets.UTF_8), observedAt);
    assertThat(observation.index()).isEqualByComparingTo("110.25");
    assertThat(observation.inflationPercent()).isEqualByComparingTo("5.40");
    assertThat(observation.observedAt()).isEqualTo(observedAt);
    assertThat(observation.attribution()).contains("MoSPI");
  }

  @Test
  void rejectsAnUnsuccessfulProviderResponse() {
    byte[] error = "{\"statusCode\":false,\"data\":[]}".getBytes(StandardCharsets.UTF_8);
    assertThatThrownBy(() -> MospiCpiSource.parse(YearMonth.of(2026, 10), error, Instant.EPOCH))
        .isInstanceOf(IOException.class);
  }
}
