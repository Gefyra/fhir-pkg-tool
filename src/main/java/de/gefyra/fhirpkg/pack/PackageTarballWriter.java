package de.gefyra.fhirpkg.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
