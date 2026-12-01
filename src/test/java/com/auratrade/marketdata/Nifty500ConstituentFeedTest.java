package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class Nifty500ConstituentFeedTest {

  @Test
  void rejectsAnUnexpectedCsvSchema() {
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> Nifty500ConstituentFeed.parse("Ticker,Name,Code\nABC,Acme,INE000A01004\n"))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("missing required column");
  }

  @Test
  void rejectsUnterminatedQuotedFields() {
    assertThatThrownBy(
            () ->
                Nifty500ConstituentFeed.parse(
                    "Company Name,Industry,Symbol,Series,ISIN Code\n"
                        + "\"Acme,Industrial,ABC,EQ,INE000A01004\n"))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("unterminated quoted field");
  }

  @Test
  void rejectsNonNseHtmlResponse() {
    assertThatThrownBy(
            () ->
                Nifty500ConstituentFeed.parse(
                    "<html><body>Access Denied</body></html>"))
        .isInstanceOf(IOException.class);
  }
}
