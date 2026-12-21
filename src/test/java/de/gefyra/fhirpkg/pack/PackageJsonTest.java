package de.gefyra.fhirpkg.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PackageJsonTest {

  private static final String MANIFEST = """
      {
        "name": "de.example.profiles",
        "version": "4.0.3",
        "tools-version": 3,
        "dependencies": {
          "hl7.fhir.r4.core": "4.0.1",
          "de.example.base": "4.0.x"
        },
        "description": "Profiles <with> & 'markup' – ümlaut",
        "maintainers": [ { "name": "Example" } ]
      }
      """;

  @Test
  void dependencies_keepsDeclaredOrder() {
    Map<String, String> deps = PackageJson.dependencies(bytes(MANIFEST));

    assertEquals(List.of("hl7.fhir.r4.core", "de.example.base"), List.copyOf(deps.keySet()));
    assertEquals("4.0.x", deps.get("de.example.base"));
  }

  @Test
  void withDependencies_changesOnlyDependencyValues() {
    Map<String, String> pinned = new LinkedHashMap<>();
    pinned.put("hl7.fhir.r4.core", "4.0.1");
    pinned.put("de.example.base", "4.0.3");

    byte[] rewritten = PackageJson.withDependencies(bytes(MANIFEST), pinned);

    JsonObject before = PackageJson.parse(bytes(MANIFEST));
    JsonObject after = PackageJson.parse(rewritten);
    assertEquals(List.copyOf(before.keySet()), List.copyOf(after.keySet()));
    assertEquals("4.0.3", after.getAsJsonObject("dependencies").get("de.example.base")
        .getAsString());
    after.getAsJsonObject("dependencies").addProperty("de.example.base", "4.0.x");
    assertEquals(before, after);
    String text = new String(rewritten, StandardCharsets.UTF_8);
    assertTrue(text.contains("\"tools-version\": 3"), text);
    assertTrue(text.contains("<with> & 'markup' – ümlaut"), "no HTML escaping: " + text);
  }

  @Test
  void withDependencies_returnsOriginalBytesWhenNothingChanges() {
    byte[] original = bytes(MANIFEST);
    Map<String, String> same = PackageJson.dependencies(original);

    assertSame(original, PackageJson.withDependencies(original, same));
  }

  private static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }
}
