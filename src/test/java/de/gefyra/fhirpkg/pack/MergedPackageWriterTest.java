package de.gefyra.fhirpkg.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.gefyra.fhirpkg.testsupport.PackFixtures;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.utilities.npm.NpmPackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MergedPackageWriterTest {

  private static final MergeIdentity IDENTITY = new MergeIdentity("example.bundle", "1.0.0");
  private static final String CS_URL = "http://example.org/fhir/CodeSystem/colors";

  @Test
  void writesOnePackageUnderItsOwnIdentityDependingOnlyOnCore(@TempDir Path dir)
      throws Exception {
    MergedPackageWriter.Result result = writer().write(closure(dir), IDENTITY,
        "hl7.fhir.r4.core", "4.0.1", "4.0.1", dir.resolve("out"));

    Path tgz = result.written().file().file();
    assertEquals("example.bundle-1.0.0.tgz", tgz.getFileName().toString());
    JsonObject manifest = JsonParser.parseString(PackFixtures.entry(tgz, "package/package.json"))
        .getAsJsonObject();
    assertEquals("example.bundle", manifest.get("name").getAsString());
    assertEquals("1.0.0", manifest.get("version").getAsString());
    assertEquals(Map.of("hl7.fhir.r4.core", "4.0.1"),
        PackageJson.dependencies(PackFixtures.entries(tgz).get("package/package.json")));
    assertEquals(List.of("de.example.profiles#4.0.3", "de.example.base#4.0.3"),
        result.sources());
    assertEquals(List.of("hl7.fhir.r4.core#4.0.1"), result.excluded());
  }

  @Test
  void recordsMergedPackagesInManifestFile(@TempDir Path dir) throws Exception {
    MergedPackageWriter.Result result = writer().write(closure(dir), IDENTITY,
        "hl7.fhir.r4.core", "4.0.1", "4.0.1", dir.resolve("out"));

    JsonObject manifest = JsonParser.parseString(PackFixtures.entry(result.written().file().file(),
        "package/other/merged-packages.json")).getAsJsonObject();
    assertEquals("[\"de.example.profiles#4.0.3\",\"de.example.base#4.0.3\"]",
        manifest.get("mergedPackages").toString());
    assertEquals("example.bundle#1.0.0", manifest.get("package").getAsString());
  }

  @Test
  void mergesResourcesOfAllNonCorePackagesWithSnapshots(@TempDir Path dir) throws Exception {
    MergedPackageWriter.Result result = writer().write(closure(dir), IDENTITY,
        "hl7.fhir.r4.core", "4.0.1", "4.0.1", dir.resolve("out"));

    try (InputStream in = Files.newInputStream(result.written().file().file())) {
      NpmPackage merged = NpmPackage.fromPackage(in);
      assertEquals(List.of("StructureDefinition-BasePatient.json",
              "StructureDefinition-DemoPatient.json"),
          merged.listResources("StructureDefinition").stream().sorted().toList());
      assertEquals(List.of("CodeSystem-colors.json"), merged.listResources("CodeSystem"));
      for (String sd : merged.listResources("StructureDefinition")) {
        assertTrue(ResourceInfo.read(merged.load("package", sd).readAllBytes()).hasSnapshot(), sd);
      }
    }
    assertTrue(result.written().withoutSnapshot().isEmpty());
    assertFalse(PackFixtures.entries(result.written().file().file()).keySet().stream()
        .anyMatch(p -> p.contains("CORE")), "core content must not be merged");
  }

  @Test
  void writesIdenticalDuplicatesOnce(@TempDir Path dir) throws Exception {
    // Same CodeSystem in both packages, differing only in narrative.
    String copy = PackFixtures.codeSystem(CS_URL, "1.0.0", "Colors")
        .replace("\"status\"", "\"text\": {\"status\": \"generated\", \"div\": \"<div/>\"}, \"status\"");
    List<NpmPackage> closure = List.of(
        PackFixtures.load(dir, PackFixtures.packageJson("a.pkg", "1.0.0"),
            Map.of("CodeSystem-colors.json", PackFixtures.codeSystem(CS_URL, "1.0.0", "Colors"))),
        PackFixtures.load(dir, PackFixtures.packageJson("b.pkg", "1.0.0"),
            Map.of("CodeSystem-colors.json", copy)));

    MergedPackageWriter.Result result = writer().write(closure, IDENTITY, "hl7.fhir.r4.core",
        "4.0.1", "4.0.1", dir.resolve("out"));

    assertEquals(List.of(new MergedPackageWriter.Duplicate(CS_URL,
            List.of("b.pkg#1.0.0/CodeSystem-colors.json (same as a.pkg#1.0.0/CodeSystem-colors.json)"))),
        result.duplicates());
    assertTrue(result.renamed().isEmpty());
    assertEquals(List.of("package/package.json", "package/CodeSystem-colors.json",
            "package/.index.json", "package/other/merged-packages.json",
            "package/other/.index.json"),
        List.copyOf(PackFixtures.entries(result.written().file().file()).keySet()));
  }

  @Test
  void failsWithoutWritingWhenSameCanonicalAndVersionDiffer(@TempDir Path dir)
      throws Exception {
    List<NpmPackage> closure = List.of(
        PackFixtures.load(dir, PackFixtures.packageJson("a.pkg", "1.0.0"),
            Map.of("CodeSystem-colors.json", PackFixtures.codeSystem(CS_URL, "1.0.0", "Colors"))),
        PackFixtures.load(dir, PackFixtures.packageJson("b.pkg", "1.0.0"),
            Map.of("CodeSystem-colours.json", PackFixtures.codeSystem(CS_URL, "1.0.0", "Colours"))));

    MergedPackageWriter.Result result = writer().write(closure, IDENTITY, "hl7.fhir.r4.core",
        "4.0.1", "4.0.1", dir.resolve("out"));

    assertNull(result.written());
    assertEquals(1, result.conflicts().size());
    assertEquals(CS_URL, result.conflicts().get(0).url());
    assertEquals(List.of("a.pkg#1.0.0/CodeSystem-colors.json (version 1.0.0)",
        "b.pkg#1.0.0/CodeSystem-colours.json (version 1.0.0)"),
        result.conflicts().get(0).occurrences());
    assertFalse(Files.exists(dir.resolve("out").resolve("example.bundle-1.0.0.tgz")));
  }

  @Test
  void keepsAllVersionsOfACanonicalAndReportsThem(@TempDir Path dir) throws Exception {
    List<NpmPackage> closure = List.of(
        PackFixtures.load(dir, PackFixtures.packageJson("a.pkg", "1.0.0"),
            Map.of("CodeSystem-colors.json", PackFixtures.codeSystem(CS_URL, "1.0.0", "Colors"))),
        PackFixtures.load(dir, PackFixtures.packageJson("b.pkg", "1.0.0"),
            Map.of("CodeSystem-colours.json", PackFixtures.codeSystem(CS_URL, "2.0.0", "Colours"))));

    MergedPackageWriter.Result result = writer().write(closure, IDENTITY, "hl7.fhir.r4.core",
        "4.0.1", "4.0.1", dir.resolve("out"));

    assertTrue(result.conflicts().isEmpty());
    assertEquals(1, result.differentVersions().size());
    Map<String, byte[]> entries = PackFixtures.entries(result.written().file().file());
    assertTrue(entries.containsKey("package/CodeSystem-colors.json"));
    assertTrue(entries.containsKey("package/CodeSystem-colours.json"));
  }

  @Test
  void keepsCopiesWithinOneSourcePackageAsTheyAre(@TempDir Path dir) throws Exception {
    // Seen in real terminology packages: one package, one URL, two versions.
    List<NpmPackage> closure = List.of(
        PackFixtures.load(dir, PackFixtures.packageJson("a.pkg", "1.0.0"),
            Map.of("CodeSystem-old.json", PackFixtures.codeSystem(CS_URL, "1.0.0", "Old"),
                "CodeSystem-new.json", PackFixtures.codeSystem(CS_URL, "1.0.0", "New"))));

    MergedPackageWriter.Result result = writer().write(closure, IDENTITY, "hl7.fhir.r4.core",
        "4.0.1", "4.0.1", dir.resolve("out"));

    assertTrue(result.conflicts().isEmpty());
    assertTrue(result.differentVersions().isEmpty());
    assertTrue(result.duplicates().isEmpty());
    Map<String, byte[]> entries = PackFixtures.entries(result.written().file().file());
    assertTrue(entries.containsKey("package/CodeSystem-old.json"));
    assertTrue(entries.containsKey("package/CodeSystem-new.json"));
  }

  @Test
  void renamesDifferentResourcesThatShareAFileName(@TempDir Path dir) throws Exception {
    List<NpmPackage> closure = List.of(
        PackFixtures.load(dir, PackFixtures.packageJson("a.pkg", "1.0.0"),
            Map.of("CodeSystem-colors.json", PackFixtures.codeSystem(CS_URL, "1.0.0", "A"))),
        PackFixtures.load(dir, PackFixtures.packageJson("b.pkg", "1.0.0"),
            Map.of("CodeSystem-colors.json",
                PackFixtures.codeSystem("http://example.org/other/CodeSystem/colors", "1.0.0",
                    "B"))));

    MergedPackageWriter.Result result = writer().write(closure, IDENTITY, "hl7.fhir.r4.core",
        "4.0.1", "4.0.1", dir.resolve("out"));

    assertEquals(List.of("b.pkg#1.0.0/CodeSystem-colors.json -> b.pkg-CodeSystem-colors.json"),
        result.renamed());
    assertTrue(PackFixtures.entries(result.written().file().file())
        .containsKey("package/b.pkg-CodeSystem-colors.json"));
  }

  @Test
  void renamesFilesWhoseNameTheHl7ReaderRefuses(@TempDir Path dir) throws Exception {
    List<NpmPackage> closure = List.of(PackFixtures.loadFromFolder(dir.resolve("a"),
        PackFixtures.packageJson("a.pkg", "1.0.0"),
        Map.of("CodeSystem-colors-1.x..json", PackFixtures.codeSystem(CS_URL, "1.0.0", "A"))));

    MergedPackageWriter.Result result = writer().write(closure, IDENTITY, "hl7.fhir.r4.core",
        "4.0.1", "4.0.1", dir.resolve("out"));

    assertEquals(List.of("a.pkg#1.0.0/CodeSystem-colors-1.x..json -> CodeSystem-colors-1.x.json"),
        result.written().renamedEntries());
    try (InputStream in = Files.newInputStream(result.written().file().file())) {
      assertEquals(List.of("CodeSystem-colors-1.x.json"),
          NpmPackage.fromPackage(in).listResources("CodeSystem"));
    }
  }

  @Test
  void refusesIdentityOfAPackageInTheClosure(@TempDir Path dir) throws Exception {
    List<NpmPackage> closure = closure(dir);
    MergeIdentity reused = new MergeIdentity("de.example.base", "9.9.9");

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> writer().write(closure, reused, "hl7.fhir.r4.core", "4.0.1", "4.0.1",
            dir.resolve("out")));
    assertTrue(e.getMessage().contains("de.example.base#4.0.3"), e.getMessage());
  }

  @Test
  void reportsDependencyVersionsTheClosureDidNotHonour(@TempDir Path dir) throws Exception {
    List<NpmPackage> closure = List.of(
        PackFixtures.load(dir, PackFixtures.packageJson("a.pkg", "1.0.0", "b.pkg", "1.0.0"),
            Map.of()),
        PackFixtures.load(dir, PackFixtures.packageJson("b.pkg", "1.1.0"), Map.of()));

    MergedPackageWriter.Result result = writer().write(closure, IDENTITY, "hl7.fhir.r4.core",
        "4.0.1", "4.0.1", dir.resolve("out"));

    assertEquals(1, result.versionConflicts().size());
    assertTrue(result.versionConflicts().get(0).startsWith("a.pkg#1.0.0: dependency b.pkg 1.0.0 -> 1.1.0"),
        result.versionConflicts().get(0));
  }

  @Test
  void parsesIdentityAndRejectsIncompleteOnes() {
    assertEquals(new MergeIdentity("example.bundle", "1.0.0"),
        MergeIdentity.parse("example.bundle@1.0.0"));
    assertThrows(IllegalArgumentException.class, () -> MergeIdentity.parse("example.bundle"));
    assertThrows(IllegalArgumentException.class, () -> MergeIdentity.parse("example.bundle@"));
    assertThrows(IllegalArgumentException.class, () -> MergeIdentity.parse("@1.0.0"));
    assertThrows(IllegalArgumentException.class, () -> MergeIdentity.parse("Bad Name@1.0.0"));
  }

  private static MergedPackageWriter writer() {
    return new MergedPackageWriter(PackageTarballWriterTest.FAKE_SNAPSHOT, false, "test");
  }

  private static List<NpmPackage> closure(Path dir) throws Exception {
    return List.of(
        PackFixtures.load(dir,
            PackFixtures.packageJson("de.example.profiles", "4.0.3", "hl7.fhir.r4.core", "4.0.1",
                "de.example.base", "4.0.x"),
            Map.of("StructureDefinition-DemoPatient.json",
                PackFixtures.patientProfile("DemoPatient"),
                "example/Patient-example.json",
                "{\"resourceType\":\"Patient\",\"id\":\"example\"}")),
        PackFixtures.load(dir,
            PackFixtures.packageJson("de.example.base", "4.0.3", "hl7.fhir.r4.core", "4.0.1"),
            Map.of("StructureDefinition-BasePatient.json",
                PackFixtures.patientProfile("BasePatient"),
                "CodeSystem-colors.json", PackFixtures.codeSystem(CS_URL, "1.0.0", "Colors"))),
        PackFixtures.load(dir, PackFixtures.packageJson("hl7.fhir.r4.core", "4.0.1"),
            Map.of("StructureDefinition-CORE.json", PackFixtures.CORE_PATIENT)));
  }
}
