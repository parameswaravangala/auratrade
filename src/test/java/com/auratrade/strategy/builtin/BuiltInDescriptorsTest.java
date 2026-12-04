package com.auratrade.strategy.builtin;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.strategy.Direction;
import com.auratrade.strategy.HoldingHorizon;
import com.auratrade.strategy.ParameterSpec;
import com.auratrade.strategy.RegimePolicy;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyRegistry;
import com.auratrade.strategy.TradingStyle;
import com.auratrade.strategy.UniverseScope;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The five built-ins' descriptors (ADR 0086, Issue #157 slice 1). A descriptor is fixed for its
 * version: {@code strategy-descriptors.txt} records each {@code id@version}, and this test fails if
 * an existing version's descriptor changes. A new version adds a line.
 */
class BuiltInDescriptorsTest {

  static final Path GOLDEN = Path.of("src/test/resources/golden/strategy-descriptors.txt");

  /** The same strategies as {@code selection.SelectionConfig}. */
  static final List<Strategy> BUILT_INS =
      List.of(
          new MomentumBreakout(),
          new Pullback20Ema(),
          new RelativeStrength(),
          new High52wMomentum(),
          new RelativeStrengthV2());

  @Test
  void theBuiltInsRegisterUnderTheStandardStylePolicies() {
    StrategyRegistry registry = new StrategyRegistry(BUILT_INS);
    assertThat(registry.all()).hasSize(5);
  }

  @Test
  void everyBuiltInIsALongDailySwingStrategyThatAppliesTheRegimeItself() {
    for (Strategy s : BUILT_INS) {
      var d = s.descriptor();
      assertThat(d.style()).as(s.id()).isEqualTo(TradingStyle.SWING);
      assertThat(d.defaultUniverse()).as(s.id()).isEqualTo(UniverseScope.ALL_EQ);
      assertThat(d.direction()).as(s.id()).isEqualTo(Direction.LONG);
      assertThat(d.regimePolicy()).as(s.id()).isInstanceOf(RegimePolicy.Internal.class);
      assertThat(d.horizon().unit()).as(s.id()).isEqualTo(HoldingHorizon.Unit.SESSIONS);
      assertThat(s.descriptor()).as(s.id() + " returns the same descriptor").isSameAs(d);
    }
  }

  @Test
  void theHorizonsAreTheVerifiedIntendedRangesWithinEachHoldingLimit() {
    Map<String, String> expected = new LinkedHashMap<>();
    expected.put("momentum-breakout", "3-15 SESSIONS");
    expected.put("pullback-20ema", "3-12 SESSIONS");
    expected.put("relative-strength", "5-20 SESSIONS");
    expected.put("high-52w-momentum", "5-20 SESSIONS");
    expected.put("relative-strength-v2", "60-120 SESSIONS");
    for (Strategy s : BUILT_INS) {
      HoldingHorizon h = s.descriptor().horizon();
      assertThat(h.toString()).as(s.id()).isEqualTo(expected.get(s.id()));
      ParameterSpec maxHold =
          s.parameterSchema().specs().stream()
              .filter(p -> p.name().equals("maxHold"))
              .findFirst()
              .orElseThrow();
      assertThat(BigDecimal.valueOf(h.min())).as(s.id()).isGreaterThanOrEqualTo(maxHold.min());
      assertThat(BigDecimal.valueOf(h.max())).as(s.id()).isLessThanOrEqualTo(maxHold.max());
    }
  }

  @Test
  void aVersionsDescriptorNeverChanges() throws IOException {
    Map<String, String> recorded = new LinkedHashMap<>();
    for (String line : Files.readAllLines(GOLDEN, StandardCharsets.UTF_8)) {
      if (line.isBlank() || line.startsWith("#")) {
        continue;
      }
      int space = line.indexOf(' ');
      recorded.put(line.substring(0, space), line.substring(space + 1));
    }
    for (Strategy s : BUILT_INS) {
      String ref = s.id() + "@" + s.version();
      assertThat(recorded)
          .as(ref + " is new: add its descriptor line to " + GOLDEN)
          .containsKey(ref);
      assertThat(s.descriptor().toString())
          .as(ref + ": a version's descriptor is fixed; change the version instead")
          .isEqualTo(recorded.get(ref));
    }
  }
}
