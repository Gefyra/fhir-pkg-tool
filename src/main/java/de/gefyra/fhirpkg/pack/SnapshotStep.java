package de.gefyra.fhirpkg.pack;

/** Generates the snapshot of one StructureDefinition; implemented by the tool's snapshot engine. */
@FunctionalInterface
public interface SnapshotStep {

  /**
   * Returns {@code json} with a generated snapshot, or throws when none can be generated.
   *
   * @param label {@code <id>#<version>/<file>}, for messages
   */
  String generate(String json, String label) throws Exception;
}
