package com.auratrade.platform.externalfetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.platform.externalfetch.ExternalFetchGate.ExternalFetchDisabled;
import org.junit.jupiter.api.Test;

class ExternalFetchGateTest {

  @Test
  void disabledRefusesWithTheSettingNamed() {
    ExternalFetchGate gate = new ExternalFetchGate(false);
    assertThat(gate.enabled()).isFalse();
    assertThatThrownBy(() -> gate.require("Upstox news"))
        .isInstanceOf(ExternalFetchDisabled.class)
        .hasMessageContaining("Upstox news")
        .hasMessageContaining("auratrade.external-fetch.enabled=false");
  }

  @Test
  void enabledLetsTheFetchProceed() {
    ExternalFetchGate gate = new ExternalFetchGate(true);
    assertThat(gate.enabled()).isTrue();
    gate.require("Upstox news");
  }
}
