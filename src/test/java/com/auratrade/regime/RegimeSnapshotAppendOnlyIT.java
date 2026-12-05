package com.auratrade.regime;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class RegimeSnapshotAppendOnlyIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;

  @Test
  void snapshotsRejectTruncate() {
    jdbc.sql("ALTER TABLE regime_snapshot ENABLE TRIGGER regime_snapshot_no_truncate").update();

    assertThatThrownBy(() -> jdbc.sql("TRUNCATE regime_snapshot").update())
        .hasMessageContaining("regime_snapshot is append-only");
  }

  @Test
  void previewsRejectTruncate() {
    jdbc.sql("ALTER TABLE regime_fill_preview ENABLE TRIGGER regime_fill_preview_no_truncate")
        .update();

    assertThatThrownBy(() -> jdbc.sql("TRUNCATE regime_fill_preview CASCADE").update())
        .hasMessageContaining("regime_fill_preview is append-only");
  }
}
