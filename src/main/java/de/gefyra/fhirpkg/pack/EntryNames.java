package de.gefyra.fhirpkg.pack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * File names that consumers can read from a tarball.
 *
 * <p>The HL7 library rejects a package tarball outright when any entry name contains {@code ..}
 * ({@code NpmPackage.readStream}: "Entry with an illegal name"), even where it is no path
 * traversal, e.g. {@code package/some-implementationguide-1.x..json} in a published package. The
 * same package loads fine from the package cache, which extracts it with a narrower check
 * ({@code /..} or {@code ../}), so such names exist in the wild. Packing renames them by collapsing
 * every run of dots into one ({@code 1.x..json} becomes {@code 1.x.json}); should that name already
 * be taken, {@code -2}, {@code -3}, ... is added before the extension.
 */
public final class EntryNames {

  private EntryNames() {
  }

  /** Whether the HL7 library would refuse a tarball entry with this name. */
  public static boolean isRefused(String name) {
    return name.contains("..");
  }

  /** {@code name} with every run of dots collapsed into one. */
  public static String collapseDots(String name) {
    return name.replaceAll("\\.{2,}", ".");
  }

  /**
   * Final names for the files of one folder, in the order given. Names the HL7 library accepts are
   * kept; the others are renamed without clashing with any other name of the folder. The comparison
   * ignores case so the package also extracts on case-insensitive file systems.
   */
  public static Map<String, String> forFolder(List<String> files) {
    Set<String> taken = new HashSet<>();
    List<String> refused = new ArrayList<>();
    for (String f : files) {
      if (isRefused(f)) {
        refused.add(f);
      } else {
        taken.add(f.toLowerCase(Locale.ROOT));
      }
    }
    Map<String, String> out = new LinkedHashMap<>();
    for (String f : files) {
      out.put(f, isRefused(f) ? null : f);
    }
    for (String f : refused) {
      out.put(f, unique(collapseDots(f), taken));
    }
    return out;
  }

  /** {@code candidate}, or a numbered variant of it, that is not in {@code taken}; claims it. */
  static String unique(String candidate, Set<String> taken) {
    String name = candidate;
    int dot = candidate.lastIndexOf('.');
    String stem = dot > 0 ? candidate.substring(0, dot) : candidate;
    String ext = dot > 0 ? candidate.substring(dot) : "";
    for (int i = 2; !taken.add(name.toLowerCase(Locale.ROOT)); i++) {
      name = stem + "-" + i + ext;
    }
    return name;
  }
}
