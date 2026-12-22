package com.auratrade.operations;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShadowLearningTest {
  @Test
  void heldOutObservationsCannotMoveTheWeights() {
    var p = new ShadowLearning.Policy(1, true, 1, 90, 1, 30, 20);
    List<ShadowLearning.Day> days = new ArrayList<>();
    var start = LocalDate.of(2026, 1, 1);
    for (int i = 0; i < 51; i++)
      days.add(new ShadowLearning.Day(start.plusDays(i), 10, i % 2, 0, 0, 0, 0, List.of()));
    var first = ShadowLearning.fit(days, p);
    assertThat(first.train()).isEqualTo(40);
    assertThat(first.holdout()).isEqualTo(10);
    for (int i = 41; i <= 50; i++)
      days.set(i, new ShadowLearning.Day(start.plusDays(i), 10, 0, 200, 200, 200, 200, List.of()));
    var second = ShadowLearning.fit(days, p);
    assertThat(second.weights()).containsExactly(first.weights());
    assertThat(second.candidateBrier()).isNotEqualTo(first.candidateBrier());
    assertThat(ShadowLearning.fit(days.subList(0, 12), p).state())
        .isEqualTo("INSUFFICIENT_HISTORY");
  }
}
