package io.github.mzmine.modules.tools.mzatlas_databases;

import java.io.File;
import java.time.Instant;
import java.util.Map;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * One database release inside a {@code .mzatlas} archive ({@link MzatlasArchive}).
 *
 * @param archive          the archive file
 * @param manifest         the release manifest
 * @param manifestEntry    the zip entry name of the manifest
 * @param componentEntries the zip entry name of each component, by its path in the manifest
 * @param date             when the release was last updated, as its manifest states; for older
 *                         releases without that, the time of the manifest entry
 * @param sizeBytes        the installed size: the manifest and every component, uncompressed
 * @param problem          why the release cannot be installed, or {@code null} if it can
 */
public record MzatlasArchiveRelease(@NotNull File archive, @NotNull MzatlasReleaseManifest manifest,
                                    @NotNull String manifestEntry,
                                    @NotNull Map<String, String> componentEntries,
                                    @NotNull Instant date, long sizeBytes,
                                    @Nullable String problem) {

  /**
   * @return the database id, also the name of the installed release folder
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
   * @return true if the release can be installed
   */
  public boolean isInstallable() {
    return problem == null;
  }
}
