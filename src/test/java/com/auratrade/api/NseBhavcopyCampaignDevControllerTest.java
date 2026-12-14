package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class NseBhavcopyCampaignDevControllerTest {

  @Test
  void refusesToRunWithoutAConfiguredRoot() {
    var controller = new NseBhavcopyCampaignDevController(null, "");
    var request = new NseBhavcopyCampaignDevController.RunRequest(Set.of("INE000T00001"), 5);

    assertThat(controller.validateRun(request)).contains("not configured");
  }

  @Test
  void requiresAnIsinAllowlistWithinBounds() {
    var controller = new NseBhavcopyCampaignDevController(null, "C:/archives");

    assertThat(controller.validateRun(new NseBhavcopyCampaignDevController.RunRequest(Set.of(), 5)))
        .contains("allowlist");
    Set<String> tooMany =
        java.util.stream.IntStream.range(0, NseBhavcopyCampaignDevController.MAX_ISINS + 1)
            .mapToObj(i -> "INE000T" + String.format("%05d", i))
            .collect(java.util.stream.Collectors.toSet());
    assertThat(controller.validateRun(new NseBhavcopyCampaignDevController.RunRequest(tooMany, 5)))
        .contains("at most");
    assertThat(
            controller.validateRun(
                new NseBhavcopyCampaignDevController.RunRequest(Set.of("INE000T00001"), 5)))
        .isNull();
  }
}
