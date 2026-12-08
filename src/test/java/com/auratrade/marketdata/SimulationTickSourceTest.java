package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SimulationTickSourceTest {
  private static final Instant START = Instant.parse("2026-12-08T04:00:00Z");

  @Test
  void breakoutProducesOrderedObservations() {
    var source =
        new SimulationTickSource(7, 100, START, SimulationTickSource.Scenario.BREAKOUT);
    var first = source.next();
    var second = source.next();
    assertThat(first.providerKey()).isEqualTo("SIMULATION:7");
    assertThat(first.lastPrice()).isEqualTo(100);
    assertThat(second.lastPrice()).isGreaterThan(first.lastPrice());
    assertThat(second.eventTime()).isEqualTo(START.plusSeconds(1));
    assertThat(second.cumulativeVolume()).isGreaterThan(first.cumulativeVolume());
  }

  @Test
  void breakdownAndVolumeSpikeAreDeterministic() {
    var down =
        new SimulationTickSource(7, 100, START, SimulationTickSource.Scenario.BREAKDOWN);
    var volume =
        new SimulationTickSource(7, 100, START, SimulationTickSource.Scenario.VOLUME_SPIKE);
    for (int i = 0; i < 30; i++) {
      down.next();
      volume.next();
    }
    assertThat(down.next().lastPrice()).isLessThan(100);
    assertThat(volume.next().cumulativeVolume()).isEqualTo(8000L);
  }

  @Test
  void breakoutScenarioExercisesActualSignalEngine() {
    var source =
        new SimulationTickSource(7, 100, START, SimulationTickSource.Scenario.BREAKOUT);
    var candles = new IntradayCandleAggregator();
    List<IntradaySignal> signals = new ArrayList<>();
    var engine =
        new IntradaySignalEngine(event -> {
          if (event instanceof IntradaySignal signal) signals.add(signal);
        });
    for (int i = 0; i <= 1020; i++) {
      candles.onTick(source.next()).forEach(engine::onCandle);
    }
    assertThat(signals)
        .filteredOn(signal -> signal.type() == IntradaySignal.Type.OPENING_RANGE_BREAKOUT)
        .hasSize(1);
  }

  @Test
  void invalidBaselineIsRejected() {
    assertThatThrownBy(
            () -> new SimulationTickSource(7, 0, START, SimulationTickSource.Scenario.SIDEWAYS))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
