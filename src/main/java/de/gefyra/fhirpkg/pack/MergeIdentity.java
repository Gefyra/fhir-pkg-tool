package de.gefyra.fhirpkg.pack;

import org.hl7.fhir.utilities.npm.NpmPackage;

/** The identity a merged package is written under, given as {@code <name>@<version>}. */
public record MergeIdentity(String name, String version) {

  /**
   * Parses {@code <name>@<version>}; both parts are required and must be valid as an NPM package
   * name and version.
   *
   * @throws IllegalArgumentException with a message fit for the user
   */
  public static MergeIdentity parse(String value) {
    String v = value == null ? "" : value.trim();
    int at = v.lastIndexOf('@');
    if (at <= 0 || at == v.length() - 1) {
      throw new IllegalArgumentException(
          "--merge-as needs <name>@<version>, e.g. example.validation.bundle@1.0.0 (got '" + v
              + "')");
    }
    String name = v.substring(0, at).trim();
    String version = v.substring(at + 1).trim();
    if (!NpmPackage.isValidName(name)) {
      throw new IllegalArgumentException("--merge-as: '" + name + "' is not a valid package name");
    }
    if (!NpmPackage.isValidVersion(version)) {
      throw new IllegalArgumentException(
          "--merge-as: '" + version + "' is not a valid package version");
    }
    return new MergeIdentity(name, version);
  }

  public String coordinate() {
    return name + "#" + version;
  }
}
