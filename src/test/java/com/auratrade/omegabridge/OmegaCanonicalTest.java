package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OmegaCanonicalTest {

  @Test
  void matchesThePythonRunnersCanonicalBytesExactly() {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("schema", "omega.handoff.request");
    body.put("version", "1");
    body.put("run_id", "123e4567-e89b-42d3-a456-426614174000");
    body.put("experiment", "power.required_n");
    body.put(
        "params",
        Map.of(
            "delta",
            "1.0",
            "sigma",
            "2.0",
            "alpha",
            "0.05",
            "target",
            "0.8",
            "direction",
            "upper",
            "max_n",
            "1000"));
    body.put("provenance", "SYNTHETIC");
    body.put("created_at", "2026-12-15T11:00:00Z");
    body.put("expires_at", "2026-12-15T12:30:00Z");
    body.put("key_id", "demo-integration-1");

    // Golden string produced by omega.research.handoff.canonical (Python) for the same body.
    assertThat(OmegaCanonical.of(body))
        .isEqualTo(
            "{\"created_at\":\"2026-12-15T11:00:00Z\",\"experiment\":\"power.required_n\","
                + "\"expires_at\":\"2026-12-15T12:30:00Z\",\"key_id\":\"demo-integration-1\","
                + "\"params\":{\"alpha\":\"0.05\",\"delta\":\"1.0\",\"direction\":\"upper\","
                + "\"max_n\":\"1000\",\"sigma\":\"2.0\",\"target\":\"0.8\"},\"provenance\":\"SYNTHETIC\","
                + "\"run_id\":\"123e4567-e89b-42d3-a456-426614174000\",\"schema\":\"omega.handoff.request\","
                + "\"version\":\"1\"}");
  }

  @Test
  void refusesValuesWhoseEscapingCouldDiffer() {
    assertThatThrownBy(() -> OmegaCanonical.of(Map.of("k", "a\"b")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> OmegaCanonical.of(Map.of("k", "a\\b")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> OmegaCanonical.of(Map.of("k", "caf\u00e9")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> OmegaCanonical.of(Map.of("k", 1)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
