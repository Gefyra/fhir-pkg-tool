package de.gefyra.fhirpkg.pack;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;

/**
 * The top-level fields of a JSON resource file that packing cares about, read with a real JSON
 * parser instead of a pattern match.
 */
public record ResourceInfo(String resourceType, String id, String url, String version,
                           String supplements, boolean hasSnapshot) {

  private static final ResourceInfo NOT_A_RESOURCE =
      new ResourceInfo(null, null, null, null, null, false);

  public static ResourceInfo read(byte[] content) {
    JsonObject obj = parseObject(content);
    if (obj == null) {
      return NOT_A_RESOURCE;
    }
    return new ResourceInfo(string(obj, "resourceType"), string(obj, "id"), string(obj, "url"),
        string(obj, "version"), string(obj, "supplements"), snapshotPresent(obj));
  }

  public boolean isResource() {
    return resourceType != null;
  }

  public boolean isStructureDefinition() {
    return "StructureDefinition".equals(resourceType);
  }

  /**
   * The resource with the parts removed that do not define it: the snapshot (derived from the
   * differential and regenerated anyway), the narrative and {@code meta}. Two copies of a
   * definition that are equal in this form are the same definition.
   */
  public static JsonObject comparableForm(byte[] content) {
    JsonObject obj = parseObject(content);
    if (obj == null) {
      return null;
    }
    obj.remove("snapshot");
    obj.remove("text");
    obj.remove("meta");
    return obj;
  }

  static JsonObject parseObject(byte[] content) {
    try {
      String text = new String(content, StandardCharsets.UTF_8);
      if (text.startsWith("\uFEFF")) {
        text = text.substring(1);
      }
      JsonElement el = JsonParser.parseString(text);
      return el.isJsonObject() ? el.getAsJsonObject() : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** A snapshot counts only when it actually lists elements. */
  private static boolean snapshotPresent(JsonObject obj) {
    JsonElement snapshot = obj.get("snapshot");
    if (snapshot == null || !snapshot.isJsonObject()) {
      return false;
    }
    JsonElement element = snapshot.getAsJsonObject().get("element");
    return element != null && element.isJsonArray() && !element.getAsJsonArray().isEmpty();
  }

  private static String string(JsonObject obj, String field) {
    JsonElement el = obj.get(field);
    if (el == null || !el.isJsonPrimitive()) {
      return null;
    }
    String value = el.getAsString();
    return value.isBlank() ? null : value;
  }
}
