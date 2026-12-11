package io.github.mzmine.modules.tools.mzatlas_databases;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Reads {@code .mzatlas} archives: zip files with one or more database releases, each a folder
 * with its {@code manifest.json}, or a single release at the archive root. Only the manifests and
 * the files they list are read; anything else in the archive is ignored.
 */
public final class MzatlasArchive {

  /**
   * The file extension of mzatlas archives, without the dot.
   */
  public static final String EXTENSION = "mzatlas";

  private MzatlasArchive() {
  }

  /**
   * @param file a file
   * @return true if the file has the {@code .mzatlas} extension
   */
  public static boolean isArchive(@NotNull File file) {
    return file.getName().toLowerCase(Locale.ROOT).endsWith("." + EXTENSION);
  }

  /**
   * Read the releases of an archive.
   *
   * @param archive the {@code .mzatlas} file
   * @return its releases, in the order of their manifests in the archive
   * @throws IOException if the file is not a zip archive, holds an invalid manifest, or holds no
   *                     release
   */
  public static @NotNull List<MzatlasArchiveRelease> read(@NotNull File archive)
      throws IOException {
    try (ZipFile zip = new ZipFile(archive)) {
      // decision: tools on Windows may store '\' separators; compare names with '/'
      final Map<String, ZipEntry> entries = new LinkedHashMap<>();
      for (final Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements(); ) {
        final ZipEntry entry = all.nextElement();
        if (!entry.isDirectory()) {
          entries.putIfAbsent(normalize(entry.getName()), entry);
        }
      }
      final List<MzatlasArchiveRelease> releases = new ArrayList<>();
      for (final String name : entries.keySet()) {
        final String prefix = releasePrefix(name);
        if (prefix != null) {
          releases.add(readRelease(archive, zip, entries, prefix));
        }
      }
      if (releases.isEmpty()) {
        throw new IOException(
            "no mzatlas database in " + archive.getName() + ": no folder with a "
                + MzatlasReleaseManifest.FILE_NAME);
      }
      return releases;
    }
  }

  /**
   * @return the release folder prefix ("" or "folder/") if {@code name} is a release manifest at
   * the archive root or one folder below it, otherwise {@code null}
   */
  private static @Nullable String releasePrefix(@NotNull String name) {
    if (name.equals(MzatlasReleaseManifest.FILE_NAME)) {
      return "";
    }
    final int slash = name.indexOf('/');
    final boolean oneLevel = slash > 0 && name.indexOf('/', slash + 1) < 0;
    final String folder = oneLevel ? name.substring(0, slash) : "";
    // decision: macOS archives carry resource forks in __MACOSX/, never releases
    if (oneLevel && name.endsWith("/" + MzatlasReleaseManifest.FILE_NAME) && !folder.startsWith(
        ".") && !folder.equals("__MACOSX")) {
      return folder + "/";
    }
    return null;
  }

  private static @NotNull MzatlasArchiveRelease readRelease(@NotNull File archive,
      @NotNull ZipFile zip, @NotNull Map<String, ZipEntry> entries, @NotNull String prefix)
      throws IOException {
    final ZipEntry manifestEntry = entries.get(prefix + MzatlasReleaseManifest.FILE_NAME);
    final MzatlasReleaseManifest manifest;
    try {
      manifest = MzatlasReleaseManifest.parse(
          readSmall(zip, manifestEntry, MzatlasReleaseManifest.MAX_BYTES));
    } catch (IOException e) {
      throw new IOException(
          "invalid manifest " + manifestEntry.getName() + " in " + archive.getName() + ": "
              + e.getMessage(), e);
    }

    final List<String> missing = new ArrayList<>();
    long size = Math.max(0, manifestEntry.getSize());
    final Map<String, String> componentEntries = new HashMap<>();
    for (final MzatlasReleaseManifest.Component component : manifest.components()) {
      final ZipEntry entry = entries.get(prefix + component.path());
      if (entry == null) {
        missing.add(component.path());
        continue;
      }
      componentEntries.put(component.path(), entry.getName());
      size += Math.max(0, entry.getSize());
    }

    final Instant date = manifest.updatedAtOr(manifestEntry.getLastModifiedTime() != null
        ? manifestEntry.getLastModifiedTime().toInstant() : Instant.EPOCH);
    final String problem = missing.isEmpty() ? null
        : "The archive lacks " + String.join(", ", missing);
    return new MzatlasArchiveRelease(archive, manifest, manifestEntry.getName(),
        Map.copyOf(componentEntries), date, size, problem);
  }

  /**
   * Read a small entry, failing if it is larger than {@code maxBytes}.
   *
   * @param zip      the archive
   * @param entry    the entry
   * @param maxBytes the largest accepted size
   * @return the entry's bytes
   * @throws IOException if the entry cannot be read or is too large
   */
  static byte @NotNull [] readSmall(@NotNull ZipFile zip, @NotNull ZipEntry entry, int maxBytes)
      throws IOException {
    try (InputStream in = zip.getInputStream(entry)) {
      final byte[] bytes = in.readNBytes(maxBytes + 1);
      if (bytes.length > maxBytes) {
        throw new IOException(entry.getName() + " is larger than " + maxBytes + " bytes");
      }
      return bytes;
    }
  }

  private static @NotNull String normalize(@NotNull String name) {
    return name.replace('\\', '/');
  }
}
