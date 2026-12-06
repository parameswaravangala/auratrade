package com.auratrade.marketdata;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Downloads and validates the official NSE Indices NIFTY 500 constituent CSV. */
final class Nifty500ConstituentFeed {

  static final String DEFAULT_URL =
      "https://nsearchives.nseindia.com/content/indices/ind_nifty500list.csv";

  record Constituent(String symbol, String companyName, String isin, String industry) {}

  private final RestClient http;
  private final URI url;

  Nifty500ConstituentFeed(URI url, Duration timeout) {
    this.url = url;
    var factory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build());
    factory.setReadTimeout(timeout);
    this.http =
        RestClient.builder()
            .requestFactory(factory)
            .defaultHeader("User-Agent", "Mozilla/5.0 AuraTrade market-data-universe")
            .defaultHeader("Accept", "text/csv,*/*")
            .build();
  }

  List<Constituent> fetch() throws IOException {
    String csv;
    try {
      csv = http.get().uri(url).retrieve().body(String.class);
    } catch (RuntimeException error) {
      throw new IOException(
          "could not download official NIFTY 500 constituents from " + url, error);
    }
    if (csv == null || csv.isBlank()) {
      throw new IOException("NSE returned an empty NIFTY 500 CSV");
    }
    return parse(csv);
  }

  URI sourceUrl() {
    return url;
  }

  static List<Constituent> parse(String csv) throws IOException {
    List<List<String>> rows = parseRows(csv);
    if (rows.size() < 2) throw new IOException("NIFTY 500 CSV contains no constituent rows");
    Map<String, Integer> columns = new HashMap<>();
    for (int i = 0; i < rows.getFirst().size(); i++) {
      columns.put(normalize(rows.getFirst().get(i)), i);
    }
    int symbol = required(columns, "symbol", "tradingsymbol");
    int company = required(columns, "companyname", "company");
    int isin = required(columns, "isincode", "isin");
    Integer industry = columns.get("industry");
    List<Constituent> out = new ArrayList<>();
    java.util.Set<String> seenIsins = new java.util.HashSet<>();
    for (int i = 1; i < rows.size(); i++) {
      List<String> row = rows.get(i);
      if (row.stream().allMatch(String::isBlank)) continue;
      String s = cell(row, symbol).toUpperCase(Locale.ROOT);
      String n = cell(row, company);
      String id = cell(row, isin).toUpperCase(Locale.ROOT);
      if (!s.matches("[A-Z0-9&._-]{1,40}") || n.isBlank() || !Isin.isValid(id)) {
        throw new IOException("invalid NIFTY 500 constituent row " + (i + 1));
      }
      if (!seenIsins.add(id)) {
        throw new IOException("duplicate ISIN in NIFTY 500 CSV: " + id);
      }
      String classification = industry == null ? "" : cell(row, industry);
      out.add(new Constituent(s, n, id, classification.isBlank() ? null : classification));
    }
    // NSE files have occasionally contained more than 500 rows; tolerate small variation but
    // reject HTML/error pages and truncated downloads before replacing the persisted snapshot.
    if (out.size() < 450 || out.size() > 550) {
      throw new IOException("NIFTY 500 CSV has " + out.size() + " rows; expected 450..550");
    }
    return List.copyOf(out);
  }

  private static int required(Map<String, Integer> columns, String... names) throws IOException {
    for (String name : names) {
      if (columns.containsKey(name)) return columns.get(name);
    }
    throw new IOException("NIFTY 500 CSV is missing required column " + String.join("/", names));
  }

  private static String normalize(String value) {
    return value.replace("\uFEFF", "").replaceAll("[^A-Za-z]", "").toLowerCase(Locale.ROOT);
  }

  private static String cell(List<String> row, int index) {
    return index < row.size() ? row.get(index).trim() : "";
  }

  /** Small RFC-4180 reader; supports quoted commas, escaped quotes and embedded newlines. */
  private static List<List<String>> parseRows(String csv) throws IOException {
    List<List<String>> rows = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder cell = new StringBuilder();
    boolean quoted = false;
    for (int i = 0; i < csv.length(); i++) {
      char c = csv.charAt(i);
      if (quoted) {
        if (c == '"' && i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
          cell.append('"');
          i++;
        } else if (c == '"') {
          quoted = false;
        } else {
          cell.append(c);
        }
      } else if (c == '"' && cell.isEmpty()) {
        quoted = true;
      } else if (c == ',') {
        row.add(cell.toString());
        cell.setLength(0);
      } else if (c == '\n' || c == '\r') {
        if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') i++;
        row.add(cell.toString());
        cell.setLength(0);
        rows.add(List.copyOf(row));
        row.clear();
      } else {
        cell.append(c);
      }
    }
    if (quoted) throw new IOException("unterminated quoted field in NIFTY 500 CSV");
    if (!row.isEmpty() || !cell.isEmpty()) {
      row.add(cell.toString());
      rows.add(List.copyOf(row));
    }
    return rows;
  }
}
