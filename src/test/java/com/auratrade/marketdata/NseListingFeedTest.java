package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class NseListingFeedTest {

  private static final String HEADER =
      "SYMBOL,NAME OF COMPANY, SERIES, DATE OF LISTING, PAID UP VALUE, MARKET LOT, ISIN NUMBER, FACE VALUE\n";

  @Test
  void readsTheListingDateOfEveryShare() throws IOException {
    var listings = NseListingFeed.parse(HEADER + rows(NseListingFeed.MINIMUM_ROWS));

    assertThat(listings).hasSize(NseListingFeed.MINIMUM_ROWS);
    assertThat(listings.getFirst())
        .isEqualTo(new NseListingFeed.Listing("STOCK0", "INE00000A014", LocalDate.of(2026, 8, 17)));
  }

  @Test
  void refusesACutOffListAnErrorPageAndUnreadableRows() {
    String complete = rows(NseListingFeed.MINIMUM_ROWS);
    assertThatThrownBy(() -> NseListingFeed.parse(HEADER + rows(20)))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("only 20 rows");
    assertThatThrownBy(() -> NseListingFeed.parse("<html><body>Access Denied</body></html>"))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("unexpected columns");
    assertThatThrownBy(() -> NseListingFeed.parse(HEADER + complete + rows(1)))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("invalid or repeated");
    assertThatThrownBy(
            () -> NseListingFeed.parse(HEADER + complete.replaceFirst("17-AUG-2026", "soon")))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("unreadable listing date");
  }

  private static String rows(int count) {
    StringBuilder csv = new StringBuilder();
    for (int i = 0; i < count; i++) {
      String first = "INE%05dA01".formatted(i);
      csv.append(
          "STOCK%d,\"Acme, %d\",EQ,17-AUG-2026,10,1,%s,10\n"
              .formatted(i, i, first + Isin.checkDigit(first)));
    }
    return csv.toString();
  }
}
