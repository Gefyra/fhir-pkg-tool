package de.gefyra.fhirpkg.pack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Rewrites the dependencies a package declares to the versions that are actually part of the
 * output of a run.
 *
 * <p>A consumer that loads packages from local files (e.g. the HL7 validator with {@code -ig
 * file.tgz}) only treats a dependency as satisfied when it names the exact version it was given.
 * A wildcard such as {@code 4.0.x}, a range or a keyword like {@code latest} makes it look the
 * package up in a registry, which fails without network access.
 */
public final class DependencyPinning {

  // A wildcard segment: "x", "X" or "*" in an otherwise dotted version, e.g. 4.0.x or 1.*.
  private static final Pattern WILDCARD = Pattern.compile("^(\\d+|[xX*])(\\.(\\d+|[xX*]))*$");
  private static final Pattern EXACT = Pattern.compile("^\\d+(\\.\\d+)*([-+][0-9A-Za-z.+-]*)?$");

  private DependencyPinning() {
  }

  /** How a declared dependency version has to be read. */
  public enum Kind {
    /** A concrete version such as {@code 1.5.2} or {@code 2.0.0-ballot}. */
    EXACT,
    /** A dotted version with wildcard segments, such as {@code 4.0.x}. */
    WILDCARD,
    /** Anything else: blank, {@code latest}, {@code current}, {@code dev}, npm ranges. */
    OTHER
  }

  /** What happened to one dependency entry. */
  public enum Outcome {
    /** The declared value was already the version in the output; nothing changed. */
    UNCHANGED,
    /** A wildcard, range or keyword was replaced by the version in the output that satisfies it. */
    PINNED,
    /**
     * The declared value names a different version than the one in the output (an exact version,
     * or a wildcard the output version does not match). It is rewritten to the output version,
     * because that is the version the snapshots were generated against.
     */
    VERSION_CONFLICT,
    /** The dependency is not part of the output at all; the entry is left as declared. */
    MISSING
  }

  public record Change(String dependency, String declared, String resolved, Outcome outcome) {

    public String describe() {
      return switch (outcome) {
        case UNCHANGED -> dependency + " " + declared;
        case PINNED -> dependency + " " + quote(declared) + " -> " + resolved;
        case VERSION_CONFLICT -> dependency + " " + quote(declared) + " -> " + resolved
            + " (declared version is not the one in the output)";
        case MISSING -> dependency + " " + quote(declared) + " (not part of the output)";
      };
    }

    private static String quote(String value) {
      return value == null || value.isBlank() ? "\"\"" : value;
    }
  }

  /**
   * @param dependencies the rewritten dependency map, in the declared order
   * @param changes one entry per declared dependency
   */
  public record Result(Map<String, String> dependencies, List<Change> changes) {

    public boolean modified() {
      return changes.stream().anyMatch(
          c -> c.outcome() == Outcome.PINNED || c.outcome() == Outcome.VERSION_CONFLICT);
    }

    public List<Change> withOutcome(Outcome outcome) {
      return changes.stream().filter(c -> c.outcome() == outcome).toList();
    }
  }

  public static Kind classify(String declared) {
    if (declared == null) {
      return Kind.OTHER;
    }
    String v = declared.trim();
    if (EXACT.matcher(v).matches()) {
      return Kind.EXACT;
    }
    if (WILDCARD.matcher(v).matches()) {
      return Kind.WILDCARD;
    }
    return Kind.OTHER;
  }

  /**
   * Whether {@code actual} satisfies {@code declared}. Returns {@code null} when that cannot be
   * decided from the strings alone (keywords such as {@code latest}, npm ranges).
   */
  public static Boolean satisfies(String declared, String actual) {
    if (actual == null) {
      return false;
    }
    return switch (classify(declared)) {
      case EXACT -> declared.trim().equals(actual.trim());
      case WILDCARD -> matchesWildcard(declared.trim(), actual.trim());
      case OTHER -> null;
    };
  }

  private static boolean matchesWildcard(String pattern, String actual) {
    String[] want = pattern.split("\\.");
    // Pre-release and build suffixes never satisfy a wildcard, as in npm.
    if (actual.contains("-") || actual.contains("+")) {
      return false;
    }
    String[] have = actual.split("\\.");
    for (int i = 0; i < want.length; i++) {
      String w = want[i];
      if (w.equalsIgnoreCase("x") || w.equals("*")) {
        return true;
      }
      if (i >= have.length || !w.equals(have[i])) {
        return false;
      }
    }
    return want.length == have.length;
  }

  /**
   * Rewrites {@code declared} against {@code available} (package id to the version in the output).
   */
  public static Result pin(Map<String, String> declared, Map<String, String> available) {
    Map<String, String> out = new LinkedHashMap<>();
    List<Change> changes = new ArrayList<>();
    for (Map.Entry<String, String> dep : declared.entrySet()) {
      String name = dep.getKey();
      String want = dep.getValue();
      String have = available.get(name);
      if (have == null) {
        out.put(name, want);
        changes.add(new Change(name, want, null, Outcome.MISSING));
        continue;
      }
      out.put(name, have);
      if (want != null && want.trim().equals(have)) {
        changes.add(new Change(name, want, have, Outcome.UNCHANGED));
        continue;
      }
      Boolean ok = satisfies(want, have);
      Outcome outcome = Boolean.FALSE.equals(ok) ? Outcome.VERSION_CONFLICT : Outcome.PINNED;
      changes.add(new Change(name, want, have, outcome));
    }
    return new Result(out, List.copyOf(changes));
  }
}
