package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class AccountSettingsTest {

  private static AccountSettings base() {
    return new AccountSettings(
        "relative-strength-leaders",
        10,
        new BigDecimal("0.01"),
        new BigDecimal("0.20"),
        new BigDecimal("3.0000"),
        120,
        true,
        5);
  }

  @Test
  void listsOnlyTheFieldsThatDifferIgnoringScale() {
    AccountSettings next =
        new AccountSettings(
            "relative-strength-leaders",
            8,
            new BigDecimal("0.010000"),
            new BigDecimal("0.20"),
            new BigDecimal("2"),
            120,
            true,
            5);
    assertThat(base().changesTo(next))
        .containsExactly(
            new AccountSettings.Change("maxPositions", "10", "8"),
            new AccountSettings.Change("atrMultiple", "3", "2"));
    assertThat(base().changesTo(base())).isEmpty();
  }

  @Test
  void refusesValuesOutsideTheLimits() {
    assertThat(base().problem()).isNull();
    assertThat(
            new AccountSettings("x", 0, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, 1, true, 0)
                .problem())
        .contains("max positions");
    assertThat(
            new AccountSettings(
                    "x", 1, new BigDecimal("0.06"), BigDecimal.ONE, BigDecimal.ONE, 1, true, 0)
                .problem())
        .contains("risk per trade");
  }
}
