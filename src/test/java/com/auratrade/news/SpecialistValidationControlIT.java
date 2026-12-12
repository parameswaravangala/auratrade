package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
class SpecialistValidationControlIT extends PostgresIntegrationTest {
  @Autowired private SpecialistValidationControl control;
  @Autowired private IntelligencePublication publication;
  @Autowired private JdbcClient jdbc;

  @Test
  @Transactional
  void storesTheOwnerDecisionAndAuditsOnlyChangesWithoutChangingPublicationMode() {
    var initial = control.setting();
    assertThat(initial.enabled()).isFalse();
    assertThat(initial.changedAt() == null).isEqualTo(initial.changedBy() == null);

    for (var mode : IntelligencePublication.Mode.values()) {
      publication.setMode(mode, "validation-fixture");
      var enabled = control.setEnabled(true, "validation-fixture");
      assertThat(enabled.enabled()).isTrue();
      assertThat(enabled.changedBy()).isEqualTo("validation-fixture");
      assertThat(enabled.changedAt()).isNotNull();
      var persisted = control.setting();
      assertThat(control.setEnabled(true, "other-owner")).isEqualTo(persisted);
      assertThat(publication.mode()).isEqualTo(mode);
      assertThat(control.setEnabled(false, "validation-fixture").enabled()).isFalse();
      assertThat(publication.mode()).isEqualTo(mode);
    }

    long changes =
        jdbc.sql(
                """
                select count(*) from audit_event
                 where actor = 'validation-fixture'
                   and action = 'AUTOMATIC_SPECIALIST_VALIDATION_CHANGED'
                """)
            .query(Long.class)
            .single();
    assertThat(changes).isEqualTo(4);
  }
}
