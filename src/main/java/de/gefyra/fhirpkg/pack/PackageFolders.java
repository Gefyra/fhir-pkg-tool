package de.gefyra.fhirpkg.pack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.utilities.npm.NpmPackage;

/**
 * The folders of a loaded package as they appear in a tarball ({@code package},
 * {@code package/example}, ...), independent of whether the package was read from a tarball or
 * from a cache folder, and of the platform's path separator.
 */
public final class PackageFolders {

  /** The manifest of the {@code package} folder. */
  public static final String PACKAGE_JSON = "package.json";

  /** The resource index of a folder; regenerated for every written folder. */
  public static final String INDEX_JSON = ".index.json";

  /**
   * An OID index some publishers ship. It maps OIDs to the files of the folder, so it stays valid
   * as long as the set of files does; it is copied by per-package output and dropped when merging.
   */
  public static final String OIDS_JSON = ".oids.json";

  private PackageFolders() {
  }

  /**
   * One folder of a package.
   *
   * @param tarPath the folder path inside the tarball, e.g. {@code package/example}
   * @param files the content files, sorted; never {@code package.json} or index files
   */
  public record Folder(String tarPath, List<String> files, NpmPackage.NpmPackageFolder source) {

    public boolean isPackageRoot() {
      return "package".equals(tarPath);
    }

    public byte[] read(String file) throws IOException {
      return source.fetchFile(file);
    }
  }

  /**
   * The folders of {@code pkg}, {@code package} first and the rest sorted by path.
   *
   * <p>{@code listFiles()} already leaves out {@code package.json}, {@code .index.json} and the
   * SQLite indexes ({@code .index.db}, {@code .oids.db}) the package cache creates next to them,
   * as well as an OID index ({@code .oids.json}); see {@link #OIDS_JSON}.
   */
  public static List<Folder> of(NpmPackage pkg) {
    List<Folder> folders = new ArrayList<>();
    for (Map.Entry<String, NpmPackage.NpmPackageFolder> e : pkg.getFolders().entrySet()) {
      String raw = e.getKey().replace('\\', '/');
      if (raw.endsWith("$root")) {
        // Loose files next to the package/ directory of a cache folder; not package content.
        continue;
      }
      String tarPath = raw.equals("package") || raw.startsWith("package/") ? raw : "package/" + raw;
      folders.add(new Folder(tarPath, List.copyOf(e.getValue().listFiles()), e.getValue()));
    }
    folders.sort(Comparator.comparing((Folder f) -> !f.isPackageRoot())
        .thenComparing(Folder::tarPath));
    return folders;
  }

  /** The raw {@code package/package.json} of {@code pkg}, as stored in the package. */
  public static byte[] packageJson(NpmPackage pkg) throws IOException {
    NpmPackage.NpmPackageFolder root = pkg.getFolders().get("package");
    byte[] bytes = root == null ? null : root.fetchFile(PACKAGE_JSON);
    if (bytes == null) {
      throw new IOException("package/package.json not found in " + pkg.name() + "#"
          + pkg.version());
    }
    return bytes;
  }
}
