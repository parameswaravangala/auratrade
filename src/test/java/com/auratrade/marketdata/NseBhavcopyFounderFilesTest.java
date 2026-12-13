package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Local, read-only check of the four founder-downloaded NSE bhavcopy ZIPs (OM-27). It runs only
 * when {@code AURATRADE_NSE_BHAVCOPY_DIR} points at the folder that holds them; otherwise it is
 * skipped. It reads the files in memory, verifies their hashes and parses the three RELIANCE, TCS
 * and INFY EQ rows. It writes nothing and commits no file contents.
 */
class NseBhavcopyFounderFilesTest {

  private static final Map<LocalDate, String[]> FILES =
      Map.of(
          LocalDate.of(2014, 3, 22),
          new String[] {
            "cm22MAR2014bhav.csv.zip",
            "a83a1b9924ccc4b2c396fca69235027fced18f210f6c009dc5f22a324f7e9410"
          },
          LocalDate.of(2015, 2, 28),
          new String[] {
            "cm28FEB2015bhav.csv.zip",
            "17741347f64e1ec11d188da503f5aa8ee48ebd45661b383e560f68519f08fb55"
          },
          LocalDate.of(2016, 10, 30),
          new String[] {
            "cm30OCT2016bhav.csv.zip",
            "c2c0d671d8d4bbc8d20dbd5e18ebcb57267c603c3db8c8c69746fc73e86c624c"
          },
          LocalDate.of(2017, 10, 19),
          new String[] {
            "cm19OCT2017bhav.csv.zip",
            "6d7e502b7abe4e3cb39d52eed41e14515bf7e09db28cf2774d6ffbdfca307d86"
          });

  private static final Set<String> ALLOWLIST =
      Set.of("INE002A01018", "INE467B01029", "INE009A01021");

  @Test
  void fourFounderArchivesHashAndParseToThreeEqRowsEach() throws IOException {
    String dir = System.getenv("AURATRADE_NSE_BHAVCOPY_DIR");
    assumeTrue(dir != null && !dir.isBlank(), "AURATRADE_NSE_BHAVCOPY_DIR not set; skipped");

    int totalRows = 0;
    for (Map.Entry<LocalDate, String[]> e : FILES.entrySet()) {
      Path path = Path.of(dir, e.getValue()[0]);
      byte[] bytes = Files.readAllBytes(path);
      assertThat(NseBhavcopyImporter.sha256Hex(bytes)).isEqualTo(e.getValue()[1]);
      NseBhavcopyParser.Parsed parsed = NseBhavcopyParser.parse(bytes, e.getKey(), ALLOWLIST);
      assertThat(parsed.rows()).hasSize(3);
      assertThat(parsed.dataRows()).isPositive();
      totalRows += parsed.rows().size();
    }
    assertThat(totalRows).isEqualTo(12);
  }
}
