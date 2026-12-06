package com.auratrade.evals;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.news.EvidenceTextValidation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EvidenceTextValidationTest {

  @Test
  void allFactSlotAndCitationFixturesMatchTheirStructuralLabels() throws Exception {
    JsonMapper json = JsonMapper.builder().build();
    var fixtures = Files.readAllLines(Path.of("evals/mia/fact-slots.jsonl"));
    assertThat(fixtures).hasSize(30);
    for (String line : fixtures) {
      JsonNode fixture = json.readTree(line);
      Set<String> factIds = new HashSet<>();
      fixture.path("facts").forEach(fact -> factIds.add(fact.path("id").asString()));
      Set<String> evidence = new HashSet<>();
      fixture.path("evidence").forEach(id -> evidence.add(id.asString()));
      Set<String> expected = new HashSet<>();
      fixture.path("reasons").forEach(reason -> expected.add(reason.asString()));
      var findings =
          EvidenceTextValidation.validate(fixture.path("output").asString(), factIds, evidence);
      assertThat(findings.stream().map(Enum::name).toList())
          .as(fixture.path("id").asString())
          .containsExactlyInAnyOrderElementsOf(expected);
      assertThat(findings.isEmpty()).isEqualTo("PASS".equals(fixture.path("expected").asString()));
    }
  }
}
