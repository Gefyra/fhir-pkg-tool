package de.gefyra.fhirpkg.pack;

import java.util.List;

/**
 * One tarball written by a pack run.
 *
 * @param withoutSnapshot {@code <id>#<version>/<file>} of every StructureDefinition that was
 *     written without a snapshot
 * @param dependencyChanges what happened to each dependency the written package.json declares
 * @param renamedEntries {@code <original> -> <written>} for every file written under another
 *     name because the HL7 library would refuse the original one (see {@link EntryNames})
 */
public record PackedPackage(String name, String version, PackageTarball.Written file,
                            int structureDefinitions, int snapshotsGenerated,
                            int snapshotFailures, List<String> withoutSnapshot,
                            List<DependencyPinning.Change> dependencyChanges,
                            List<String> renamedEntries) {

  public String coordinate() {
    return name + "#" + version;
  }

  /** {@code <name>-<version>.tgz}, the file name {@code npm pack} would choose. */
  public static String fileName(String name, String version) {
    return safe(name) + "-" + safe(version) + ".tgz";
  }

  private static String safe(String value) {
    return value.replaceAll("[^A-Za-z0-9._-]", "_");
  }
}
