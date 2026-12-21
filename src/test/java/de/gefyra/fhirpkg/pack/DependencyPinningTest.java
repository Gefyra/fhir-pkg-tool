package de.gefyra.fhirpkg.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.gefyra.fhirpkg.pack.DependencyPinning.Kind;
import de.gefyra.fhirpkg.pack.DependencyPinning.Outcome;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DependencyPinningTest {

  @Test
  void classify_distinguishesExactWildcardAndOther() {
    assertEquals(Kind.EXACT, DependencyPinning.classify("1.5.2"));
    assertEquals(Kind.EXACT, DependencyPinning.classify("2022.4.20221006"));
    assertEquals(Kind.EXACT, DependencyPinning.classify("2.0.0-ballot"));
    assertEquals(Kind.WILDCARD, DependencyPinning.classify("4.0.x"));
    assertEquals(Kind.WILDCARD, DependencyPinning.classify("1.X"));
    assertEquals(Kind.WILDCARD, DependencyPinning.classify("1.*"));
    assertEquals(Kind.OTHER, DependencyPinning.classify("latest"));
    assertEquals(Kind.OTHER, DependencyPinning.classify("current"));
    assertEquals(Kind.OTHER, DependencyPinning.classify("^1.0.0"));
    assertEquals(Kind.OTHER, DependencyPinning.classify(""));
    assertEquals(Kind.OTHER, DependencyPinning.classify(null));
  }

  @Test
  void satisfies_matchesWildcardsSegmentBySegment() {
    assertTrue(DependencyPinning.satisfies("4.0.x", "4.0.3"));
    assertTrue(DependencyPinning.satisfies("1.x", "1.5.2"));
    assertFalse(DependencyPinning.satisfies("4.0.x", "4.1.0"));
    assertFalse(DependencyPinning.satisfies("4.0.x", "4.0.3-ballot"));
    assertTrue(DependencyPinning.satisfies("1.5.2", "1.5.2"));
    assertFalse(DependencyPinning.satisfies("4.0.0", "4.0.1"));
    assertNull(DependencyPinning.satisfies("latest", "1.0.0"));
    assertNull(DependencyPinning.satisfies("^1.0.0", "1.2.0"));
  }

  @Test
  void pin_replacesWildcardWithResolvedVersion() {
    DependencyPinning.Result result = DependencyPinning.pin(
        Map.of("de.example.base", "4.0.x"), Map.of("de.example.base", "4.0.3"));

    assertEquals(Map.of("de.example.base", "4.0.3"), result.dependencies());
    assertEquals(Outcome.PINNED, result.changes().get(0).outcome());
    assertTrue(result.modified());
  }

  @Test
  void pin_replacesKeywordsWithResolvedVersion() {
    DependencyPinning.Result result = DependencyPinning.pin(
        Map.of("a", "latest", "b", "current"), Map.of("a", "1.0.0", "b", "0.3.0"));

    assertEquals(Map.of("a", "1.0.0", "b", "0.3.0"), result.dependencies());
    assertEquals(2, result.withOutcome(Outcome.PINNED).size());
  }

  @Test
  void pin_keepsExactVersionThatIsPresent() {
    DependencyPinning.Result result = DependencyPinning.pin(
        Map.of("hl7.fhir.r4.core", "4.0.1"), Map.of("hl7.fhir.r4.core", "4.0.1"));

    assertEquals(Outcome.UNCHANGED, result.changes().get(0).outcome());
    assertFalse(result.modified());
  }

  @Test
  void pin_reportsExactVersionThatDiffersFromOutputAsConflictAndRewritesIt() {
    DependencyPinning.Result result = DependencyPinning.pin(
        Map.of("hl7.fhir.r4.core", "4.0.0"), Map.of("hl7.fhir.r4.core", "4.0.1"));

    DependencyPinning.Change change = result.changes().get(0);
    assertEquals(Outcome.VERSION_CONFLICT, change.outcome());
    assertEquals("4.0.1", result.dependencies().get("hl7.fhir.r4.core"));
    assertTrue(change.describe().contains("4.0.0 -> 4.0.1"), change.describe());
  }

  @Test
  void pin_reportsWildcardThatOutputDoesNotMatchAsConflict() {
    DependencyPinning.Result result =
        DependencyPinning.pin(Map.of("a", "2.x"), Map.of("a", "1.9.0"));

    assertEquals(Outcome.VERSION_CONFLICT, result.changes().get(0).outcome());
  }

  @Test
  void pin_leavesMissingDependencyAsDeclared() {
    DependencyPinning.Result result =
        DependencyPinning.pin(Map.of("not.loaded", "1.0.x"), Map.of());

    assertEquals("1.0.x", result.dependencies().get("not.loaded"));
    assertEquals(Outcome.MISSING, result.changes().get(0).outcome());
    assertFalse(result.modified());
  }

  @Test
  void pin_keepsDeclaredOrder() {
    Map<String, String> declared = new LinkedHashMap<>();
    declared.put("z", "1.x");
    declared.put("a", "2.0.0");
    declared.put("m", "3.0.x");

    DependencyPinning.Result result = DependencyPinning.pin(declared,
        Map.of("a", "2.0.0", "m", "3.0.1", "z", "1.4.0"));

    assertEquals(List.of("z", "a", "m"), List.copyOf(result.dependencies().keySet()));
  }
}
