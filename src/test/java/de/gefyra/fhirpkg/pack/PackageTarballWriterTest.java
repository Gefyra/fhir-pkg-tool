package de.gefyra.fhirpkg.pack;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.gefyra.fhirpkg.testsupport.PackFixtures;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.utilities.npm.NpmPackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PackageTarballWriterTest {

  /** Stands in for the snapshot engine: adds a one-element snapshot. */
  static final SnapshotStep FAKE_SNAPSHOT = (json, label) -> {
    JsonObject sd = JsonParser.parseString(json).getAsJsonObject();
    sd.add("snapshot", JsonParser.parseString(
        "{\"element\":[{\"id\":\"Patient\",\"path\":\"Patient\"}]}"));
    return sd.toString();
  };

  static final SnapshotStep FAILING_SNAPSHOT = (json, label) -> {
    throw new IllegalStateException("Base StructureDefinition not found");
  };

  private static final String WITH_SNAPSHOT = PackFixtures.CORE_PATIENT
      .replace("http://hl7.org/fhir/StructureDefinition/Patient",
          "http://example.org/fhir/StructureDefinition/Shipped")
      .replace("\"id\": \"Patient\"", "\"id\": \"Shipped\"");

  @Test
  void writesCompletePackageInNpmLayout(@TempDir Path dir) throws Exception {
    NpmPackage pkg = profilesPackage(dir, "4.0.x");

    PackedPackage packed = new PackageTarballWriter(FAKE_SNAPSHOT, false)
        .write(pkg, Map.of("de.example.base", "4.0.3"), dir.resolve("out.tgz"));

    List<String> paths = List.copyOf(PackFixtures.entries(packed.file().file()).keySet());
    assertEquals(List.of(
        "package/package.json",
        "package/CodeSystem-colors.json",
        "package/StructureDefinition-DemoPatient.json",
        "package/StructureDefinition-Shipped.json",
        "package/.index.json",
        "package/example/Patient-example.json",
        "package/example/.index.json"), paths);
    assertFalse(paths.stream().anyMatch(p -> p.endsWith(".index.db")), paths.toString());
  }

  @Test
  void keepsPackageIdentityAndPinsWildcardDependency(@TempDir Path dir) throws Exception {
    NpmPackage pkg = profilesPackage(dir, "4.0.x");

    PackedPackage packed = new PackageTarballWriter(FAKE_SNAPSHOT, false)
        .write(pkg, Map.of("de.example.base", "4.0.3", "hl7.fhir.r4.core", "4.0.1"),
            dir.resolve("out.tgz"));

    JsonObject manifest = JsonParser.parseString(
        PackFixtures.entry(packed.file().file(), "package/package.json")).getAsJsonObject();
    assertEquals("de.example.profiles", manifest.get("name").getAsString());
    assertEquals("4.0.3", manifest.get("version").getAsString());
    assertEquals("4.0.3",
        manifest.getAsJsonObject("dependencies").get("de.example.base").getAsString());
    assertEquals("Example <example@example.org>", manifest.get("author").getAsString());
    assertEquals(DependencyPinning.Outcome.PINNED, packed.dependencyChanges().stream()
        .filter(c -> c.dependency().equals("de.example.base")).findFirst().orElseThrow()
        .outcome());
  }

  @Test
  void packageJsonStaysByteIdenticalWhenNothingNeedsPinning(@TempDir Path dir) throws Exception {
    NpmPackage pkg = profilesPackage(dir, "4.0.3");

    PackedPackage packed = new PackageTarballWriter(FAKE_SNAPSHOT, false)
        .write(pkg, Map.of("de.example.base", "4.0.3", "hl7.fhir.r4.core", "4.0.1"),
            dir.resolve("out.tgz"));

    assertArrayEquals(PackageFolders.packageJson(pkg),
        PackFixtures.entries(packed.file().file()).get("package/package.json"));
  }

  @Test
  void addsSnapshotsAndLeavesShippedSnapshotsAlone(@TempDir Path dir) throws Exception {
    NpmPackage pkg = profilesPackage(dir, "4.0.x");

    PackedPackage packed = new PackageTarballWriter(FAKE_SNAPSHOT, false)
        .write(pkg, Map.of(), dir.resolve("out.tgz"));

    Map<String, byte[]> entries = PackFixtures.entries(packed.file().file());
    assertTrue(ResourceInfo.read(entries.get("package/StructureDefinition-DemoPatient.json"))
        .hasSnapshot());
    assertArrayEquals(WITH_SNAPSHOT.getBytes(StandardCharsets.UTF_8),
        entries.get("package/StructureDefinition-Shipped.json"));
    assertEquals(2, packed.structureDefinitions());
    assertEquals(1, packed.snapshotsGenerated());
    assertTrue(packed.withoutSnapshot().isEmpty());
  }

  @Test
  void reportsStructureDefinitionsLeftWithoutSnapshot(@TempDir Path dir) throws Exception {
    NpmPackage pkg = profilesPackage(dir, "4.0.x");

    PackedPackage packed = new PackageTarballWriter(FAILING_SNAPSHOT, false)
        .write(pkg, Map.of(), dir.resolve("out.tgz"));

    assertEquals(List.of("de.example.profiles#4.0.3/StructureDefinition-DemoPatient.json"),
        packed.withoutSnapshot());
    assertEquals(1, packed.snapshotFailures());
  }

  @Test
  void writtenTarballLoadsWithConsistentIndex(@TempDir Path dir) throws Exception {
    NpmPackage pkg = profilesPackage(dir, "4.0.x");

    PackedPackage packed = new PackageTarballWriter(FAKE_SNAPSHOT, false)
        .write(pkg, Map.of(), dir.resolve("out.tgz"));

    try (InputStream in = Files.newInputStream(packed.file().file())) {
      NpmPackage reloaded = NpmPackage.fromPackage(in);
      assertEquals("de.example.profiles", reloaded.name());
      assertEquals("4.0.3", reloaded.version());
      assertEquals(List.of("StructureDefinition-DemoPatient.json",
              "StructureDefinition-Shipped.json"),
          reloaded.listResources("StructureDefinition").stream().sorted().toList());
      assertEquals(List.of("CodeSystem-colors.json"), reloaded.listResources("CodeSystem"));
    }
  }

  @Test
  void writeAllNamesFilesAfterIdAndVersion(@TempDir Path dir) throws Exception {
    NpmPackage profiles = profilesPackage(dir, "4.0.x");
    NpmPackage base = PackFixtures.load(dir, PackFixtures.packageJson("de.example.base", "4.0.3"),
        Map.of());

    List<PackedPackage> packed = new PackageTarballWriter(FAKE_SNAPSHOT, false)
        .writeAll(List.of(profiles, base), dir.resolve("upload"));

    assertEquals(List.of("de.example.profiles-4.0.3.tgz", "de.example.base-4.0.3.tgz"),
        packed.stream().map(p -> p.file().file().getFileName().toString()).toList());
    assertTrue(Files.isRegularFile(dir.resolve("upload").resolve("de.example.base-4.0.3.tgz")));
  }

  @Test
  void dependencyOrderPutsDependenciesFirst(@TempDir Path dir) throws Exception {
    NpmPackage profiles = profilesPackage(dir, "4.0.x");
    NpmPackage base = PackFixtures.load(dir,
        PackFixtures.packageJson("de.example.base", "4.0.3", "hl7.fhir.r4.core", "4.0.1"), Map.of());
    NpmPackage core = PackFixtures.load(dir, PackFixtures.packageJson("hl7.fhir.r4.core", "4.0.1"),
        Map.of());

    List<PackedPackage> packed = new PackageTarballWriter(FAKE_SNAPSHOT, false)
        .writeAll(List.of(profiles, base, core), dir.resolve("upload"));

    assertEquals(List.of("hl7.fhir.r4.core", "de.example.base", "de.example.profiles"),
        PackageTarballWriter.dependencyOrder(packed).stream().map(PackedPackage::name).toList());
  }

  @Test
  void renamesFilesWhoseNameTheHl7ReaderRefuses(@TempDir Path dir) throws Exception {
    // Loaded from a folder, as the package cache hands it out: the cache accepts the name.
    NpmPackage pkg = PackFixtures.loadFromFolder(dir.resolve("src"),
        PackFixtures.packageJson("de.example.guide", "1.0.0"),
        Map.of("example-implementationguide-1.x..json",
            "{\"resourceType\":\"ImplementationGuide\",\"id\":\"guide\","
                + "\"url\":\"http://example.org/fhir/ImplementationGuide/guide\"}",
            "StructureDefinition-DemoPatient.json", PackFixtures.patientProfile("DemoPatient")));

    PackedPackage packed = new PackageTarballWriter(FAKE_SNAPSHOT, false)
        .write(pkg, Map.of(), dir.resolve("out.tgz"));

    assertEquals(List.of("de.example.guide#1.0.0/package/example-implementationguide-1.x..json"
        + " -> example-implementationguide-1.x.json"), packed.renamedEntries());
    Map<String, byte[]> entries = PackFixtures.entries(packed.file().file());
    assertTrue(entries.keySet().stream().noneMatch(EntryNames::isRefused), entries.keySet().toString());
    // The HL7 reader that refused the original name accepts the tarball, and the rebuilt index
    // names the renamed file.
    try (InputStream in = Files.newInputStream(packed.file().file())) {
      NpmPackage reloaded = NpmPackage.fromPackage(in);
      assertEquals(List.of("example-implementationguide-1.x.json"),
          reloaded.listResources("ImplementationGuide"));
    }
  }

  @Test
  void renamingNeverClashesWithAnExistingName() {
    Map<String, String> names = EntryNames.forFolder(
        List.of("a..json", "a.json", "b...c..json", "plain.json"));

    assertEquals("a-2.json", names.get("a..json"));
    assertEquals("a.json", names.get("a.json"));
    assertEquals("b.c.json", names.get("b...c..json"));
    assertEquals("plain.json", names.get("plain.json"));
  }

  private static NpmPackage profilesPackage(Path dir, String baseVersion) throws Exception {
    return PackFixtures.load(dir,
        PackFixtures.packageJson("de.example.profiles", "4.0.3", "hl7.fhir.r4.core", "4.0.1",
            "de.example.base", baseVersion),
        Map.of(
            "StructureDefinition-DemoPatient.json", PackFixtures.patientProfile("DemoPatient"),
            "StructureDefinition-Shipped.json", WITH_SNAPSHOT,
            "CodeSystem-colors.json",
            PackFixtures.codeSystem("http://example.org/fhir/CodeSystem/colors", "1.0.0", "C"),
            "example/Patient-example.json", "{\"resourceType\":\"Patient\",\"id\":\"example\"}"));
  }
}
