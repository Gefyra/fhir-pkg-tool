package de.gefyra.fhirpkg.pack;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.gefyra.fhirpkg.testsupport.PackFixtures;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.hl7.fhir.utilities.npm.NpmPackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PackageTarballTest {

  // Longer than the 100 bytes a plain ustar header can hold, so it needs an extended header.
  private static final String LONG_NAME = "package/StructureDefinition-"
      + "a-rather-long-profile-name-that-goes-on-and-on-well-beyond-one-hundred-bytes.json";

  @Test
  void sameEntriesGiveIdenticalBytes(@TempDir Path dir) throws Exception {
    PackageTarball.Written first = write(dir.resolve("a.tgz"));
    Thread.sleep(1100); // a different second, in case a timestamp leaked into a header
    PackageTarball.Written second = write(dir.resolve("b.tgz"));

    assertEquals(first.sha256(), second.sha256());
    assertArrayEquals(Files.readAllBytes(first.file()), Files.readAllBytes(second.file()));
  }

  @Test
  void everyHeaderCarriesFixedTimeAndNoOwner(@TempDir Path dir) throws Exception {
    PackageTarball.Written written = write(dir.resolve("a.tgz"));

    List<RawHeader> headers = rawHeaders(Files.readAllBytes(written.file()));
    // package.json, the long-named file and the extended header in front of it.
    assertEquals(3, headers.size(), headers.toString());
    long fixed = PackageTarball.FIXED_MTIME.getEpochSecond();
    for (RawHeader h : headers) {
      assertEquals(fixed, h.mtime(), h.toString());
      assertEquals("", h.uname(), h.toString());
      assertEquals("", h.gname(), h.toString());
    }
  }

  @Test
  void hl7LibraryReadsTheTarball(@TempDir Path dir) throws Exception {
    PackageTarball.Written written = write(dir.resolve("a.tgz"));

    try (InputStream in = Files.newInputStream(written.file())) {
      NpmPackage pkg = NpmPackage.fromPackage(in);
      assertEquals("demo.pkg", pkg.name());
      assertTrue(pkg.getFolders().get("package").listFiles()
          .contains(LONG_NAME.substring("package/".length())));
    }
    assertEquals(List.of("package/package.json", LONG_NAME),
        List.copyOf(PackFixtures.entries(written.file()).keySet()));
  }

  @Test
  void unfinishedTarballLeavesNoFileBehind(@TempDir Path dir) throws Exception {
    Path target = dir.resolve("a.tgz");
    try (PackageTarball tgz = PackageTarball.create(target)) {
      tgz.add("package/package.json", "{}".getBytes(StandardCharsets.UTF_8));
    }
    assertFalse(Files.exists(target));
    try (var files = Files.list(dir)) {
      assertEquals(0, files.count());
    }
  }

  private static PackageTarball.Written write(Path target) throws IOException {
    try (PackageTarball tgz = PackageTarball.create(target)) {
      tgz.add("package/package.json",
          "{\"name\":\"demo.pkg\",\"version\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8));
      tgz.add(LONG_NAME, PackFixtures.patientProfile("Long").getBytes(StandardCharsets.UTF_8));
      return tgz.finish();
    }
  }

  private record RawHeader(String name, char type, long mtime, String uname, String gname) {
  }

  /** Reads the 512-byte tar headers directly, including extended (PAX) headers. */
  private static List<RawHeader> rawHeaders(byte[] tgz) throws IOException {
    byte[] tar;
    try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(tgz))) {
      tar = in.readAllBytes();
    }
    List<RawHeader> out = new ArrayList<>();
    int pos = 0;
    while (pos + 512 <= tar.length) {
      if (tar[pos] == 0) {
        break; // end-of-archive marker
      }
      String name = field(tar, pos, 100);
      long size = Long.parseLong(field(tar, pos + 124, 12).trim(), 8);
      long mtime = Long.parseLong(field(tar, pos + 136, 12).trim(), 8);
      char type = (char) tar[pos + 156];
      out.add(new RawHeader(name, type, mtime, field(tar, pos + 265, 32),
          field(tar, pos + 297, 32)));
      pos += 512 + (int) ((size + 511) / 512) * 512;
    }
    return out;
  }

  private static String field(byte[] block, int offset, int length) {
    int end = offset;
    while (end < offset + length && block[end] != 0) {
      end++;
    }
    return new String(block, offset, end - offset, StandardCharsets.US_ASCII);
  }
}
