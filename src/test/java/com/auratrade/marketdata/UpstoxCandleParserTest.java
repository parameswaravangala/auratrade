package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Behaviour of the strict Upstox candle parser on malformed records (fail closed). */
class UpstoxCandleParserTest {

  private static String body(String row) {
    return "{\"status\":\"success\",\"data\":{\"candles\":[" + row + "]}}";
  }

  @Test
  void aNullVolumeFailsTheWholeResponse() {
    String json = body("[\"2026-01-23T00:00:00+05:30\",100,101,99,100,null,0]");

    assertThatThrownBy(() -> UpstoxCandleParser.parse(json))
        .isInstanceOf(ProviderException.BadResponse.class)
        .hasMessageContaining("volume is not a whole number");
  }

  @Test
  void aMissingVolumeFieldFailsTheWholeResponse() {
    String json = body("[\"2026-01-23T00:00:00+05:30\",100,101,99,100,0]");

    assertThatThrownBy(() -> UpstoxCandleParser.parse(json))
        .isInstanceOf(ProviderException.BadResponse.class)
        .hasMessageContaining("expected an array");
  }

  @Test
  void aNullPriceFailsTheWholeResponse() {
    String json = body("[\"2026-01-23T00:00:00+05:30\",null,101,99,100,10,0]");

    assertThatThrownBy(() -> UpstoxCandleParser.parse(json))
        .isInstanceOf(ProviderException.BadResponse.class)
        .hasMessageContaining("open is not a number");
  }

  @Test
  void aWholeValidRowParses() {
    var candles =
        UpstoxCandleParser.parse(body("[\"2026-01-23T00:00:00+05:30\",100,101,99,100,10,0]"));

    assertThat(candles).hasSize(1);
    assertThat(candles.get(0).volume()).isEqualTo(10);
  }
}
