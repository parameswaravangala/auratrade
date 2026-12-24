package com.auratrade.marketdata;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Downloads NSE's list of securities and reads the day each share was listed there. */
final class NseListingFeed {

  static final String DEFAULT_URL =
      "https://nsearchives.nseindia.com/content/equities/EQUITY_L.csv";

  /** Fewer rows than this is an error page or a cut-off download, not NSE's list. */
  static final int MINIMUM_ROWS = 1500;

  private static final DateTimeFormatter DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("dd-MMM-uuuu")
          .toFormatter(Locale.ENGLISH);

  record Listing(String symbol, String isin, LocalDate listedOn) {}

  private final RestClient http;
  private final URI url;

  NseListingFeed(URI url, Duration timeout) {
    this.url = url;
    var factory =
        new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
    factory.setReadTimeout(timeout);
    this.http =
        RestClient.builder()
            .requestFactory(factory)
            .defaultHeader("User-Agent", "AuraTrade market-data-universe")
            .defaultHeader("Accept", "text/csv,*/*")
            .build();
  }

  URI sourceUrl() {
    return url;
  }

  List<Listing> fetch() throws IOException {
    String csv;
    try {
      csv = http.get().uri(url).retrieve().body(String.class);
    } catch (RuntimeException error) {
      throw new IOException("could not download NSE's list of securities from " + url, error);
    }
    if (csv == null || csv.isBlank()) throw new IOException("NSE returned an empty list");
    return parse(csv);
  }

  static List<Listing> parse(String csv) throws IOException {
    List<List<String>> rows = Nifty500ConstituentFeed.parseRows(csv);
    if (rows.isEmpty()) throw new IOException("NSE's list of securities is empty");
    List<String> header = rows.getFirst().stream().map(Nifty500ConstituentFeed::normalize).toList();
    int symbol = header.indexOf("symbol");
    int isin = header.indexOf("isinnumber");
    int listed = header.indexOf("dateoflisting");
    if (symbol < 0 || isin < 0 || listed < 0) {
      throw new IOException("NSE's list of securities has unexpected columns: " + header);
    }
    List<Listing> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (List<String> row : rows.subList(1, rows.size())) {
      if (row.stream().allMatch(String::isBlank)) continue;
      String id = Nifty500ConstituentFeed.cell(row, isin).toUpperCase(Locale.ROOT);
      String name = Nifty500ConstituentFeed.cell(row, symbol).toUpperCase(Locale.ROOT);
      if (name.isBlank() || !Isin.isValid(id) || !seen.add(id)) {
        throw new IOException("invalid or repeated row in NSE's list of securities: " + row);
      }
      try {
        out.add(
            new Listing(
                name, id, LocalDate.parse(Nifty500ConstituentFeed.cell(row, listed), DATE)));
      } catch (DateTimeParseException error) {
        throw new IOException("unreadable listing date in NSE's list of securities: " + row, error);
      }
    }
    if (out.size() < MINIMUM_ROWS) {
      throw new IOException("NSE's list of securities has only " + out.size() + " rows");
    }
    return List.copyOf(out);
  }
}
