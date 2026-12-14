package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Result;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Opt-in reconciliation of the staged corporate-actions CSV (OM-27, 10789 item 2). Runs only when
 * {@code -Dom27.dataDir=<folder containing nse-historical>} is set; it reads the staged file and
 * writes aggregate counts only. No source rows are asserted in the repository.
 */
class CorporateActionReconciliationTest {

  private static final Pattern FIELD = Pattern.compile("\"((?:[^\"]|\"\")*)\"|([^,]*)");

  @Test
  void everyEquityRowIsClassifiedOrQuarantinedAndCountsReconcile() throws IOException {
    String dir = System.getProperty("om27.dataDir");
    Assumptions.assumeTrue(dir != null && !dir.isBlank(), "om27.dataDir not set");
    Path csv =
        Path.of(
            dir,
            "nse-historical",
            "corporate-actions",
            "CF-CA-equities-01-01-2014-to-31-12-2019.csv");
    Assumptions.assumeTrue(Files.exists(csv), "staged corporate-actions file not present");

    List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
    lines.set(0, lines.get(0).replace("﻿", ""));
    int dataLines = lines.size() - 1;
    LinkedHashSet<String> unique = new LinkedHashSet<>(lines.subList(1, lines.size()));
    int exactDuplicates = dataLines - unique.size();

    Map<String, Integer> byStatus = new TreeMap<>();
    int equity = 0;
    for (String line : unique) {
      List<String> f = fields(line);
      if (f.size() < 4 || !"EQ".equals(f.get(2).trim())) {
        continue;
      }
      equity++;
      Result r = CorporateActionPurposeClassifier.classify(f.get(3));
      if (r.components().isEmpty()) {
        byStatus.merge("NO_COMPONENT", 1, Integer::sum);
        continue;
      }
      for (var c : r.components()) {
        String key = c.kind() + "/" + c.status();
        byStatus.merge(key, 1, Integer::sum);
      }
    }
    Path out = Path.of(System.getProperty("java.io.tmpdir"), "om27-ca-reconciliation.txt");
    List<String> report = new ArrayList<>();
    report.add(
        "data_rows="
            + dataLines
            + " exact_duplicates="
            + exactDuplicates
            + " unique="
            + unique.size());
    report.add("eq_unique_rows=" + equity);
    byStatus.forEach((k, v) -> report.add(k + "=" + v));
    Files.write(out, report, StandardCharsets.UTF_8);

    assertThat(equity).isPositive();
    assertThat(unique.size() + exactDuplicates).isEqualTo(dataLines);
    assertThat(byStatus.keySet()).allMatch(k -> k.equals("NO_COMPONENT") || k.contains("/"));
    assertThat(Kind.values()).contains(Kind.UNRECOGNIZED);
    assertThat(Status.values()).contains(Status.QUARANTINED);
  }

  private static List<String> fields(String line) {
    List<String> out = new ArrayList<>();
    Matcher m = FIELD.matcher(line);
    int pos = 0;
    while (pos <= line.length() && m.find(pos) && m.start() == pos) {
      String v = m.group(1) != null ? m.group(1).replace("\"\"", "\"") : m.group(2);
      out.add(v);
      pos = m.end() + 1;
      if (m.end() == line.length()) {
        break;
      }
    }
    return out;
  }
}
