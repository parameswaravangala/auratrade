package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class Nifty500ConstituentFeedTest {

  @Test
  void parsesTheNseSchemaAndKeepsStableIsinIdentity() throws IOException {
    StringBuilder csv = new StringBuilder("Company Name,Industry,Symbol,Series,ISIN Code\n");
    for (int i = 0; i < 450; i++) {
      String firstEleven = "INE" + "%05d".formatted(i) + "A01";
      String isin = firstEleven + Isin.checkDigit(firstEleven);
      csv.append('"')
          .append("Acme, ")
          .append(i)
          .append('"')
          .append(",Industry,STOCK")
          .append(i)
          .append(",EQ,")
          .append(isin)
          .append('\n');
    }

    var constituents = Nifty500ConstituentFeed.parse(csv.toString());

    assertThat(constituents).hasSize(450);
    assertThat(constituents.getFirst().companyName()).isEqualTo("Acme, 0");
    assertThat(constituents.getFirst().industry()).isEqualTo("Industry");
    assertThat(constituents.getFirst().isin()).isEqualTo("INE00000A014");
  }

  @Test
  void rejectsAnUnexpectedCsvSchema() {
    assertThatThrownBy(
            () -> Nifty500ConstituentFeed.parse("Ticker,Name,Code\nABC,Acme,INE000A01004\n"))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("missing required column");
  }

  @Test
  void rejectsUnterminatedQuotedFields() {
    assertThatThrownBy(() ->
            Nifty500ConstituentFeed.parse(
                "Company Name,Industry,Symbol,Series,ISIN Code\n"
                    + "\"Acme,Industrial,ABC,EQ,INE000A01004\n"))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("unterminated quoted field");
  }

  @Test
  void rejectsNonNseHtmlResponse() {
    assertThatThrownBy(
            () -> Nifty500ConstituentFeed.parse("<html><body>Access Denied</body></html>"))
        .isInstanceOf(IOException.class);
  }
}
