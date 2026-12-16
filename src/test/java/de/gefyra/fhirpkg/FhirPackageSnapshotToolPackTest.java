package de.gefyra.fhirpkg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.gefyra.fhirpkg.cache.PackageLoadingSupport;
import de.gefyra.fhirpkg.pack.PackageJson;
import de.gefyra.fhirpkg.pack.ResourceInfo;
import de.gefyra.fhirpkg.testsupport.PackFixtures;
import de.gefyra.fhirpkg.testsupport.TestPackageTarball;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.hl7.fhir.utilities.npm.FilesystemPackageCacheManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end runs of {@code --pack} without network access: the closure is built from local
 * tarballs and a package that is already in the cache, with a synthetic stand-in for the R4 core
 * package as snapshot context.
 */
class FhirPackageSnapshotToolPackTest {

  @Test
  void pack_writesOneTarballPerPackageWithPinnedDependenciesAndSnapshots(@TempDir Path tmp)
      throws Exception {
    FhirPackageSnapshotTool tool = tool(tmp, rootPackage(tmp, "de.example.base", "1.0.x"));

    int exit = tool.call();

    assertEquals(0, exit);
    Path upload = tmp.resolve("upload");
    assertEquals(List.of("de.example.base-1.0.3.tgz", "de.example.profiles-2.0.0.tgz",
        "hl7.fhir.r4.core-4.0.1.tgz"), list(upload));
    Path root = upload.resolve("de.example.profiles-2.0.0.tgz");
    assertEquals(Map.of("hl7.fhir.r4.core", "4.0.1", "de.example.base", "1.0.3"),
        PackageJson.dependencies(PackFixtures.entries(root).get("package/package.json")));
    assertTrue(ResourceInfo.read(PackFixtures.entries(root)
        .get("package/StructureDefinition-DemoPatient.json")).hasSnapshot());
    assertTrue(ResourceInfo.read(PackFixtures.entries(upload.resolve("de.example.base-1.0.3.tgz"))
        .get("package/StructureDefinition-BasePatient.json")).hasSnapshot());
  }

  @Test
  void pack_doesNotWritePackageFoldersIntoTheCache(@TempDir Path tmp) throws Exception {
    FhirPackageSnapshotTool tool = tool(tmp, rootPackage(tmp, "de.example.base", "1.0.x"));

    tool.call();

    // The cached copy is left as installed: no snapshot was written back into it.
    String cached = Files.readString(tmp.resolve("cache").resolve("de.example.profiles#2.0.0")
        .resolve("package").resolve("StructureDefinition-DemoPatient.json"));
    assertFalse(cached.contains("\"snapshot\""));
  }

  @Test
  void defaultMode_isUnchangedWithoutPack(@TempDir Path tmp) throws Exception {
    FhirPackageSnapshotTool tool = tool(tmp, rootPackage(tmp, "de.example.base", "1.0.x"));
    tool.packDir = null;

    int exit = tool.call();

    assertEquals(0, exit);
    Path pkgDir = tmp.resolve("cache").resolve("de.example.profiles#2.0.0").resolve("package");
    assertTrue(Files.readString(pkgDir.resolve("StructureDefinition-DemoPatient.json"))
        .contains("\"snapshot\""));
    assertEquals("1.0.x", PackageJson.dependencies(
        Files.readAllBytes(pkgDir.resolve("package.json"))).get("de.example.base"));
    assertFalse(Files.exists(tmp.resolve("upload")));
    try (Stream<Path> files = Files.walk(tmp.resolve("cache"))) {
      assertFalse(files.anyMatch(p -> p.toString().endsWith(".tgz")));
    }
  }

  @Test
  void pack_mergeAs_writesOneSelfContainedPackage(@TempDir Path tmp) throws Exception {
    FhirPackageSnapshotTool tool = tool(tmp, rootPackage(tmp, "de.example.base", "1.0.x"));
    tool.mergeAs = "example.validation.bundle@1.0.0";

    int exit = tool.call();

    assertEquals(0, exit);
    assertEquals(List.of("example.validation.bundle-1.0.0.tgz"), list(tmp.resolve("upload")));
    Map<String, byte[]> entries =
        PackFixtures.entries(tmp.resolve("upload").resolve("example.validation.bundle-1.0.0.tgz"));
    assertEquals(Map.of("hl7.fhir.r4.core", "4.0.1"),
        PackageJson.dependencies(entries.get("package/package.json")));
    assertTrue(ResourceInfo.read(entries.get("package/StructureDefinition-DemoPatient.json"))
        .hasSnapshot());
    assertTrue(ResourceInfo.read(entries.get("package/StructureDefinition-BasePatient.json"))
        .hasSnapshot());
    assertFalse(entries.containsKey("package/StructureDefinition-Patient.json"),
        "the core package is a dependency, not merged");
  }

  @Test
  void pack_mergeAs_failsForTheIdOfASourcePackage(@TempDir Path tmp) throws Exception {
    FhirPackageSnapshotTool tool = tool(tmp, rootPackage(tmp, "de.example.base", "1.0.x"));
    tool.mergeAs = "de.example.base@9.0.0";

    assertEquals(2, tool.call());
    assertFalse(Files.exists(tmp.resolve("upload").resolve("de.example.base-9.0.0.tgz")));
  }

  @Test
  void pack_failsWithExitCodeSixWhenAStructureDefinitionEndsUpWithoutSnapshot(@TempDir Path tmp)
      throws Exception {
    Path root = writePackage(tmp, PackFixtures.packageJson("de.example.profiles", "2.0.0",
            "hl7.fhir.r4.core", "4.0.1"),
        Map.of("StructureDefinition-Broken.json", PackFixtures.unbuildableProfile("Broken")));
    FhirPackageSnapshotTool tool = tool(tmp, root);

    String err = captureStderr(tool::call, 6);

    assertTrue(err.contains("de.example.profiles#2.0.0/StructureDefinition-Broken.json"), err);
    // The tarball is still written, so the failing definition can be inspected.
    assertTrue(Files.exists(tmp.resolve("upload").resolve("de.example.profiles-2.0.0.tgz")));
  }

  @Test
  void pack_exitsZeroForMissingSnapshotsWhenIgnored(@TempDir Path tmp) throws Exception {
    Path root = writePackage(tmp, PackFixtures.packageJson("de.example.profiles", "2.0.0",
            "hl7.fhir.r4.core", "4.0.1"),
        Map.of("StructureDefinition-Broken.json", PackFixtures.unbuildableProfile("Broken")));
    FhirPackageSnapshotTool tool = tool(tmp, root);
    tool.ignoreSnapshotErrors = true;

    assertEquals(0, tool.call());
  }

  @Test
  void pack_warnsWhenTheClosureHoldsAnotherVersionThanDeclared(@TempDir Path tmp)
      throws Exception {
    // The root asks for exactly 1.0.1, but the cache resolution gives 1.0.3 to the first package
    // that asked for de.example.base; one version per package id ends up in the output.
    Path other = writePackage(tmp, PackFixtures.packageJson("de.example.other", "1.0.0",
        "hl7.fhir.r4.core", "4.0.1", "de.example.base", "1.0.1"), Map.of());
    FhirPackageSnapshotTool tool = tool(tmp, rootPackage(tmp, "de.example.base", "1.0.x"));
    tool.packageFiles = new ArrayList<>(tool.packageFiles);
    tool.packageFiles.add(other);

    String err = captureStderr(tool::call, 0);

    assertTrue(err.contains("de.example.other#1.0.0: dependency de.example.base 1.0.1 -> 1.0.3"),
        err);
    assertEquals("1.0.3", PackageJson.dependencies(PackFixtures.entries(
            tmp.resolve("upload").resolve("de.example.other-1.0.0.tgz")).get("package/package.json"))
        .get("de.example.base"));
  }

  @Test
  void pack_failsWithExitCodeSevenWhenADependencyIsNotPartOfTheOutput(@TempDir Path tmp)
      throws Exception {
    // A dependency the tool never loads (a known broken package id), so no network is involved.
    FhirPackageSnapshotTool tool =
        tool(tmp, rootPackage(tmp, "hl7.fhir.extensions.r5", "4.0.1"));

    String err = captureStderr(tool::call, 7);

    assertTrue(err.contains("hl7.fhir.extensions.r5 4.0.1 (not part of the output)"), err);
  }

  @Test
  void pack_onlyWarnsAboutMissingDependenciesWithSkipDeps(@TempDir Path tmp) throws Exception {
    FhirPackageSnapshotTool tool = tool(tmp, rootPackage(tmp, "de.example.base", "1.0.x"));
    tool.skipDependencies = true;

    String err = captureStderr(tool::call, 0);

    assertTrue(err.contains("de.example.base 1.0.x (not part of the output)"), err);
    assertEquals(List.of("de.example.profiles-2.0.0.tgz", "hl7.fhir.r4.core-4.0.1.tgz"),
        list(tmp.resolve("upload")));
  }

  @Test
  void packOptions_rejectInvalidCombinationsWithExitCodeTwo(@TempDir Path tmp) throws Exception {
    FhirPackageSnapshotTool mergeWithoutPack = new FhirPackageSnapshotTool();
    mergeWithoutPack.outDir = tmp.resolve("a");
    mergeWithoutPack.mergeAs = "example.bundle@1.0.0";
    assertEquals(2, mergeWithoutPack.call());

    FhirPackageSnapshotTool withProfiles = new FhirPackageSnapshotTool();
    withProfiles.outDir = tmp.resolve("b");
    withProfiles.packDir = tmp.resolve("upload");
    withProfiles.profilesDir = Files.createDirectories(tmp.resolve("profiles"));
    assertEquals(2, withProfiles.call());

    FhirPackageSnapshotTool noVersion = new FhirPackageSnapshotTool();
    noVersion.outDir = tmp.resolve("c");
    noVersion.packDir = tmp.resolve("upload");
    noVersion.mergeAs = "example.bundle";
    assertEquals(2, noVersion.call());

    FhirPackageSnapshotTool reachableWithoutMerge = new FhirPackageSnapshotTool();
    reachableWithoutMerge.outDir = tmp.resolve("d");
    reachableWithoutMerge.packDir = tmp.resolve("upload");
    reachableWithoutMerge.mergeReachableOnly = true;
    assertEquals(2, reachableWithoutMerge.call());
  }

  @Test
  void pack_mergeReachableOnly_leavesOutWhatTheRequestedPackagesDoNotReference(@TempDir Path tmp)
      throws Exception {
    // The root's profile derives from core Patient only, so nothing of de.example.base is needed.
    FhirPackageSnapshotTool tool = tool(tmp, rootPackage(tmp, "de.example.base", "1.0.x"));
    tool.mergeAs = "example.validation.bundle@1.0.0";
    tool.mergeReachableOnly = true;

    assertEquals(0, tool.call());

    Map<String, byte[]> entries =
        PackFixtures.entries(tmp.resolve("upload").resolve("example.validation.bundle-1.0.0.tgz"));
    assertTrue(entries.containsKey("package/StructureDefinition-DemoPatient.json"));
    assertFalse(entries.containsKey("package/StructureDefinition-BasePatient.json"));
  }

  // --- fixture -----------------------------------------------------------------------------

  /**
   * A tool run over: the root package (local tarball), the synthetic core (local tarball) and
   * {@code de.example.base#1.0.3}, which is only in the cache and found through the root's
   * dependency.
   */
  private static FhirPackageSnapshotTool tool(Path tmp, Path root) throws Exception {
    Path cacheDir = Files.createDirectories(tmp.resolve("cache"));
    FilesystemPackageCacheManager cache =
        new FilesystemPackageCacheManager.Builder().withCacheFolder(cacheDir.toString()).build();
    Path base = writePackage(tmp,
        PackFixtures.packageJson("de.example.base", "1.0.3", "hl7.fhir.r4.core", "4.0.1"),
        Map.of("StructureDefinition-BasePatient.json", PackFixtures.patientProfile("BasePatient")));
    PackageLoadingSupport.installPackageFromFile(cache, base, new HashSet<>(), false);

    Path core = writePackage(tmp, PackFixtures.packageJson("hl7.fhir.r4.core", "4.0.1"),
        Map.of("StructureDefinition-Patient.json", PackFixtures.CORE_PATIENT));

    FhirPackageSnapshotTool tool = new FhirPackageSnapshotTool();
    tool.outDir = cacheDir;
    tool.packageFiles = List.of(root, core);
    tool.packDir = tmp.resolve("upload");
    return tool;
  }

  private static Path rootPackage(Path tmp, String depName, String depVersion) throws Exception {
    return writePackage(tmp, PackFixtures.packageJson("de.example.profiles", "2.0.0",
            "hl7.fhir.r4.core", "4.0.1", depName, depVersion),
        Map.of("StructureDefinition-DemoPatient.json", PackFixtures.patientProfile("DemoPatient")));
  }

  private static Path writePackage(Path tmp, String packageJson, Map<String, String> files)
      throws Exception {
    Path tgz = Files.createTempFile(tmp, "input", ".tgz");
    return TestPackageTarball.writeWithPackageJson(tgz, packageJson, files);
  }

  private static List<String> list(Path dir) throws Exception {
    try (Stream<Path> files = Files.list(dir)) {
      return files.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }

  private static String captureStderr(Callable<Integer> run, int expectedExit) throws Exception {
    PrintStream original = System.err;
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    System.setErr(new PrintStream(buffer, true, StandardCharsets.UTF_8));
    int exit;
    try {
      exit = run.call();
    } finally {
      System.setErr(original);
    }
    String err = buffer.toString(StandardCharsets.UTF_8);
    assertEquals(expectedExit, exit, err);
    return err;
  }
}
