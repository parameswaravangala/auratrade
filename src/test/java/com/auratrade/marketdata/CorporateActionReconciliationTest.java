package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.CorporateActionPurposeClassifier.Component;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Result;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Corporate-action reconciliation (OM-27, 10789 item 2, 10791, 10792 review). Every data record
 * gets exactly one disposition, so the dispositions must add up to the record count. Component
 * totals are reported separately, because one record may carry several components. Synthetic tests
 * run on every build; the opt-in test reads the staged file only when {@code -Dom27.dataDir} is set
 * and writes aggregate counts, never source rows.
 */
class CorporateActionReconciliationTest {

  static final List<String> HEADER =
      List.of(
          "SYMBOL",
          "COMPANY NAME",
          "SERIES",
          "PURPOSE",
          "FACE VALUE",
          "EX-DATE",
          "RECORD DATE",
          "BOOK CLOSURE START DATE",
          "BOOK CLOSURE END DATE");

  /** SHA-256 of the staged file, recorded in OM-27 10714 (structural integrity only). */
  static final String PINNED_SHA256 =
      "c95a069691bddf0f523852026944aa2a6572fdbab9eb518e64f6a72584022c58";

  static final LocalDate SCOPE_START = LocalDate.of(2014, 1, 1);
  static final LocalDate SCOPE_END = LocalDate.of(2019, 12, 31);
  private static final DateTimeFormatter EX_DATE =
      DateTimeFormatter.ofPattern("dd-MMM-uuuu", Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  /** One disposition per data record. Exclusive: a record lands in exactly one bucket. */
  static final List<String> DISPOSITIONS =
      List.of(
          "DUPLICATE_EXACT",
          "MALFORMED_FIELD_COUNT",
          "NON_EQ_SERIES",
          "NO_VALID_EX_DATE",
          "OUT_OF_SCOPE_DATE",
          "EQ_CLASSIFIED",
          "EQ_QUARANTINED");

  record Report(
      int dataRecords,
      Map<String, Integer> dispositions,
      Map<String, Integer> componentCounts,
      int eqBeforeDedup,
      int eqAfterDedup,
      int conflictingFactors,
      int cashTermsUnvalidated) {}

  // ---------- strict RFC 4180 reader: quotes, doubled quotes, embedded newlines ----------

  static List<List<String>> parseCsv(String text) {
    List<List<String>> records = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;
    boolean fieldStarted = false;
    int i = 0;
    int n = text.length();
    while (i < n) {
      char c = text.charAt(i);
      if (quoted) {
        if (c == '"') {
          if (i + 1 < n && text.charAt(i + 1) == '"') {
            field.append('"');
            i += 2;
            continue;
          }
          quoted = false;
          i++;
          continue;
        }
        field.append(c);
        i++;
        continue;
      }
      if (c == '"' && field.length() == 0 && !fieldStarted) {
        quoted = true;
        fieldStarted = true;
        i++;
      } else if (c == ',') {
        row.add(field.toString());
        field.setLength(0);
        fieldStarted = false;
        i++;
      } else if (c == '\r' || c == '\n') {
        row.add(field.toString());
        records.add(row);
        row = new ArrayList<>();
        field.setLength(0);
        fieldStarted = false;
        i += (c == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') ? 2 : 1;
      } else {
        if (c == '"') {
          throw new IllegalArgumentException("stray quote inside an unquoted field at offset " + i);
        }
        field.append(c);
        fieldStarted = true;
        i++;
      }
    }
    if (quoted) {
      throw new IllegalArgumentException("unterminated quoted field");
    }
    if (fieldStarted || field.length() > 0 || !row.isEmpty()) {
      row.add(field.toString());
      records.add(row);
    }
    return records;
  }

  // ---------- reconciliation ----------

  static Report reconcile(String text) {
    String clean = text.startsWith("﻿") ? text.substring(1) : text;
    List<List<String>> records = parseCsv(clean);
    if (records.isEmpty()) {
      throw new IllegalArgumentException("empty file");
    }
    if (!records.get(0).equals(HEADER)) {
      throw new IllegalArgumentException("unexpected header " + records.get(0));
    }
    List<List<String>> data = records.subList(1, records.size());

    Map<String, Integer> disp = new TreeMap<>();
    DISPOSITIONS.forEach(d -> disp.put(d, 0));
    Map<String, Integer> components = new TreeMap<>();
    Set<String> seen = new HashSet<>();
    Map<String, Set<BigDecimal>> factorsByEvent = new HashMap<>();
    int eqBefore = 0;
    int eqAfter = 0;
    int cashUnvalidated = 0;

    for (List<String> f : data) {
      String key = String.join("\u0001", f);
      boolean firstOccurrence = seen.add(key);
      boolean eq = f.size() > 2 && "EQ".equals(f.get(2).trim());
      if (eq) {
        eqBefore++;
      }
      if (!firstOccurrence) {
        disp.merge("DUPLICATE_EXACT", 1, Integer::sum);
        continue;
      }
      if (f.size() != HEADER.size()) {
        disp.merge("MALFORMED_FIELD_COUNT", 1, Integer::sum);
        continue;
      }
      if (!eq) {
        disp.merge("NON_EQ_SERIES", 1, Integer::sum);
        continue;
      }
      eqAfter++;
      LocalDate ex = parseDate(f.get(5));
      if (ex == null) {
        disp.merge("NO_VALID_EX_DATE", 1, Integer::sum);
        continue;
      }
      if (ex.isBefore(SCOPE_START) || ex.isAfter(SCOPE_END)) {
        disp.merge("OUT_OF_SCOPE_DATE", 1, Integer::sum);
        continue;
      }
      Result r = CorporateActionPurposeClassifier.classify(f.get(3));
      disp.merge(r.fullyClassified() ? "EQ_CLASSIFIED" : "EQ_QUARANTINED", 1, Integer::sum);
      for (Component c : r.components()) {
        components.merge(c.kind() + "/" + c.status(), 1, Integer::sum);
        if (c.kind() == Kind.DIVIDEND && c.status() == Status.CLASSIFIED && c.factor() == null) {
          cashUnvalidated++;
        }
        if ((c.kind() == Kind.BONUS || c.kind() == Kind.SPLIT) && c.status() == Status.CLASSIFIED) {
          factorsByEvent
              .computeIfAbsent(f.get(0).trim() + "|" + ex + "|" + c.kind(), k -> new HashSet<>())
              .add(c.factor().stripTrailingZeros());
        }
      }
    }
    int conflicts = (int) factorsByEvent.values().stream().filter(s -> s.size() > 1).count();
    int total = disp.values().stream().mapToInt(Integer::intValue).sum();
    if (total != data.size()) {
      throw new IllegalStateException("dispositions " + total + " do not cover " + data.size());
    }
    return new Report(data.size(), disp, components, eqBefore, eqAfter, conflicts, cashUnvalidated);
  }

  private static LocalDate parseDate(String s) {
    if (s == null || s.isBlank() || s.trim().equals("-")) {
      return null;
    }
    try {
      return LocalDate.parse(s.trim(), EX_DATE);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  // ---------- synthetic tests (run on every build) ----------

  private static String csv(String... rows) {
    return String.join("\n", rows) + "\n";
  }

  private static final String H =
      "\"SYMBOL\",\"COMPANY NAME\",\"SERIES\",\"PURPOSE\",\"FACE VALUE\",\"EX-DATE\",\"RECORD DATE\",\"BOOK CLOSURE START DATE\",\"BOOK CLOSURE END DATE\"";

  @Test
  void syntheticFixtureGetsExactlyOneDispositionPerRecord() {
    String text =
        csv(
            H,
            "\"AAA\",\"Aaa Ltd\",\"EQ\",\"Bonus 1:1\",\"10\",\"06-Feb-2014\",\"07-Feb-2014\",\"-\",\"-\"",
            "\"AAA\",\"Aaa Ltd\",\"EQ\",\"Bonus 1:1\",\"10\",\"06-Feb-2014\",\"07-Feb-2014\",\"-\",\"-\"",
            "\"BBB\",\"Bbb Ltd\",\"EQ\",\"Bonus 2:1\",\"10\",\"06-Feb-2014\",\"07-Feb-2014\",\"-\",\"-\"",
            "\"AAA\",\"Aaa Ltd\",\"EQ\",\"Bonus 1:2\",\"10\",\"06-Feb-2014\",\"07-Feb-2014\",\"-\",\"-\"",
            "\"CCC\",\"Ccc\",\"EQ\",\"Final Dividend\",\"10\",\"13-Mar-2014\"",
            "\"DDD\",\"Ddd\",\"GS\",\"Interest Payment\",\"100\",\"13-Aug-2019\",\"14-Aug-2019\",\"-\",\"-\"",
            "\"EEE\",\"Eee\",\"EQ\",\"Rights 1:1 @ Premium Rs.11/- Per Equity Share\",\"10\",\"10-Feb-2014\",\"11-Feb-2014\",\"-\",\"-\"",
            "\"FFF\",\"Fff\",\"EQ\",\"Unheard of term\",\"10\",\"01-Mar-2014\",\"-\",\"-\",\"-\"",
            "\"HHH\",\"Hhh\",\"EQ\",\"Bonus 1:1\",\"10\",\"05-Jan-2020\",\"06-Jan-2020\",\"-\",\"-\"",
            "\"III\",\"Iii\",\"EQ\",\"Bonus 1:1\",\"10\",\"31-Feb-2014\",\"-\",\"-\",\"-\"",
            "\"STAN\",\"Standard Chartered PLC\",\"DR\",\"Final Dividend\",,\"13-Mar-2014\",\"14-Mar-2014\",\"-\",\"-\"");
    Report r = reconcile(text);

    assertThat(r.dataRecords()).isEqualTo(11);
    assertThat(r.dispositions().get("DUPLICATE_EXACT")).isEqualTo(1);
    assertThat(r.dispositions().get("MALFORMED_FIELD_COUNT")).isEqualTo(1);
    assertThat(r.dispositions().get("NON_EQ_SERIES")).isEqualTo(2); // GS and blank-value DR
    assertThat(r.dispositions().get("OUT_OF_SCOPE_DATE")).isEqualTo(1);
    assertThat(r.dispositions().get("NO_VALID_EX_DATE")).isEqualTo(1); // 31-Feb-2014 does not exist
    assertThat(r.dispositions().get("EQ_QUARANTINED")).isEqualTo(2); // rights, unknown term
    assertThat(r.dispositions().get("EQ_CLASSIFIED")).isEqualTo(3); // AAA, BBB, AAA conflict
    assertThat(r.conflictingFactors()).isEqualTo(1); // AAA 1.0 against 0.5 on one date
    assertThat(r.eqBeforeDedup()).isEqualTo(9);
    assertThat(r.eqAfterDedup()).isEqualTo(7);
    assertThat(r.dispositions().values().stream().mapToInt(Integer::intValue).sum())
        .isEqualTo(r.dataRecords());
  }

  @Test
  void quotedMultilineFieldsAreReadAsOneRecord() {
    String text =
        csv(
            H,
            "\"GGG\",\"Ggg\",\"EQ\",\"Final Dividend\nRs 2.00 Per Share\",\"10\",\"01-Apr-2014\",\"-\",\"-\",\"-\"");
    Report r = reconcile(text);
    assertThat(r.dataRecords()).isEqualTo(1);
    assertThat(r.dispositions().values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);
  }

  @Test
  void strictReaderRejectsUnterminatedQuotesAndWrongHeaders() {
    assertThatThrownBy(() -> parseCsv("\"A,b\n"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unterminated");
    assertThatThrownBy(() -> reconcile("\"WRONG\"\n"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unexpected header");
  }

  @Test
  void rightsAndSchemesStayQuarantinedNotFactors() {
    String text =
        csv(
            H,
            "\"AAA\",\"Aaa\",\"EQ\",\"Scheme Of Arrangement\",\"10\",\"09-Jan-2014\",\"11-Jan-2014\",\"-\",\"-\"");
    Report r = reconcile(text);
    assertThat(r.componentCounts()).containsKey("SCHEME_OF_ARRANGEMENT/QUARANTINED");
    assertThat(r.componentCounts().keySet())
        .noneMatch(k -> k.startsWith("SPLIT/CLASSIFIED") || k.startsWith("BONUS/CLASSIFIED"));
  }

  // ---------- opt-in real file ----------

  @Test
  void stagedCorporateActionsFileReconcilesWhenRequested() throws IOException {
    String dir = System.getProperty("om27.dataDir");
    Assumptions.assumeTrue(dir != null && !dir.isBlank(), "om27.dataDir not set");
    Path csv =
        Path.of(
            dir,
            "nse-historical",
            "corporate-actions",
            "CF-CA-equities-01-01-2014-to-31-12-2019.csv");
    if (!Files.exists(csv)) {
      throw new AssertionError("om27.dataDir was set but the staged file is missing: " + csv);
    }
    byte[] bytes = Files.readAllBytes(csv);
    assertThat(sha256(bytes)).isEqualTo(PINNED_SHA256);

    Report r = reconcile(new String(bytes, StandardCharsets.UTF_8));
    assertThat(r.dataRecords()).isEqualTo(12133);
    assertThat(r.dispositions().get("DUPLICATE_EXACT")).isEqualTo(10);

    Path out = Path.of("target", "om27-ca-reconciliation.txt");
    Files.createDirectories(out.getParent());
    List<String> lines = new ArrayList<>();
    lines.add("data_records=" + r.dataRecords());
    r.dispositions().forEach((k, v) -> lines.add("disposition " + k + "=" + v));
    lines.add("eq_before_dedup=" + r.eqBeforeDedup() + " eq_after_dedup=" + r.eqAfterDedup());
    lines.add("conflicting_factor_events=" + r.conflictingFactors());
    lines.add("cash_terms_unvalidated=" + r.cashTermsUnvalidated());
    r.componentCounts().forEach((k, v) -> lines.add("component " + k + "=" + v));
    Files.write(out, lines, StandardCharsets.UTF_8);
  }

  static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
