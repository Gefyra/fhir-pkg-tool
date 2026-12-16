package de.gefyra.fhirpkg.pack;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

/**
 * Writes a FHIR NPM package tarball whose bytes depend only on the entries passed in.
 *
 * <p>Every entry gets the same modification time (the one {@code npm pack} uses), mode
 * {@code 0644}, uid/gid {@code 0} and empty owner names, so neither the build time nor the local
 * user leaks into the archive. Callers add entries in a fixed order. The gzip stream carries no
 * timestamp or file name; whether two runtimes produce identical compressed bytes depends on their
 * zlib, the uncompressed tar stream is identical everywhere.
 */
public final class PackageTarball implements AutoCloseable {

  /** The fixed timestamp npm uses for reproducible tarballs. */
  public static final Instant FIXED_MTIME = Instant.parse("1985-10-26T08:15:00Z");

  private static final int FILE_MODE = 0100644;

  private final Path target;
  private final Path temp;
  private final MessageDigest digest;
  private final TarArchiveOutputStream tar;
  private boolean closed;

  /** The written file: where it is, how large it is and its SHA-256. */
  public record Written(Path file, long size, String sha256) {
  }

  private PackageTarball(Path target) throws IOException {
    this.target = target;
    Files.createDirectories(target.toAbsolutePath().getParent());
    this.temp = Files.createTempFile(target.toAbsolutePath().getParent(),
        "." + target.getFileName(), ".tmp");
    try {
      this.digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
    OutputStream file = new DigestOutputStream(
        new BufferedOutputStream(Files.newOutputStream(temp)), digest);
    GZIPOutputStream gzip = new GZIPOutputStream(file, 64 * 1024) {
      {
        def.setLevel(Deflater.BEST_COMPRESSION);
      }
    };
    this.tar = new TarArchiveOutputStream(gzip, StandardCharsets.UTF_8.name());
    // FHIR file names are often longer than the 100 bytes of a plain ustar header.
    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
    tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
  }

  /**
   * Starts a tarball that replaces {@code target} once {@link #finish()} succeeds. Until then the
   * content goes to a temporary file next to it, so an aborted run never leaves a truncated
   * package behind.
   */
  public static PackageTarball create(Path target) throws IOException {
    return new PackageTarball(target);
  }

  public void add(String path, byte[] content) throws IOException {
    TarArchiveEntry entry = new TarArchiveEntry(path, true);
    entry.setSize(content.length);
    entry.setMode(FILE_MODE);
    entry.setLastModifiedTime(FileTime.from(FIXED_MTIME));
    entry.setUserId(0);
    entry.setGroupId(0);
    entry.setUserName("");
    entry.setGroupName("");
    tar.putArchiveEntry(entry);
    tar.write(content);
    tar.closeArchiveEntry();
  }

  /** Completes the archive and moves it into place. */
  public Written finish() throws IOException {
    tar.finish();
    tar.close();
    closed = true;
    try {
      Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.ATOMIC_MOVE);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
    }
    return new Written(target, Files.size(target), HexFormat.of().formatHex(digest.digest()));
  }

  /** Discards an unfinished archive; a no-op after {@link #finish()}. */
  @Override
  public void close() throws IOException {
    if (closed) {
      return;
    }
    closed = true;
    try {
      tar.close();
    } finally {
      Files.deleteIfExists(temp);
    }
  }
}
