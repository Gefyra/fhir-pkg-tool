package de.gefyra.fhirpkg.pack;

import de.gefyra.fhirpkg.common.ExceptionSummary;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Makes sure a StructureDefinition carries a snapshot before it is packed, and checks the result
 * on the bytes that are actually written rather than trusting the generator.
 */
final class SnapshotPass {

  private final SnapshotStep step;
  private final boolean force;

  int structureDefinitions;
  int generated;
  int failed;
  final List<String> withoutSnapshot = new ArrayList<>();

  SnapshotPass(SnapshotStep step, boolean force) {
    this.step = step;
    this.force = force;
  }

  /** Returns the bytes to write for a StructureDefinition. */
  byte[] process(String label, byte[] content, ResourceInfo info) {
    structureDefinitions++;
    byte[] result = content;
    if (force || !info.hasSnapshot()) {
      try {
        String json = step.generate(new String(content, StandardCharsets.UTF_8), label);
        result = json.getBytes(StandardCharsets.UTF_8);
        generated++;
      } catch (Exception e) {
        failed++;
        System.err.printf(Locale.ROOT,
            "Snapshot generation failed for %s (%s). Keeping the resource unchanged.%n", label,
            ExceptionSummary.summarizeException(e));
      }
    }
    if (!ResourceInfo.read(result).hasSnapshot()) {
      withoutSnapshot.add(label);
    }
    return result;
  }
}
