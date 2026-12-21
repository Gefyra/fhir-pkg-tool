package de.gefyra.fhirpkg.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.hl7.fhir.utilities.npm.NpmPackage;
import org.hl7.fhir.utilities.npm.NpmPackageIndexBuilder;

/**
 * Merged output: writes the resources of a resolved closure into one package under an identity of
 * its own.
 *
 * <p>The merged package holds the resources of the {@code package/} folder of every package in the
 * closure except the FHIR core package, which it declares as its only dependency. Example, openapi
 * and other folders of the sources are not merged. Canonical references are copied as they are;
 * nothing is pinned or rewritten.
 *
 * <p>The same canonical URL in more than one source package is resolved as follows:
 *
 * <ul>
 *   <li>Copies that are equal apart from snapshot, narrative and {@code meta} are written once (the
 *       first in closure order), and the run reports it.
 *   <li>Copies with different {@code version} values are all written, and the run warns. The
 *       closure as a whole already contains each of them, and a consumer tells them apart by
 *       version exactly as it would when loading the source packages one by one.
 *   <li>Different content under the same version (or without a version) in two packages is a
 *       conflict: nothing is written and the run fails. No consumer can tell such copies apart,
 *       and a merged package that silently picked one would hand out a definition that may not be
 *       the one the other source packages were built against.
 * </ul>
 *
 * <p>Copies within a single source package are kept as they are; the source already has them.
 *
 * <p>The list of merged packages, duplicates that were removed, canonicals kept in several versions
 * and dependency versions the closure did not honour are recorded in
 * {@code package/other/merged-packages.json}.
 */
public final class MergedPackageWriter {

  /** Where the merge manifest is written inside the package. */
  public static final String MANIFEST_FOLDER = "package/other";
  public static final String MANIFEST_FILE = "merged-packages.json";

  private final SnapshotStep snapshots;
  private final boolean forceSnapshot;
  private final String generator;

  /** A resource of a source package that is a candidate for the merged package. */
  private record Candidate(NpmPackage source, String file, ResourceInfo info) {

    String location() {
      return source.name() + "#" + source.version() + "/" + file;
    }
  }

  /** The same canonical URL with different content in more than one source package. */
  public record CanonicalConflict(String url, List<String> occurrences) {
  }

  /**
   * A canonical URL that occurred in more than one source package with equal content.
   *
   * @param removed each copy that was not written, with the copy it equals
   */
  public record Duplicate(String url, List<String> removed) {
  }

  /**
   * The copies of one canonical URL across source packages after equal copies were removed.
   *
   * @param conflict whether two packages still hold different content under the same version
   */
  private record UrlGroup(List<Candidate> kept, List<String> removed, boolean conflict) {
  }

  /**
   * The outcome of a merge.
   *
   * @param written the merged package, or {@code null} when nothing was written
   * @param conflicts canonical URLs with different content under the same version in more than
   *     one package; when there are any, nothing is written
   * @param differentVersions canonical URLs that more than one package carries in different
   *     versions; all of them are written
   * @param versionConflicts dependencies of a source package that the closure resolved to a
   *     different version than declared
   * @param missingDependencies dependencies of a source package that are not part of the closure
   * @param renamed files that were written under another name because a different resource of
   *     another source package already used the name
   * @param notReachable resources left out because they are not reachable from the root packages
   *     (always 0 when everything is merged)
   */
  public record Result(PackedPackage written, List<String> sources, List<String> excluded,
                       List<CanonicalConflict> conflicts,
                       List<CanonicalConflict> differentVersions, List<Duplicate> duplicates,
                       List<String> versionConflicts, List<String> missingDependencies,
                       List<String> renamed, int skippedNonResources, int notReachable) {
  }

  public MergedPackageWriter(SnapshotStep snapshots, boolean forceSnapshot, String generator) {
    this.snapshots = snapshots;
    this.forceSnapshot = forceSnapshot;
    this.generator = generator;
  }

  /** Merges every resource of {@code closure}; see the other overload. */
  public Result write(List<NpmPackage> closure, MergeIdentity identity, String coreId,
      String coreVersion, String fhirVersion, Path dir) throws IOException {
    return write(closure, identity, coreId, coreVersion, fhirVersion, null, dir);
  }

  /**
   * Merges {@code closure} into {@code dir/<name>-<version>.tgz}.
   *
   * @param coreId the FHIR core package, which is declared as dependency instead of merged
   * @param coreVersion the version of {@code coreId} to depend on
   * @param fhirVersion the FHIR version recorded in {@code fhirVersions}
   * @param reachableFrom when not {@code null}, only the resources of these packages and what is
   *     reachable from them by canonical reference are merged (see {@link Reachability})
   */
  public Result write(List<NpmPackage> closure, MergeIdentity identity, String coreId,
      String coreVersion, String fhirVersion, Set<String> reachableFrom, Path dir)
      throws IOException {
    for (NpmPackage p : closure) {
      if (identity.name().equals(p.name())) {
        throw new IllegalArgumentException("--merge-as: '" + identity.name()
            + "' is the id of a package in the closure (" + p.name() + "#" + p.version()
            + "); a merged package needs an id of its own");
      }
    }

    List<NpmPackage> sources = new ArrayList<>();
    List<String> excluded = new ArrayList<>();
    for (NpmPackage p : closure) {
      if (p.name().equals(coreId)) {
        excluded.add(p.name() + "#" + p.version());
      } else {
        sources.add(p);
      }
    }

    Map<String, String> available = PackageTarballWriter.versionsByName(closure);
    List<String> versionConflicts = new ArrayList<>();
    List<String> missing = new ArrayList<>();
    for (NpmPackage p : sources) {
      DependencyPinning.Result pin = DependencyPinning.pin(
          PackageJson.dependencies(PackageFolders.packageJson(p)), available);
      for (DependencyPinning.Change c : pin.changes()) {
        String where = p.name() + "#" + p.version() + ": dependency ";
        if (c.outcome() == DependencyPinning.Outcome.VERSION_CONFLICT) {
          versionConflicts.add(where + c.describe());
        } else if (c.outcome() == DependencyPinning.Outcome.MISSING
            && !c.dependency().equals(coreId)) {
          missing.add(where + c.describe());
        }
      }
    }

    int[] skipped = {0};
    List<Candidate> candidates = collect(sources, skipped);
    int notReachable = 0;
    if (reachableFrom != null) {
      List<Candidate> reachable = reachable(candidates, reachableFrom);
      notReachable = candidates.size() - reachable.size();
      candidates = reachable;
    }

    // Group by canonical URL, keeping closure order.
    Map<String, List<Candidate>> byUrl = new LinkedHashMap<>();
    for (Candidate c : candidates) {
      if (c.info().url() != null) {
        byUrl.computeIfAbsent(c.info().url(), k -> new ArrayList<>()).add(c);
      }
    }
    List<CanonicalConflict> conflicts = new ArrayList<>();
    List<CanonicalConflict> versions = new ArrayList<>();
    List<Duplicate> duplicates = new ArrayList<>();
    Set<Candidate> dropped = new HashSet<>();
    for (Map.Entry<String, List<Candidate>> e : byUrl.entrySet()) {
      List<Candidate> same = e.getValue();
      if (same.size() < 2 || same.stream().map(Candidate::source).distinct().count() < 2) {
        // Copies within one source package are kept as they are: the source already has them.
        continue;
      }
      UrlGroup group = resolve(same, dropped);
      if (!group.removed().isEmpty()) {
        duplicates.add(new Duplicate(e.getKey(), group.removed()));
      }
      if (group.conflict()) {
        conflicts.add(new CanonicalConflict(e.getKey(), occurrences(group.kept())));
      } else if (group.kept().stream().map(Candidate::source).distinct().count() > 1) {
        versions.add(new CanonicalConflict(e.getKey(), occurrences(group.kept())));
      }
    }

    List<String> sourceCoordinates = sources.stream()
        .map(p -> p.name() + "#" + p.version()).toList();
    if (!conflicts.isEmpty()) {
      return new Result(null, sourceCoordinates, excluded, conflicts, versions, duplicates,
          versionConflicts, missing, List.of(), skipped[0], notReachable);
    }

    // Assign file names: the original name unless another kept resource already uses it. The
    // comparison ignores case so the package also extracts on case-insensitive file systems.
    Map<String, Candidate> byFileName = new java.util.TreeMap<>();
    Set<String> taken = new HashSet<>();
    List<String> renamed = new ArrayList<>();
    List<String> refusedNames = new ArrayList<>();
    for (Candidate c : candidates) {
      if (dropped.contains(c)) {
        continue;
      }
      String name = c.file();
      boolean refused = EntryNames.isRefused(name);
      if (refused) {
        name = EntryNames.collapseDots(name);
      }
      if (!taken.add(name.toLowerCase(Locale.ROOT))) {
        name = EntryNames.unique(c.source().name() + "-" + name, taken);
      }
      if (!name.equals(c.file())) {
        renamed.add(c.location() + " -> " + name);
        if (refused) {
          refusedNames.add(c.location() + " -> " + name);
        }
      }
      byFileName.put(name, c);
    }

    byte[] packageJson = packageJson(identity, coreId, coreVersion, fhirVersion,
        sourceCoordinates);
    byte[] manifest = manifest(identity, fhirVersion, sourceCoordinates, reachableFrom, excluded,
        duplicates, versions, versionConflicts, renamed);

    SnapshotPass pass = new SnapshotPass(snapshots, forceSnapshot);
    Path target = dir.resolve(PackedPackage.fileName(identity.name(), identity.version()));
    PackageTarball.Written file;
    try (PackageTarball tgz = PackageTarball.create(target)) {
      tgz.add("package/" + PackageFolders.PACKAGE_JSON, packageJson);
      NpmPackageIndexBuilder index = new NpmPackageIndexBuilder();
      index.start(null);
      for (Map.Entry<String, Candidate> e : byFileName.entrySet()) {
        Candidate c = e.getValue();
        byte[] content = read(c);
        if (c.info().isStructureDefinition()) {
          content = pass.process(c.location(), content, c.info());
        }
        index.seeFile(e.getKey(), content);
        tgz.add("package/" + e.getKey(), content);
      }
      tgz.add("package/" + PackageFolders.INDEX_JSON,
          index.build().getBytes(StandardCharsets.UTF_8));

      NpmPackageIndexBuilder otherIndex = new NpmPackageIndexBuilder();
      otherIndex.start(null);
      otherIndex.seeFile(MANIFEST_FILE, manifest);
      tgz.add(MANIFEST_FOLDER + "/" + MANIFEST_FILE, manifest);
      tgz.add(MANIFEST_FOLDER + "/" + PackageFolders.INDEX_JSON,
          otherIndex.build().getBytes(StandardCharsets.UTF_8));
      file = tgz.finish();
    }

    PackedPackage written = new PackedPackage(identity.name(), identity.version(), file,
        pass.structureDefinitions, pass.generated, pass.failed,
        List.copyOf(pass.withoutSnapshot), List.of(), List.copyOf(refusedNames));
    return new Result(written, sourceCoordinates, excluded, conflicts, versions, duplicates,
        versionConflicts, missing, renamed, skipped[0], notReachable);
  }

  /**
   * Removes copies that equal a copy from another package seen earlier, then checks whether two
   * packages still carry different content under the same version.
   */
  private static UrlGroup resolve(List<Candidate> same, Set<Candidate> dropped)
      throws IOException {
    List<Candidate> kept = new ArrayList<>();
    List<JsonObject> keptForms = new ArrayList<>();
    List<String> removed = new ArrayList<>();
    for (Candidate c : same) {
      JsonObject form = ResourceInfo.comparableForm(read(c));
      Candidate equal = null;
      for (int i = 0; i < kept.size() && equal == null; i++) {
        Candidate k = kept.get(i);
        if (k.source() != c.source() && form != null && form.equals(keptForms.get(i))) {
          equal = k;
        }
      }
      if (equal != null) {
        dropped.add(c);
        removed.add(c.location() + " (same as " + equal.location() + ")");
      } else {
        kept.add(c);
        keptForms.add(form);
      }
    }
    Map<String, Set<NpmPackage>> sourcesByVersion = new LinkedHashMap<>();
    for (Candidate c : kept) {
      String version = c.info().version() == null ? "" : c.info().version();
      sourcesByVersion.computeIfAbsent(version, v -> new HashSet<>()).add(c.source());
    }
    boolean conflict = sourcesByVersion.values().stream().anyMatch(s -> s.size() > 1);
    return new UrlGroup(kept, removed, conflict);
  }

  private static List<String> occurrences(List<Candidate> candidates) {
    List<String> out = new ArrayList<>();
    for (Candidate c : candidates) {
      out.add(c.location() + (c.info().version() == null ? " (no version)"
          : " (version " + c.info().version() + ")"));
    }
    return out;
  }

  /** The candidates of the root packages and everything reachable from them, in input order. */
  private static List<Candidate> reachable(List<Candidate> candidates, Set<String> roots) {
    Map<Candidate, String> urls = new LinkedHashMap<>();
    candidates.forEach(c -> urls.put(c, c.info().url()));
    Reachability<Candidate> graph = new Reachability<>(urls, c -> {
      try {
        return ResourceInfo.parseObject(read(c));
      } catch (IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
    });
    for (Candidate c : candidates) {
      if (c.info().supplements() != null) {
        graph.addSupplement(c, c.info().supplements());
      }
    }
    Set<Candidate> reached = graph.from(candidates.stream()
        .filter(c -> roots.contains(c.source().name())).toList());
    return candidates.stream().filter(reached::contains).toList();
  }

  /** Every JSON resource in the {@code package/} folder of each source, in closure order. */
  private static List<Candidate> collect(List<NpmPackage> sources, int[] skipped)
      throws IOException {
    List<Candidate> out = new ArrayList<>();
    for (NpmPackage p : sources) {
      for (PackageFolders.Folder folder : PackageFolders.of(p)) {
        if (!folder.isPackageRoot()) {
          continue;
        }
        for (String name : folder.files()) {
          byte[] content = name.endsWith(".json") ? folder.read(name) : null;
          ResourceInfo info = content == null ? null : ResourceInfo.read(content);
          if (info == null || !info.isResource()) {
            skipped[0]++;
            continue;
          }
          out.add(new Candidate(p, name, info));
        }
      }
    }
    return out;
  }

  private static byte[] read(Candidate c) throws IOException {
    byte[] content = c.source().getFolders().get("package").fetchFile(c.file());
    if (content == null) {
      throw new IOException("Cannot read " + c.location());
    }
    return content;
  }

  private static byte[] packageJson(MergeIdentity identity, String coreId, String coreVersion,
      String fhirVersion, List<String> sources) {
    JsonObject root = new JsonObject();
    root.addProperty("name", identity.name());
    root.addProperty("version", identity.version());
    root.addProperty("description", "Merged from " + String.join(", ", sources)
        + ". See other/" + MANIFEST_FILE + ".");
    JsonArray fhirVersions = new JsonArray();
    fhirVersions.add(fhirVersion);
    root.add("fhirVersions", fhirVersions);
    root.addProperty("type", "fhir.ig");
    JsonObject deps = new JsonObject();
    deps.addProperty(coreId, coreVersion);
    root.add("dependencies", deps);
    return PackageJson.serialize(root);
  }

  private byte[] manifest(MergeIdentity identity, String fhirVersion, List<String> sources,
      Set<String> reachableFrom, List<String> excluded, List<Duplicate> duplicates, List<CanonicalConflict> versions,
      List<String> versionConflicts, List<String> renamed) {
    JsonObject root = new JsonObject();
    root.addProperty("package", identity.coordinate());
    root.addProperty("fhirVersion", fhirVersion);
    root.addProperty("generator", generator);
    root.add("mergedPackages", strings(sources));
    if (reachableFrom == null) {
      root.addProperty("scope", "all");
    } else {
      root.addProperty("scope", "reachable");
      root.add("roots", strings(new ArrayList<>(new java.util.TreeSet<>(reachableFrom))));
    }
    root.add("notMerged", strings(excluded));
    JsonArray dups = new JsonArray();
    for (Duplicate d : duplicates) {
      JsonObject o = new JsonObject();
      o.addProperty("url", d.url());
      o.add("removed", strings(d.removed()));
      dups.add(o);
    }
    root.add("duplicatesRemoved", dups);
    JsonArray multi = new JsonArray();
    for (CanonicalConflict v : versions) {
      JsonObject o = new JsonObject();
      o.addProperty("url", v.url());
      o.add("keptAll", strings(v.occurrences()));
      multi.add(o);
    }
    root.add("canonicalsInSeveralVersions", multi);
    root.add("renamedFiles", strings(renamed));
    root.add("dependencyVersionsNotHonoured", strings(versionConflicts));
    return PackageJson.serialize(root);
  }

  private static JsonArray strings(List<String> values) {
    JsonArray array = new JsonArray();
    values.forEach(array::add);
    return array;
  }
}
