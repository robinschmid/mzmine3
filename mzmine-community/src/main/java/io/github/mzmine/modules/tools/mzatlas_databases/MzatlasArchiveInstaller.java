package io.github.mzmine.modules.tools.mzatlas_databases;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.ObjDoubleConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jetbrains.annotations.NotNull;

/**
 * Installs releases from {@code .mzatlas} archives into a database folder, as
 * {@code <folder>/<database_id>/}: every file is extracted into a fresh directory under
 * {@code <folder>/.staging/} and checked against the SHA-256 in the manifest, and the manifest is
 * written last. Then a release of the same id is moved into {@code .backup/} and the staged release
 * is renamed into place; on failure the previous release is restored. {@code .staging/} and
 * {@code .backup/} hold no manifest at their top level, so they are never listed as releases.
 * Whatever holds the files of the replaced release open must release them first
 * ({@link MzatlasDatabasesHooks#beforeInstall}).
 */
public final class MzatlasArchiveInstaller {

  private static final Logger logger = Logger.getLogger(MzatlasArchiveInstaller.class.getName());

  static final String STAGING_DIR = ".staging";
  static final String BACKUP_DIR = ".backup";
  /**
   * Free space kept beyond the release size for file system overhead.
   */
  private static final long FREE_SPACE_MARGIN = 64L << 20;
  private static final int BUFFER = 1 << 20;
  /**
   * Windows releases a just-unmapped file with a delay; renames retry for about five seconds.
   */
  private static final int MOVE_ATTEMPTS = 20;
  private static final long MOVE_RETRY_MILLIS = 250;

  private MzatlasArchiveInstaller() {
  }

  /**
   * Install one release into a database folder, replacing a release of the same id there.
   *
   * @param release  the release to install
   * @param folder   the database folder; it must exist
   * @param progress receives a description and the progress of this release in {@code [0, 1]}
   * @param canceled polled while extracting; when true the install stops and cleans up
   * @throws IOException           if the release cannot be installed; the folder is as before
   * @throws CancellationException if {@code canceled} turned true; the folder is as before
   */
  public static void install(@NotNull MzatlasArchiveRelease release, @NotNull Path folder,
      @NotNull ObjDoubleConsumer<String> progress, @NotNull BooleanSupplier canceled)
      throws IOException {
    final String id = release.databaseId();
    if (release.problem() != null) {
      throw new IOException(id + ": " + release.problem());
    }
    if (!Files.isDirectory(folder)) {
      throw new IOException("the database folder " + folder + " does not exist");
    }
    checkFreeSpace(folder, release.sizeBytes());

    final Path stagingRoot = folder.resolve(STAGING_DIR);
    final Path staging = stagingRoot.resolve(id + "-" + UUID.randomUUID());
    try (ZipFile zip = new ZipFile(release.archive())) {
      Files.createDirectories(staging);
      extract(zip, release, staging, progress, canceled);
    } catch (IOException | RuntimeException e) {
      deleteTree(staging);
      deleteIfEmpty(stagingRoot);
      throw e;
    }

    progress.accept("Activating " + id + " " + release.databaseVersion(), 1);
    activate(folder, id, staging);
    deleteIfEmpty(stagingRoot);
    logger.info(() -> "installed mzatlas database " + id + " " + release.databaseVersion()
        + " from " + release.archive() + " into " + folder);
  }

  private static void checkFreeSpace(@NotNull Path folder, long sizeBytes) throws IOException {
    final long usable = Files.getFileStore(folder).getUsableSpace();
    if (usable < sizeBytes + FREE_SPACE_MARGIN) {
      throw new IOException(
          "not enough free space in %s: %.2f GB needed, %.2f GB free".formatted(folder,
              MzatlasArchiveInstallRow.gigabytes(sizeBytes + FREE_SPACE_MARGIN),
              MzatlasArchiveInstallRow.gigabytes(usable)));
    }
  }

  /**
   * Extract every component, checking its SHA-256, then the manifest. Files keep the times of
   * their entries, so the installed manifest keeps the release date.
   */
  private static void extract(@NotNull ZipFile zip, @NotNull MzatlasArchiveRelease release,
      @NotNull Path staging, @NotNull ObjDoubleConsumer<String> progress,
      @NotNull BooleanSupplier canceled) throws IOException {
    final String id = release.databaseId();
    final double total = Math.max(1, release.sizeBytes());
    final byte[] buffer = new byte[BUFFER];
    final MessageDigest sha256 = sha256();
    long done = 0;
    for (final MzatlasReleaseManifest.Component component : release.manifest().components()) {
      final String entryName = release.componentEntries().get(component.path());
      if (entryName == null) {
        throw new IOException(release.archive().getName() + " lacks " + component.path());
      }
      final ZipEntry entry = entry(zip, entryName);
      final Path target = inside(staging, component.path());
      Files.createDirectories(target.getParent());
      progress.accept("Extracting " + id + ": " + component.path(), done / total);
      sha256.reset();
      try (InputStream in = zip.getInputStream(entry); OutputStream out = Files.newOutputStream(
          target)) {
        int read;
        while ((read = in.read(buffer)) >= 0) {
          if (canceled.getAsBoolean()) {
            throw new CancellationException("canceled");
          }
          out.write(buffer, 0, read);
          sha256.update(buffer, 0, read);
          done += read;
          progress.accept("Extracting " + id + ": " + component.path(), done / total);
        }
      }
      if (!HexFormat.of().formatHex(sha256.digest()).equals(component.sha256())) {
        throw new IOException(
            component.path() + " in " + release.archive().getName() + " is damaged: its SHA-256"
                + " differs from the manifest");
      }
      setTime(target, entry);
    }
    final Path manifest = staging.resolve(MzatlasReleaseManifest.FILE_NAME);
    Files.write(manifest, release.manifest().bytes());
    setTime(manifest, entry(zip, release.manifestEntry()));
  }

  /**
   * Swap the staged release into place: back up a release of the same id, rename the staging
   * directory. Restores the previous release on failure.
   */
  private static void activate(@NotNull Path folder, @NotNull String id, @NotNull Path staging)
      throws IOException {
    final Path releaseDir = folder.resolve(id);
    Path backup = null;
    try {
      if (Files.exists(releaseDir)) {
        backup = folder.resolve(BACKUP_DIR).resolve(id + "-" + UUID.randomUUID());
        Files.createDirectories(backup.getParent());
        move(releaseDir, backup);
      }
      move(staging, releaseDir);
    } catch (IOException | RuntimeException e) {
      deleteTree(staging);
      if (backup != null) {
        final Path from = backup;
        try {
          move(from, releaseDir);
        } catch (IOException | RuntimeException restoreFailure) {
          e.addSuppressed(restoreFailure);
        }
      }
      deleteIfEmpty(folder.resolve(BACKUP_DIR));
      throw e;
    }
    if (backup != null) {
      try {
        deleteTree(backup);
        deleteIfEmpty(backup.getParent());
      } catch (IOException e) {
        logger.log(Level.WARNING,
            "could not delete the replaced release of " + id + " in " + backup, e);
      }
    }
  }

  /**
   * Rename within the folder's file system, retrying while Windows still holds the files of a
   * process that just released them.
   */
  private static void move(@NotNull Path from, @NotNull Path to) throws IOException {
    for (int attempt = 1; ; attempt++) {
      try {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        return;
      } catch (NoSuchFileException e) {
        throw e;
      } catch (FileSystemException e) {
        if (attempt >= MOVE_ATTEMPTS) {
          throw new IOException("could not move " + from + " to " + to
              + ": a program may still use its files (" + e.getMessage() + ")", e);
        }
        try {
          Thread.sleep(MOVE_RETRY_MILLIS);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IOException("interrupted while moving " + from, interrupted);
        }
      }
    }
  }

  /**
   * @return {@code path} resolved inside {@code root}; the manifest checks paths already, this is a
   * second guard against entries that leave the release
   */
  private static @NotNull Path inside(@NotNull Path root, @NotNull String path)
      throws IOException {
    final Path target = root.resolve(path).normalize();
    if (!target.startsWith(root.normalize()) || target.equals(root.normalize())) {
      throw new IOException("unsafe component path " + path);
    }
    return target;
  }

  private static @NotNull ZipEntry entry(@NotNull ZipFile zip, @NotNull String name)
      throws IOException {
    final ZipEntry entry = zip.getEntry(name);
    if (entry == null) {
      throw new IOException(zip.getName() + " lacks " + name);
    }
    return entry;
  }

  private static void setTime(@NotNull Path file, @NotNull ZipEntry entry) throws IOException {
    final FileTime time = entry.getLastModifiedTime();
    if (time != null) {
      Files.setLastModifiedTime(file, time);
    }
  }

  private static @NotNull MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      // every Java platform provides SHA-256
      throw new IllegalStateException(e);
    }
  }

  private static void deleteTree(@NotNull Path root) throws IOException {
    if (!Files.exists(root)) {
      return;
    }
    try (Stream<Path> paths = Files.walk(root)) {
      for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void deleteIfEmpty(@NotNull Path directory) {
    try {
      Files.deleteIfExists(directory);
    } catch (DirectoryNotEmptyException e) {
      // other installs or leftovers remain
    } catch (IOException e) {
      logger.log(Level.FINE, "could not delete " + directory, e);
    }
  }
}
