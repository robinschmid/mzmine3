package io.github.mzmine.modules.tools.mzatlas_databases;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jetbrains.annotations.NotNull;

/**
 * A release installed in a database folder: a subfolder holding a {@code manifest.json}.
 *
 * @param folder   the database folder
 * @param manifest the installed manifest
 * @param date     when the release was last updated, as its manifest states; for older releases
 *                 without that, the time of the manifest file, which the archive install keeps
 *                 from the archive
 */
public record MzatlasInstalledRelease(@NotNull File folder,
                                      @NotNull MzatlasReleaseManifest manifest,
                                      @NotNull Instant date) {

  private static final Logger logger = Logger.getLogger(MzatlasInstalledRelease.class.getName());

  /**
   * @return the database id
   */
  public @NotNull String databaseId() {
    return manifest.databaseId();
  }

  /**
   * @return the release version
   */
  public @NotNull String databaseVersion() {
    return manifest.databaseVersion();
  }

  /**
   * Find the releases installed in database folders. Folders that do not exist and unreadable
   * manifests are skipped.
   *
   * @param folders the database folders, in the order the engine scans them
   * @return the releases, by folder in the given order, by id within a folder
   */
  public static @NotNull List<MzatlasInstalledRelease> scan(@NotNull List<File> folders) {
    final List<MzatlasInstalledRelease> releases = new ArrayList<>();
    for (final File folder : folders) {
      if (!folder.isDirectory()) {
        continue;
      }
      final List<Path> manifests = new ArrayList<>();
      try (DirectoryStream<Path> children = Files.newDirectoryStream(folder.toPath())) {
        for (final Path child : children) {
          final Path manifest = child.resolve(MzatlasReleaseManifest.FILE_NAME);
          if (Files.isRegularFile(manifest)) {
            manifests.add(manifest);
          }
        }
      } catch (IOException e) {
        logger.log(Level.WARNING, "cannot list the mzatlas database folder " + folder, e);
        continue;
      }
      manifests.sort(null);
      for (final Path manifest : manifests) {
        try {
          final MzatlasReleaseManifest parsed = MzatlasReleaseManifest.parse(
              Files.readAllBytes(manifest));
          releases.add(new MzatlasInstalledRelease(folder, parsed,
              parsed.updatedAtOr(Files.getLastModifiedTime(manifest).toInstant())));
        } catch (IOException e) {
          logger.log(Level.WARNING, "skipping the unreadable mzatlas manifest " + manifest, e);
        }
      }
    }
    return releases;
  }
}
