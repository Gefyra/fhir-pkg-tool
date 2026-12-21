package de.gefyra.fhirpkg.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.hl7.fhir.utilities.npm.NpmPackage;
import org.hl7.fhir.utilities.npm.NpmPackageIndexBuilder;

/**
 * Per-package output: writes every package of a resolved closure as its own tarball.
 *
 * <p>Each tarball is the complete original package under its original identity. Three things
 * differ from the published file: every StructureDefinition in {@code package/} carries a snapshot,
 * the dependency versions in {@code package.json} name the versions that are part of the output
 * (see {@link DependencyPinning}), and each folder's {@code .index.json} is rebuilt from the
 * written files so it cannot disagree with them. A file whose name the HL7 library refuses in a
 * tarball is renamed (see {@link EntryNames}).
 */
public final class PackageTarballWriter {

  private final SnapshotStep snapshots;
  private final boolean forceSnapshot;

  public PackageTarballWriter(SnapshotStep snapshots, boolean forceSnapshot) {
    this.snapshots = snapshots;
    this.forceSnapshot = forceSnapshot;
  }

  /** Package id to version for every package of {@code closure}. */
  public static Map<String, String> versionsByName(List<NpmPackage> closure) {
    Map<String, String> versions = new LinkedHashMap<>();
    for (NpmPackage p : closure) {
      versions.putIfAbsent(p.name(), p.version());
    }
    return versions;
  }

  /**
   * {@code packed} ordered so that every package comes after the packages it depends on. The HL7
   * validator resolves the dependencies of an {@code -ig} package as soon as it loads it, so offline
   * the files have to be given in this order. Otherwise the input order is kept; a dependency cycle
   * is broken where it is met.
   */
  public static List<PackedPackage> dependencyOrder(List<PackedPackage> packed) {
    Map<String, PackedPackage> byName = new LinkedHashMap<>();
    packed.forEach(p -> byName.putIfAbsent(p.name(), p));
    List<PackedPackage> ordered = new ArrayList<>();
    Set<String> visited = new HashSet<>();
    for (PackedPackage p : packed) {
      visit(p, byName, visited, ordered);
    }
    return ordered;
  }

  private static void visit(PackedPackage p, Map<String, PackedPackage> byName,
      Set<String> visited, List<PackedPackage> ordered) {
    if (!visited.add(p.name())) {
      return;
    }
    for (DependencyPinning.Change c : p.dependencyChanges()) {
      PackedPackage dep = byName.get(c.dependency());
      if (dep != null) {
        visit(dep, byName, visited, ordered);
      }
    }
    ordered.add(p);
  }

  /** Writes one tarball per package of {@code closure} into {@code dir}, in closure order. */
  public List<PackedPackage> writeAll(List<NpmPackage> closure, Path dir) throws IOException {
    Map<String, String> available = versionsByName(closure);
    List<PackedPackage> written = new ArrayList<>();
    for (NpmPackage p : closure) {
      written.add(write(p, available, dir.resolve(PackedPackage.fileName(p.name(), p.version()))));
    }
    return written;
  }

  /**
   * Writes {@code pkg} to {@code target}.
   *
   * @param available package id to version for every package that is part of the output
   */
  public PackedPackage write(NpmPackage pkg, Map<String, String> available, Path target)
      throws IOException {
    byte[] packageJson = PackageFolders.packageJson(pkg);
    DependencyPinning.Result pinning =
        DependencyPinning.pin(PackageJson.dependencies(packageJson), available);
    byte[] writtenPackageJson = PackageJson.withDependencies(packageJson,
        pinning.dependencies());

    SnapshotPass pass = new SnapshotPass(snapshots, forceSnapshot);
    String coordinate = pkg.name() + "#" + pkg.version();
    List<String> renamed = new ArrayList<>();
    PackageTarball.Written file;
    try (PackageTarball tgz = PackageTarball.create(target)) {
      tgz.add("package/" + PackageFolders.PACKAGE_JSON, writtenPackageJson);
      for (PackageFolders.Folder folder : PackageFolders.of(pkg)) {
        String tarPath = folder.tarPath();
        if (EntryNames.isRefused(tarPath)) {
          tarPath = EntryNames.collapseDots(tarPath);
          renamed.add(coordinate + "/" + folder.tarPath() + "/ -> " + tarPath + "/");
        }
        // Original name -> written name, written in the order of the written names.
        Map<String, String> names = EntryNames.forFolder(folder.files());
        TreeMap<String, String> byWrittenName = new TreeMap<>();
        names.forEach((original, written) -> byWrittenName.put(written, original));

        NpmPackageIndexBuilder index = new NpmPackageIndexBuilder();
        index.start(null);
        for (Map.Entry<String, String> e : byWrittenName.entrySet()) {
          String name = e.getValue();
          byte[] content = folder.read(name);
          if (content == null) {
            continue;
          }
          if (!name.equals(e.getKey())) {
            renamed.add(coordinate + "/" + folder.tarPath() + "/" + name + " -> " + e.getKey());
          }
          if (folder.isPackageRoot() && name.endsWith(".json")) {
            ResourceInfo info = ResourceInfo.read(content);
            if (info.isStructureDefinition()) {
              content = pass.process(coordinate + "/" + name, content, info);
            }
          }
          index.seeFile(e.getKey(), content);
          tgz.add(tarPath + "/" + e.getKey(), content);
        }
        tgz.add(tarPath + "/" + PackageFolders.INDEX_JSON,
            index.build().getBytes(StandardCharsets.UTF_8));
        byte[] oids = folder.read(PackageFolders.OIDS_JSON);
        // An OID index names files; once a file of the folder was renamed it may point nowhere.
        if (oids != null && names.entrySet().stream()
            .allMatch(n -> n.getKey().equals(n.getValue()))) {
          tgz.add(tarPath + "/" + PackageFolders.OIDS_JSON, oids);
        }
      }
      file = tgz.finish();
    }
    return new PackedPackage(pkg.name(), pkg.version(), file, pass.structureDefinitions,
        pass.generated, pass.failed, List.copyOf(pass.withoutSnapshot), pinning.changes(),
        List.copyOf(renamed));
  }
}
