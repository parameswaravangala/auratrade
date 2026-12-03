package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.selection.DiscoveryScorer;
import java.util.List;
import org.junit.jupiter.api.Test;

class TagEvidenceTest {

  @Test
  void theRecordedStudyCoversEveryDiscoveryTagAndTheControl() {
    var evidence = TagEvidence.load("overview/discovery-tag-evidence.csv");

    assertThat(evidence.tags().keySet())
        .containsExactlyInAnyOrderElementsOf(DiscoveryScorer.PATTERN_RULES.keySet());
    assertThat(evidence.control().tag()).isEqualTo(TagEvidence.CONTROL);
    assertThat(evidence.study().horizonSessions()).isEqualTo(20);
    assertThat(evidence.study().reference()).startsWith("docs/research/");
  }

  static final List<String> SYNTHETIC =
      List.of(
          "# study: Synthetic",
          "# period: 2020-01-01 to 2020-12-31",
          "# horizon-sessions: 20",
          "# measure: beat the benchmark",
          "# reference: docs/research/x.md",
          "tag,hitRatePct,meanExcessPct,medianExcessPct,samples",
          "all-eligible,45.0,0.1,-0.5,1000",
          "alpha,52.5,1.0,0.2,100",
          "beta,40.0,-1.0,-2.0,50");

  @Test
  void parsesTheControlApartFromTheTags() {
    var evidence = TagEvidence.parse(SYNTHETIC);

    assertThat(evidence.control().hitRatePct()).isEqualByComparingTo("45.0");
    assertThat(evidence.tags()).containsOnlyKeys("alpha", "beta");
    assertThat(evidence.of("alpha").orElseThrow().samples()).isEqualTo(100);
    assertThat(evidence.of("gamma")).isEmpty();
  }

  @Test
  void aFileWithoutAControlOrStudyFailsInsteadOfShowingPartialEvidence() {
    assertThatThrownBy(
            () -> TagEvidence.parse(SYNTHETIC.stream().filter(l -> !l.startsWith("all-")).toList()))
        .hasMessageContaining("control");
    assertThatThrownBy(
            () -> TagEvidence.parse(SYNTHETIC.stream().filter(l -> !l.contains("study")).toList()))
        .hasMessageContaining("study");
  }
}
