package com.auratrade;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.paperbroker.PaperTestScope;
import com.auratrade.paperbroker.PaperTradingJob;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Default-off regression (OM-27): with no paper-test properties the application runs exactly as
 * before. The scope is off, the paper job keeps its normal name and watermark, and the guard
 * refuses nothing for any account.
 */
@SpringBootTest
class PaperTestScopeDefaultIT extends PostgresIntegrationTest {

  @Autowired PaperTestScope scope;
  @Autowired PaperTradingJob job;
  @Autowired PaperScopeGuard guard;

  @Test
  void withNoScopeConfiguredEverythingRunsAsBefore() {
    assertThat(scope).isEqualTo(PaperTestScope.OFF);
    assertThat(job.name()).isEqualTo("paper-trading");
    assertThat(guard.scoped()).isFalse();
    assertThat(guard.includes(1L)).isTrue();
    assertThat(guard.includes(987654321L)).isTrue();
    // Refusals never fire while the scope is off.
    guard.refuseWhileScoped("manual buy");
    guard.refuseOutsideScope(42L, "decision");
  }
}
