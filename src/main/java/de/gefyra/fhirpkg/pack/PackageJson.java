package de.gefyra.fhirpkg.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads and rewrites a package's {@code package.json}.
 *
 * <p>Works on the raw file, not on {@code NpmPackage.getNpm()}: the HL7 library applies fixes to
 * the manifest when it loads a package, and those must not end up in the written file. Key order
 * and values other than the dependency versions are preserved; the file is re-serialised with the
 * two-space indentation {@code npm} uses.
 */
public final class PackageJson {

  private static final Gson GSON = new GsonBuilder()
      .setPrettyPrinting()
      .disableHtmlEscaping()
      .create();

  private PackageJson() {
  }

  /** The {@code dependencies} map in declared order; empty when there is none. */
  public static Map<String, String> dependencies(byte[] packageJson) {
    Map<String, String> deps = new LinkedHashMap<>();
    JsonObject root = parse(packageJson);
    JsonElement el = root.get("dependencies");
    if (el == null || !el.isJsonObject()) {
      return deps;
    }
    for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
      JsonElement v = e.getValue();
      deps.put(e.getKey(), v == null || v.isJsonNull() ? "" : v.getAsString());
    }
    return deps;
  }

  /**
   * Returns {@code packageJson} with its dependency versions replaced by {@code dependencies}. The
   * original bytes are returned unchanged when no value differs, so a package that needs no pinning
   * keeps its manifest byte for byte.
   */
  public static byte[] withDependencies(byte[] packageJson, Map<String, String> dependencies) {
    if (dependencies.equals(dependencies(packageJson))) {
      return packageJson;
    }
    JsonObject root = parse(packageJson);
    JsonObject deps = root.getAsJsonObject("dependencies");
    for (Map.Entry<String, String> e : dependencies.entrySet()) {
      // JsonObject.addProperty keeps the position of an existing key.
      deps.addProperty(e.getKey(), e.getValue());
    }
    return serialize(root);
  }

  public static byte[] serialize(JsonObject root) {
    return (GSON.toJson(root) + "\n").getBytes(StandardCharsets.UTF_8);
  }

  static JsonObject parse(byte[] packageJson) {
    String text = new String(packageJson, StandardCharsets.UTF_8);
    if (text.startsWith("\uFEFF")) {
      text = text.substring(1);
    }
    JsonElement el = JsonParser.parseString(text);
    if (!el.isJsonObject()) {
      throw new IllegalArgumentException("package.json is not a JSON object");
    }
    return el.getAsJsonObject();
  }
}
