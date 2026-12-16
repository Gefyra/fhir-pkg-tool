package de.gefyra.fhirpkg.pack;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Works out which resources are reachable by canonical reference from a set of starting resources.
 *
 * <p>A resource is reachable when its canonical URL occurs as a string value anywhere in a
 * reachable resource: {@code baseDefinition}, {@code type.profile}, {@code type.targetProfile},
 * extension URLs, {@code binding.valueSet}, {@code compose.include.system} and
 * {@code compose.include.valueSet}, {@code CodeSystem.valueSet} and so on. Versioned references
 * ({@code url|version}) count as references to the URL. Matching every string rather than a list of
 * known elements errs on the side of keeping too much, never too little. CodeSystem supplements are
 * the one reference that points the other way, so a supplement is reachable when the CodeSystem it
 * supplements is.
 *
 * <p>What instances will claim cannot be derived from the definitions: a profile that is only named
 * in {@code meta.profile}, or an extension that is only used in instances, is not reachable from
 * anything and is left out.
 *
 * @param <T> the resource handle
 */
final class Reachability<T> {

  private final Map<String, List<T>> byUrl = new HashMap<>();
  private final Map<String, List<T>> supplementsByTarget = new HashMap<>();
  private final Function<T, JsonObject> parse;

  /**
   * @param resources all candidates, each with its canonical URL ({@code null} when it has none)
   * @param parse reads a candidate's JSON; called once per reachable candidate
   */
  Reachability(Map<T, String> resources, Function<T, JsonObject> parse) {
    this.parse = parse;
    for (Map.Entry<T, String> e : resources.entrySet()) {
      if (e.getValue() != null) {
        byUrl.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
      }
    }
  }

  /** Registers {@code supplement} as a CodeSystem that supplements {@code targetUrl}. */
  void addSupplement(T supplement, String targetUrl) {
    supplementsByTarget.computeIfAbsent(stripVersion(targetUrl), k -> new ArrayList<>())
        .add(supplement);
  }

  /** {@code start} plus everything reachable from it. */
  Set<T> from(Iterable<T> start) {
    Set<T> reached = new HashSet<>();
    Deque<T> work = new ArrayDeque<>();
    for (T t : start) {
      if (reached.add(t)) {
        work.add(t);
      }
    }
    while (!work.isEmpty()) {
      T current = work.poll();
      JsonObject json = parse.apply(current);
      if (json == null) {
        continue;
      }
      Set<String> strings = new HashSet<>();
      collectStrings(json, strings);
      JsonElement url = json.get("url");
      if (url != null && url.isJsonPrimitive()) {
        for (T supplement : supplementsByTarget.getOrDefault(url.getAsString(), List.of())) {
          if (reached.add(supplement)) {
            work.add(supplement);
          }
        }
      }
      for (String s : strings) {
        for (T target : byUrl.getOrDefault(stripVersion(s), List.of())) {
          if (reached.add(target)) {
            work.add(target);
          }
        }
      }
    }
    return reached;
  }

  private static void collectStrings(JsonElement el, Set<String> out) {
    if (el == null || el.isJsonNull()) {
      return;
    }
    if (el.isJsonPrimitive()) {
      if (el.getAsJsonPrimitive().isString()) {
        out.add(el.getAsString());
      }
    } else if (el.isJsonArray()) {
      for (JsonElement child : el.getAsJsonArray()) {
        collectStrings(child, out);
      }
    } else {
      for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
        collectStrings(e.getValue(), out);
      }
    }
  }

  private static String stripVersion(String reference) {
    int bar = reference.indexOf('|');
    return bar < 0 ? reference : reference.substring(0, bar);
  }
}
