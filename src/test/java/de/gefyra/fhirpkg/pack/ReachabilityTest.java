package de.gefyra.fhirpkg.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.gefyra.fhirpkg.testsupport.PackFixtures;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hl7.fhir.utilities.npm.NpmPackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReachabilityTest {

  private static final String BASE = "http://example.org/fhir/";

  private static final String ROOT_PROFILE = """
      {
        "resourceType": "StructureDefinition",
        "id": "RootPatient",
        "url": "http://example.org/fhir/StructureDefinition/RootPatient",
        "name": "RootPatient",
        "status": "active",
        "kind": "resource",
        "abstract": false,
        "type": "Patient",
        "baseDefinition": "http://example.org/fhir/StructureDefinition/BasePatient",
        "derivation": "constraint",
        "differential": { "element": [
          { "id": "Patient.extension:eye", "path": "Patient.extension", "sliceName": "eye",
            "type": [ { "code": "Extension",
              "profile": [ "http://example.org/fhir/StructureDefinition/eye-colour|1.0.0" ] } ] },
          { "id": "Patient.maritalStatus", "path": "Patient.maritalStatus",
            "binding": { "strength": "required",
              "valueSet": "http://example.org/fhir/ValueSet/colours" } }
        ] }
      }
      """;

  private static final String VALUE_SET = """
      {
        "resourceType": "ValueSet",
        "id": "colours",
        "url": "http://example.org/fhir/ValueSet/colours",
        "status": "active",
        "compose": { "include": [ { "system": "http://example.org/fhir/CodeSystem/colours" } ] }
      }
      """;

  private static final String SUPPLEMENT = """
      {
        "resourceType": "CodeSystem",
        "id": "colours-de",
        "url": "http://example.org/fhir/CodeSystem/colours-de",
        "status": "active",
        "content": "supplement",
        "supplements": "http://example.org/fhir/CodeSystem/colours|1.0.0"
      }
      """;

  private static String extension(String id) {
    return """
        { "resourceType": "StructureDefinition", "id": "%1$s",
          "url": "http://example.org/fhir/StructureDefinition/%1$s", "name": "%1$s",
          "status": "active", "kind": "complex-type", "abstract": false, "type": "Extension",
          "baseDefinition": "http://hl7.org/fhir/StructureDefinition/Extension",
          "derivation": "constraint", "differential": { "element": [
            { "id": "Extension", "path": "Extension" } ] } }
        """.formatted(id);
  }

  @Test
  void mergeKeepsRootResourcesAndWhatTheyReference(@TempDir Path dir) throws Exception {
    NpmPackage root = PackFixtures.load(dir, PackFixtures.packageJson("root.pkg", "1.0.0"),
        Map.of("StructureDefinition-RootPatient.json", ROOT_PROFILE));
    NpmPackage library = PackFixtures.load(dir, PackFixtures.packageJson("library.pkg", "1.0.0"),
        Map.of(
            "StructureDefinition-BasePatient.json", PackFixtures.patientProfile("BasePatient"),
            "StructureDefinition-eye-colour.json", extension("eye-colour"),
            "StructureDefinition-only-in-instances.json", extension("only-in-instances"),
            "ValueSet-colours.json", VALUE_SET,
            "CodeSystem-colours.json",
            PackFixtures.codeSystem(BASE + "CodeSystem/colours", "1.0.0", "Colours"),
            "CodeSystem-colours-de.json", SUPPLEMENT,
            "CodeSystem-unrelated.json",
            PackFixtures.codeSystem(BASE + "CodeSystem/unrelated", "1.0.0", "Unrelated")));

    MergedPackageWriter.Result result = new MergedPackageWriter(
        PackageTarballWriterTest.FAKE_SNAPSHOT, false, "test")
        .write(List.of(root, library), new MergeIdentity("example.bundle", "1.0.0"),
            "hl7.fhir.r4.core", "4.0.1", "4.0.1", Set.of("root.pkg"), dir.resolve("out"));

    List<String> files = PackFixtures.entries(result.written().file().file()).keySet().stream()
        .filter(p -> p.matches("package/[^/]+\\.json") && !p.endsWith("package.json")
            && !p.endsWith(".index.json"))
        .sorted().toList();
    assertEquals(List.of(
        "package/CodeSystem-colours-de.json",
        "package/CodeSystem-colours.json",
        "package/StructureDefinition-BasePatient.json",
        "package/StructureDefinition-RootPatient.json",
        "package/StructureDefinition-eye-colour.json",
        "package/ValueSet-colours.json"), files);
    assertEquals(2, result.notReachable());
  }
}
