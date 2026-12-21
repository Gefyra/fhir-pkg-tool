package de.gefyra.fhirpkg.testsupport;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.hl7.fhir.utilities.npm.NpmPackage;

/** Small synthetic packages and helpers for the pack output tests. No network involved. */
public final class PackFixtures {

  private PackFixtures() {
  }

  /**
   * A stand-in for the R4 core Patient definition: just enough snapshot for a profile on Patient
   * to be generated against it.
   */
  public static final String CORE_PATIENT = """
      {
        "resourceType": "StructureDefinition",
        "id": "Patient",
        "url": "http://hl7.org/fhir/StructureDefinition/Patient",
        "version": "4.0.1",
        "name": "Patient",
        "status": "active",
        "fhirVersion": "4.0.1",
        "kind": "resource",
        "abstract": false,
        "type": "Patient",
        "baseDefinition": "http://hl7.org/fhir/StructureDefinition/DomainResource",
        "derivation": "specialization",
        "snapshot": { "element": [
          { "id": "Patient", "path": "Patient", "min": 0, "max": "*",
            "base": { "path": "Patient", "min": 0, "max": "*" } },
          { "id": "Patient.birthDate", "path": "Patient.birthDate", "min": 0, "max": "1",
            "base": { "path": "Patient.birthDate", "min": 0, "max": "1" },
            "type": [ { "code": "date" } ] }
        ] },
        "differential": { "element": [ { "id": "Patient", "path": "Patient" } ] }
      }
      """;

  /** A profile on Patient with a differential only. */
  public static String patientProfile(String id) {
    return """
        {
          "resourceType": "StructureDefinition",
          "id": "%1$s",
          "url": "http://example.org/fhir/StructureDefinition/%1$s",
          "version": "1.0.0",
          "name": "%1$s",
          "status": "active",
          "fhirVersion": "4.0.1",
          "kind": "resource",
          "abstract": false,
          "type": "Patient",
          "baseDefinition": "http://hl7.org/fhir/StructureDefinition/Patient",
          "derivation": "constraint",
          "differential": {
            "element": [ { "id": "Patient.birthDate", "path": "Patient.birthDate", "min": 1 } ]
          }
        }
        """.formatted(id);
  }

  /** A profile whose base definition no package provides, so its snapshot cannot be built. */
  public static String unbuildableProfile(String id) {
    return patientProfile(id).replace("http://hl7.org/fhir/StructureDefinition/Patient",
        "http://example.org/fhir/StructureDefinition/DoesNotExist");
  }

  public static String codeSystem(String url, String version, String title) {
    return """
        {
          "resourceType": "CodeSystem",
          "id": "%s",
          "url": "%s",
          "version": "%s",
          "title": "%s",
          "status": "active",
          "content": "complete",
          "concept": [ { "code": "a" } ]
        }
        """.formatted(url.substring(url.lastIndexOf('/') + 1), url, version, title);
  }

  /** A {@code package.json} with the given dependencies ({@code name, version, name, ...}). */
  public static String packageJson(String name, String version, String... dependencies) {
    StringJoiner deps = new StringJoiner(", ");
    for (int i = 0; i + 1 < dependencies.length; i += 2) {
      deps.add("\"" + dependencies[i] + "\": \"" + dependencies[i + 1] + "\"");
    }
    return """
        {
          "name": "%s",
          "version": "%s",
          "canonical": "http://example.org/fhir",
          "fhirVersions": ["4.0.1"],
          "dependencies": { %s },
          "author": "Example <example@example.org>",
          "type": "fhir.ig"
        }
        """.formatted(name, version, deps);
  }

  /** Writes a tarball and loads it the way the package cache would hand it out. */
  public static NpmPackage load(Path dir, String packageJson, Map<String, String> files)
      throws IOException {
    Path tgz = Files.createTempFile(dir, "pkg", ".tgz");
    TestPackageTarball.writeWithPackageJson(tgz, packageJson, files);
    try (InputStream in = Files.newInputStream(tgz)) {
      return NpmPackage.fromPackage(in);
    }
  }

  /**
   * Writes the files to {@code dir/package/} and loads the folder the way the package cache does.
   * Unlike {@link #load}, this accepts file names the tarball reader refuses.
   */
  public static NpmPackage loadFromFolder(Path dir, String packageJson, Map<String, String> files)
      throws IOException {
    Path pkg = Files.createDirectories(dir.resolve("package"));
    Files.writeString(pkg.resolve("package.json"), packageJson, StandardCharsets.UTF_8);
    for (Map.Entry<String, String> f : files.entrySet()) {
      Path target = pkg.resolve(f.getKey());
      Files.createDirectories(target.getParent());
      Files.writeString(target, f.getValue(), StandardCharsets.UTF_8);
    }
    return NpmPackage.fromFolder(dir.toString());
  }

  /** The entries of a {@code .tgz} in archive order, path to content. */
  public static Map<String, byte[]> entries(Path tgz) throws IOException {
    Map<String, byte[]> out = new LinkedHashMap<>();
    try (TarArchiveInputStream tar = new TarArchiveInputStream(
        new GZIPInputStream(new ByteArrayInputStream(Files.readAllBytes(tgz))))) {
      TarArchiveEntry entry;
      while ((entry = tar.getNextEntry()) != null) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        tar.transferTo(content);
        out.put(entry.getName(), content.toByteArray());
      }
    }
    return out;
  }

  public static String entry(Path tgz, String path) throws IOException {
    byte[] content = entries(tgz).get(path);
    if (content == null) {
      throw new AssertionError(path + " not found in " + tgz + ": " + entries(tgz).keySet());
    }
    return new String(content, StandardCharsets.UTF_8);
  }
}
