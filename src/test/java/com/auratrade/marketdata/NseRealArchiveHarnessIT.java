package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Opt-in reproducible harness for the staged real bhavcopy archives (OM-27 10787/10789). Runs only
 * with {@code -Dom27.dataDir=<folder containing nse-historical>}; it imports the four archives into
 * the throwaway Testcontainers database, checks sixteen bars, and checks a zero-row replay. The
 * archives are read from the git-ignored data folder and are never copied into the repository.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NseRealArchiveHarnessIT extends PostgresIntegrationTest {

  private static final LocalDate[] DATES = {
    LocalDate.of(2014, 3, 22),
    LocalDate.of(2015, 2, 28),
    LocalDate.of(2016, 10, 30),
    LocalDate.of(2017, 10, 19)
  };
  private static final String[] FILES = {
    "cm22MAR2014bhav.csv.zip",
    "cm28FEB2015bhav.csv.zip",
    "cm30OCT2016bhav.csv.zip",
    "cm19OCT2017bhav.csv.zip"
  };

  /** ISIN and trading symbol pairs for the control and the two cells under review. */
  private static final String[][] INSTRUMENTS = {
    {"RELIANCE", "INE002A01018"},
    {"TCS", "INE467B01029"},
    {"INFY", "INE009A01021"},
    {"ASIANPAINT", "INE021A01026"}
  };

  @Autowired JdbcClient jdbc;
  @Autowired NseBhavcopyImporter importer;

  @Test
  void importsFourArchivesOnceAndReplaysWithZeroNewRows() throws Exception {
    String dir = System.getProperty("om27.dataDir");
    Assumptions.assumeTrue(dir != null && !dir.isBlank(), "om27.dataDir not set");
    Path archives = Path.of(dir, "nse-historical", "bhavcopy-samples");
    Assumptions.assumeTrue(Files.isDirectory(archives), "staged bhavcopy folder not present");

    jdbc.sql(
            """
            truncate nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle_quality, candle,
                     instrument_provider_key, instrument restart identity cascade
            """)
        .update();
    for (String[] i : INSTRUMENTS) {
      jdbc.sql(
              """
              insert into instrument (exchange, segment, trading_symbol, series, instrument_type, name, isin,
                                      tick_size, lot_size, first_seen_on, last_seen_on)
              values ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1, '2014-01-01', '2026-12-13')
              """)
          .param("s", i[0])
          .param("isin", i[1])
          .update();
    }
    Set<String> isins =
        Set.of(INSTRUMENTS[0][1], INSTRUMENTS[1][1], INSTRUMENTS[2][1], INSTRUMENTS[3][1]);
    List<Source> sources = new java.util.ArrayList<>();
    for (int k = 0; k < FILES.length; k++) {
      Path p = archives.resolve(FILES[k]);
      sources.add(new Source(p, DATES[k], NseBhavcopyImporter.sha256Hex(Files.readAllBytes(p))));
    }

    List<FileResult> first = importer.importFiles(sources, isins);
    assertThat(first).allMatch(r -> "IMPORTED".equals(r.outcome()));
    List<FileResult> replay = importer.importFiles(sources, isins);
    assertThat(replay).allMatch(r -> r.inserted() == 0);

    Long bars =
        jdbc.sql("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'")
            .query(Long.class)
            .single();
    assertThat(bars).isEqualTo(16L);
    Long selections =
        jdbc.sql("select count(*) from nse_bhavcopy_import_selection").query(Long.class).single();
    assertThat(selections).isEqualTo(16L);
  }
}
