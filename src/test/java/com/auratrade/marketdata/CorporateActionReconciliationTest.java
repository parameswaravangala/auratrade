package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.CorporateActionPurposeClassifier.Component;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Result;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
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
 * Corporate-action reconciliation (OM-27 10789, 10791, 10792, 10794 review).
 *
 * <p>Every data record receives exactly one disposition, and the dispositions must add up to the
 * record count. Lexical classification is separate from economic readiness: a row is clean only
 * when its factor is numeric, unique for its identity, date and kind, and not combined with other
 * economic terms on the same day. Cash dividends have no verified amount or currency, so they are
 * held as unresolved. Multi-component totals are reported separately.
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

  private static final MathContext MC = MathContext.DECIMAL128;

  /** Exclusive dispositions. Order is the reporting order. */
  static final List<String> DISPOSITIONS =
      List.of(
          "DUPLICATE_EXACT",
          "MALFORMED_FIELD_COUNT",
          "MALFORMED_IDENTITY",
          "NON_EQ_SERIES",
          "NO_VALID_EX_DATE",
          "OUT_OF_SCOPE_DATE",
          "EQ_QUARANTINED",
          "EQ_UNRESOLVED_CASH_TERMS",
          "EQ_CONFLICTING_FACTOR",
          "EQ_SAME_DAY_COMBINATION",
          "EQ_NON_FACTOR_CLASSIFIED",
          "EQ_FACTOR_CLEAN");

  record Report(
      int dataRecords,
      Map<String, Integer> dispositions,
      Map<String, Integer> componentCounts,
      Map<String, Integer> duplicatesBySeriesAndCategory,
      int eqBeforeDedup,
      int eqAfterDedup) {}

  // ---------- strict RFC 4180 reader ----------

  /**
   * Quotes, doubled quotes and embedded newlines are read as one field. Any text between a closing
   * quote and the next delimiter, newline or end of input is an error, never silently accepted.
   */
  static List<List<String>> parseCsv(String text) {
    List<List<String>> records = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean inQuotes = false;
    boolean afterQuote = false;
    boolean fieldStarted = false;
    int i = 0;
    int n = text.length();
    while (i < n) {
      char c = text.charAt(i);
      if (inQuotes) {
        if (c == '"') {
          if (i + 1 < n && text.charAt(i + 1) == '"') {
            field.append('"');
            i += 2;
          } else {
            inQuotes = false;
            afterQuote = true;
            i++;
          }
        } else {
          field.append(c);
          i++;
        }
        continue;
      }
      if (afterQuote) {
        if (c == ',') {
          row.add(field.toString());
          field.setLength(0);
          afterQuote = false;
          fieldStarted = false;
          i++;
        } else if (c == '\r' || c == '\n') {
          row.add(field.toString());
          records.add(row);
          row = new ArrayList<>();
          field.setLength(0);
          afterQuote = false;
          fieldStarted = false;
          i += (c == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') ? 2 : 1;
        } else {
          throw new IllegalArgumentException("text after a closing quote at offset " + i);
        }
        continue;
      }
      if (c == '"' && !fieldStarted) {
        inQuotes = true;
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
    if (inQuotes) {
      throw new IllegalArgumentException("unterminated quoted field");
    }
    if (afterQuote || fieldStarted || field.length() > 0 || !row.isEmpty()) {
      row.add(field.toString());
      records.add(row);
    }
    return records;
  }

  // ---------- reconciliation ----------

  private record Candidate(
      String symbol, LocalDate ex, List<String> fields, Result result, String category) {}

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
    Map<String, Integer> dupes = new TreeMap<>();
    Set<List<String>> seen = new HashSet<>();
    int eqBefore = 0;
    int eqAfter = 0;

    List<Candidate> valid = new ArrayList<>();
    for (List<String> f : data) {
      boolean eq = f.size() > 2 && "EQ".equals(f.get(2).trim());
      if (eq) {
        eqBefore++;
      }
      if (!seen.add(List.copyOf(f))) {
        disp.merge("DUPLICATE_EXACT", 1, Integer::sum);
        String cat = f.size() > 3 ? categoryOf(f.get(3)) : "UNPARSEABLE";
        dupes.merge((f.size() > 2 ? f.get(2).trim() : "?") + "/" + cat, 1, Integer::sum);
        continue;
      }
      if (f.size() != HEADER.size()) {
        disp.merge("MALFORMED_FIELD_COUNT", 1, Integer::sum);
        continue;
      }
      if (f.get(0).isBlank() || f.get(2).isBlank()) {
        disp.merge("MALFORMED_IDENTITY", 1, Integer::sum);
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
      for (Component c : r.components()) {
        components.merge(c.kind() + "/" + c.status(), 1, Integer::sum);
      }
      valid.add(new Candidate(f.get(0).trim(), ex, f, r, categoryOf(f.get(3))));
    }

    // Structural grouping by symbol and ex-date over every valid row, before any disposition.
    // This is not historical ISIN identity certification.
    Map<String, List<Candidate>> byEvent = new HashMap<>();
    for (Candidate c : valid) {
      byEvent.computeIfAbsent(c.symbol() + "|" + c.ex(), k -> new ArrayList<>()).add(c);
    }
    for (List<Candidate> group : byEvent.values()) {
      boolean multi = group.size() > 1;
      Set<BigDecimal> groupFactors = new HashSet<>();
      for (Candidate c : group) {
        groupFactors.addAll(factorsOf(c));
      }
      for (Candidate c : group) {
        String bucket;
        if (multi && isFactorBearing(c)) {
          // a factor row with any companion on the same identity and date is held: composition
          // and order are not verified, whatever the companion's own status
          bucket = groupFactors.size() > 1 ? "EQ_CONFLICTING_FACTOR" : "EQ_SAME_DAY_COMBINATION";
        } else if (c.result().components().stream()
            .anyMatch(x -> x.status() == Status.QUARANTINED)) {
          bucket = "EQ_QUARANTINED";
        } else if (c.result().components().stream().anyMatch(x -> x.kind() == Kind.DIVIDEND)) {
          bucket = "EQ_UNRESOLVED_CASH_TERMS";
        } else if (isFactorBearing(c)) {
          bucket = "EQ_FACTOR_CLEAN";
        } else {
          bucket = "EQ_NON_FACTOR_CLASSIFIED";
        }
        disp.merge(bucket, 1, Integer::sum);
      }
    }

    int total = disp.values().stream().mapToInt(Integer::intValue).sum();
    if (total != data.size()) {
      throw new IllegalStateException("dispositions " + total + " do not cover " + data.size());
    }
    return new Report(data.size(), disp, components, dupes, eqBefore, eqAfter);
  }

  static boolean isFactorBearing(Candidate c) {
    return c.result().components().stream()
        .anyMatch(x ->
            (x.kind() == Kind.BONUS || x.kind() == Kind.SPLIT)
                && x.status() == Status.CLASSIFIED
                && x.factor() != null);
  }

  static Set<BigDecimal> factorsOf(Candidate c) {
    Set<BigDecimal> out = new HashSet<>();
    for (Component x : c.result().components()) {
      if ((x.kind() == Kind.BONUS || x.kind() == Kind.SPLIT)
          && x.status() == Status.CLASSIFIED
          && x.factor() != null) {
        out.add(x.factor().stripTrailingZeros());
      }
    }
    return out;
  }

  static String categoryOf(String purpose) {
    Result r = CorporateActionPurposeClassifier.classify(purpose);
    return r.components().isEmpty() ? "UNRECOGNIZED" : r.components().get(0).kind().name();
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

  /** Factor for a stated bonus or split, exposed for tests. */
  static BigDecimal bonusFactor(int a, int b) {
    return BigDecimal.valueOf(b).divide(BigDecimal.valueOf(a + b), MC);
  }

  static BigDecimal splitFactor(int oldFv, int newFv) {
    return BigDecimal.valueOf(newFv).divide(BigDecimal.valueOf(oldFv), MC);
  }

  // ---------- synthetic tests (run on every build) ----------

  private static String csv(String... rows) {
    return String.join("\n", rows) + "\n";
  }

  private static final String H =
      "\"SYMBOL\",\"COMPANY NAME\",\"SERIES\",\"PURPOSE\",\"FACE VALUE\",\"EX-DATE\",\"RECORD DATE\",\"BOOK CLOSURE START DATE\",\"BOOK CLOSURE END DATE\"";

  private static String row(String sym, String series, String purpose, String ex) {
    return "\""
        + sym
        + "\",\""
        + sym
        + " Ltd\",\""
        + series
        + "\",\""
        + purpose
        + "\",\"10\",\""
        + ex
        + "\",\"-\",\"-\",\"-\"";
  }

  @Test
  void syntheticFixtureGetsExactlyOneDispositionPerRecord() {
    String text =
        csv(
            H,
            row("AAA", "EQ", "Bonus 1:1", "06-Feb-2014"),
            row("AAA", "EQ", "Bonus 1:1", "06-Feb-2014"), // exact duplicate
            row("BBB", "EQ", "Bonus 2:1", "06-Feb-2014"),
            row("AAA", "EQ", "Bonus 1:2", "06-Feb-2014"), // same identity/date, other ratio
            "\"CCC\",\"Ccc\",\"EQ\",\"Final Dividend\",\"10\",\"13-Mar-2014\"", // 6 fields
            row("DDD", "GS", "Interest Payment", "13-Aug-2019"),
            row("EEE", "EQ", "Rights 1:1 @ Premium Rs.11/- Per Equity Share", "10-Feb-2014"),
            row("FFF", "EQ", "Unheard of term", "01-Mar-2014"),
            row("HHH", "EQ", "Bonus 1:1", "05-Jan-2020"), // out of scope
            row("III", "EQ", "Bonus 1:1", "31-Feb-2014"), // not a real date
            row("", "EQ", "Bonus 1:1", "07-Mar-2014"), // blank identity
            row(
                "JJJ",
                "EQ",
                "Final Dividend Rs 2.00 Per Share",
                "02-Apr-2014"), // cash, unvalidated
            row("KKK", "EQ", "Annual General Meeting", "03-Apr-2014"), // non-factor
            row("LLL", "EQ", "Bonus 1:1 / Face Value Split From Rs 10/- To Rs 2/-", "04-Apr-2014"),
            "\"STAN\",\"Standard Chartered PLC\",\"DR\",\"Final Dividend\",,\"13-Mar-2014\",\"14-Mar-2014\",\"-\",\"-\"");
    Report r = reconcile(text);

    assertThat(r.dataRecords()).isEqualTo(15);
    assertThat(r.dispositions().get("DUPLICATE_EXACT")).isEqualTo(1);
    assertThat(r.dispositions().get("MALFORMED_FIELD_COUNT")).isEqualTo(1);
    assertThat(r.dispositions().get("MALFORMED_IDENTITY")).isEqualTo(1);
    assertThat(r.dispositions().get("NON_EQ_SERIES")).isEqualTo(2);
    assertThat(r.dispositions().get("OUT_OF_SCOPE_DATE")).isEqualTo(1);
    assertThat(r.dispositions().get("NO_VALID_EX_DATE")).isEqualTo(1);
    assertThat(r.dispositions().get("EQ_QUARANTINED"))
        .isEqualTo(3); // rights, unknown, combined LLL
    assertThat(r.dispositions().get("EQ_UNRESOLVED_CASH_TERMS")).isEqualTo(1); // JJJ
    assertThat(r.dispositions().get("EQ_CONFLICTING_FACTOR")).isEqualTo(2); // AAA 1:1 and AAA 1:2
    assertThat(r.dispositions().get("EQ_FACTOR_CLEAN")).isEqualTo(1); // BBB
    assertThat(r.dispositions().get("EQ_NON_FACTOR_CLASSIFIED")).isEqualTo(1); // KKK
    assertThat(r.dispositions().values().stream().mapToInt(Integer::intValue).sum())
        .isEqualTo(r.dataRecords());
    assertThat(r.duplicatesBySeriesAndCategory()).containsEntry("EQ/BONUS", 1);
  }

  @Test
  void sameDayFactorsFromDifferentRowsWithoutConflictAreHeldAsCombination() {
    String text =
        csv(
            H,
            row("AAA", "EQ", "Bonus 1:1", "06-Feb-2014"),
            row("AAA", "EQ", "Bonus 1:1 ", "06-Feb-2014"));
    Report r = reconcile(text);
    // same factor on the same identity and date, different raw rows: held, not clean
    assertThat(r.dispositions().get("EQ_SAME_DAY_COMBINATION")).isEqualTo(2);
    assertThat(r.dispositions().get("EQ_FACTOR_CLEAN")).isZero();
  }

  @Test
  void bonusWithSameDayCashTermIsHeldNotClean() {
    String text =
        csv(
            H,
            row("AAA", "EQ", "Bonus 1:1", "06-Feb-2014"),
            row("AAA", "EQ", "Final Dividend Rs 2.00 Per Share", "06-Feb-2014"));
    Report r = reconcile(text);
    assertThat(r.dispositions().get("EQ_SAME_DAY_COMBINATION")).isEqualTo(1);
    assertThat(r.dispositions().get("EQ_UNRESOLVED_CASH_TERMS")).isEqualTo(1);
    assertThat(r.dispositions().get("EQ_FACTOR_CLEAN")).isZero();
  }

  @Test
  void bonusWithSameDayRightsIsHeldNotClean() {
    String text =
        csv(
            H,
            row("AAA", "EQ", "Bonus 1:1", "06-Feb-2014"),
            row("AAA", "EQ", "Rights 1:1 @ Premium Rs.11/- Per Equity Share", "06-Feb-2014"));
    Report r = reconcile(text);
    assertThat(r.dispositions().get("EQ_SAME_DAY_COMBINATION")).isEqualTo(1);
    assertThat(r.dispositions().get("EQ_QUARANTINED")).isEqualTo(1);
    assertThat(r.dispositions().get("EQ_FACTOR_CLEAN")).isZero();
  }

  @Test
  void numericFactorsMatchTheStatedRatios() {
    assertThat(bonusFactor(1, 1)).isEqualByComparingTo("0.5");
    assertThat(bonusFactor(2, 1))
        .isEqualByComparingTo(new BigDecimal("0.3333333333333333333333333333333333"));
    assertThat(splitFactor(10, 2)).isEqualByComparingTo("0.2");
    assertThat(splitFactor(10, 1)).isEqualByComparingTo("0.1");
  }

  @Test
  void classifierFactorsAgreeWithTheExpectedNumbers() {
    Result bonus = CorporateActionPurposeClassifier.classify("Bonus 1:1");
    assertThat(bonus.components().get(0).factor()).isEqualByComparingTo("0.5");
    Result split =
        CorporateActionPurposeClassifier.classify("Face Value Split From Rs 10/- To Rs 2/-");
    assertThat(split.components().get(0).factor()).isEqualByComparingTo("0.2");
    Result dividend = CorporateActionPurposeClassifier.classify("Final Dividend Rs 2.00 Per Share");
    assertThat(dividend.components().get(0).factor()).isNull();
  }

  @Test
  void multilineQuotedFieldsAreReadAsOneRecord() {
    String text =
        csv(
            H,
            "\"GGG\",\"Ggg\",\"EQ\",\"Final Dividend\nRs 2.00 Per Share\",\"10\",\"01-Apr-2014\",\"-\",\"-\",\"-\"");
    Report r = reconcile(text);
    assertThat(r.dataRecords()).isEqualTo(1);
    assertThat(r.dispositions().get("EQ_UNRESOLVED_CASH_TERMS")).isEqualTo(1);
  }

  @Test
  void strictReaderRejectsTextAfterAClosingQuoteAndAcceptsEmptyFields() {
    assertThatThrownBy(() -> parseCsv("\"EQ\"junk,1\n"))
        .hasMessageContaining("after a closing quote");
    assertThatThrownBy(() -> parseCsv("\"AAA\"x\n")).hasMessageContaining("after a closing quote");
    assertThatThrownBy(() -> parseCsv("\"A,b\n")).hasMessageContaining("unterminated");
    assertThat(parseCsv("\"\",\"b\"\n")).containsExactly(List.of("", "b"));
    assertThat(parseCsv("a,,c\n")).containsExactly(List.of("a", "", "c"));
    assertThatThrownBy(() -> reconcile("\"WRONG\"\n")).hasMessageContaining("unexpected header");
  }

  @Test
  void blankOptInValueFailsAndMissingFolderFailsWhenTheGateIsSet() {
    String saved = System.getProperty("om27.dataDir");
    try {
      System.setProperty("om27.dataDir", "");
      assertThatThrownBy(CorporateActionReconciliationTest::stagedRoot)
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("blank");
      System.setProperty("om27.dataDir", "C:/this/folder/does/not/exist");
      assertThatThrownBy(CorporateActionReconciliationTest::stagedRoot)
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("does not exist");
    } finally {
      if (saved == null) {
        System.clearProperty("om27.dataDir");
      } else {
        System.setProperty("om27.dataDir", saved);
      }
    }
  }

  // ---------- opt-in real file ----------

  @Test
  void stagedCorporateActionsFileReconcilesWhenRequested() throws IOException {
    Path root = stagedRoot();
    Path csv =
        root.resolve(
            "nse-historical/corporate-actions/CF-CA-equities-01-01-2014-to-31-12-2019.csv");
    assertThat(csv).as("staged file when om27.dataDir is set").isRegularFile();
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
    r.duplicatesBySeriesAndCategory().forEach((k, v) -> lines.add("duplicate " + k + "=" + v));
    lines.add("eq_before_dedup=" + r.eqBeforeDedup() + " eq_after_dedup=" + r.eqAfterDedup());
    r.componentCounts().forEach((k, v) -> lines.add("component " + k + "=" + v));
    Files.write(out, lines, StandardCharsets.UTF_8);
  }

  /**
   * Opt-in gate shared with the harness: an absent property skips the test; a set but blank
   * property, or a folder that does not exist, fails it.
   */
  static Path stagedRoot() {
    String dir = System.getProperty("om27.dataDir");
    Assumptions.assumeTrue(dir != null, "om27.dataDir absent; opt-in test skipped");
    if (dir.isBlank()) {
      throw new AssertionError("om27.dataDir is set but blank");
    }
    Path root = Path.of(dir);
    if (!Files.isDirectory(root)) {
      throw new AssertionError("om27.dataDir does not exist: " + root);
    }
    return root;
  }

  static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
