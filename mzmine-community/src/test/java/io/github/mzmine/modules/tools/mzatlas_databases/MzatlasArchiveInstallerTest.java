package io.github.mzmine.modules.tools.mzatlas_databases;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MzatlasArchiveInstallerTest {

  private static final Instant BUILT = Instant.parse("2026-12-10T22:35:00Z");

  @TempDir
  Path root;

  /**
   * The files of a release, by path. The archive entries carry {@code date}; the manifest states
   * it as the update time unless {@code statesDate} is false, as in older releases.
   */
  private record Release(String id, String version, Map<String, byte[]> files, Instant date,
                         boolean statesDate) {

    static Release of(String id, String version, Instant date, String content) {
      final Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("catalog.mzcat", ("catalog " + content).getBytes(StandardCharsets.UTF_8));
      files.put("spectra/a.mzspec", ("spectra " + content).getBytes(StandardCharsets.UTF_8));
      files.put("indexes/a.mzidx", ("index " + content).getBytes(StandardCharsets.UTF_8));
      return new Release(id, version, files, date, true);
    }

    Release withoutStatedDate() {
      return new Release(id, version, files, date, false);
    }

    byte[] manifest() {
      return manifest(statesDate ? "\"" + date + "\"" : null);
    }

    /**
     * @param updatedAt the JSON value of the update time, or null to leave it out
     */
    byte[] manifest(String updatedAt) {
      return """
          {"schema": 2, "database_id": "%s", "database_version": "%s",%s
           "catalog": {"file": "catalog.mzcat", "sha256": "%s", "n_compounds": 2},
           "shards": [{"asset_file": "spectra/a.mzspec", "asset_sha256": "%s",
             "indexes": [{"file": "indexes/a.mzidx", "sha256": "%s"}]}]}
          """.formatted(id, version, updatedAt == null ? "" : " \"updated_at\": " + updatedAt + ",",
          sha(files.get("catalog.mzcat")), sha(files.get("spectra/a.mzspec")),
          sha(files.get("indexes/a.mzidx"))).getBytes(StandardCharsets.UTF_8);
    }
  }

  @Test
  void readsAReleaseWithItsDateAndSize() throws IOException {
    final Release release = Release.of("testdb", "20261210", BUILT, "v1");
    final File archive = archive("testdb.mzatlas", release, "testdb/");

    final List<MzatlasArchiveRelease> releases = MzatlasArchive.read(archive);
    assertEquals(1, releases.size());
    final MzatlasArchiveRelease read = releases.getFirst();
    assertEquals("testdb", read.databaseId());
    assertEquals("20261210", read.databaseVersion());
    assertEquals(BUILT, read.date());
    assertNull(read.problem());
    final long size = release.manifest().length + release.files().values().stream()
        .mapToLong(bytes -> bytes.length).sum();
    assertEquals(size, read.sizeBytes());
    assertTrue(MzatlasArchive.isArchive(archive));
    assertFalse(MzatlasArchive.isArchive(root.resolve("testdb.zip").toFile()));
  }

  @Test
  void theUpdateTimeComesFromTheManifest() throws IOException {
    final Release release = Release.of("testdb", "20261210", BUILT, "v1");
    final Map<String, byte[]> entries = new LinkedHashMap<>();
    entries.put("testdb/manifest.json", release.manifest());
    release.files().forEach((path, bytes) -> entries.put("testdb/" + path, bytes));
    final File archive = root.resolve("copied.mzatlas").toFile();
    // the archive was packed a day after the build
    zip(archive, entries, BUILT.plusSeconds(86_400));

    final MzatlasArchiveRelease read = MzatlasArchive.read(archive).getFirst();
    assertEquals(BUILT, read.manifest().updatedAt());
    assertEquals(BUILT, read.date());
    final Path folder = Files.createDirectories(root.resolve("library"));
    install(archive, folder);
    final MzatlasInstalledRelease installed = MzatlasInstalledRelease.scan(
        List.of(folder.toFile())).getFirst();
    assertEquals(BUILT, installed.date());
  }

  @Test
  void releasesThatStateNoUpdateTimeUseTheManifestFileTime() throws IOException {
    final Release release = Release.of("testdb", "20261120", BUILT, "v1").withoutStatedDate();
    final MzatlasArchiveRelease read = MzatlasArchive.read(
        archive("old.mzatlas", release, "testdb/")).getFirst();
    assertNull(read.manifest().updatedAt());
    assertEquals(BUILT, read.date());
    final Path folder = Files.createDirectories(root.resolve("library"));
    MzatlasArchiveInstaller.install(read, folder, (_, _) -> {
    }, () -> false);
    assertEquals(BUILT, MzatlasInstalledRelease.scan(List.of(folder.toFile())).getFirst().date());
  }

  @Test
  void anInvalidUpdateTimeIsRejected() {
    final Release release = Release.of("testdb", "1", BUILT, "v1");
    for (final String invalid : List.of("\"2026-12-10\"", "\"yesterday\"", "1797010325",
        "\"\"")) {
      assertThrows(IOException.class, () -> MzatlasReleaseManifest.parse(release.manifest(invalid)),
          invalid);
    }
  }

  @Test
  void installsIntoTheFolder() throws IOException {
    final Release release = Release.of("testdb", "20261210", BUILT, "v1");
    final File archive = archive("testdb.mzatlas", release, "testdb/");
    final Path folder = Files.createDirectories(root.resolve("library"));

    install(archive, folder);

    assertReleaseInstalled(folder, release);
    try (Stream<Path> files = Files.list(folder)) {
      assertEquals(List.of(folder.resolve("testdb")), files.toList());
    }

    final List<MzatlasInstalledRelease> installed = MzatlasInstalledRelease.scan(
        List.of(folder.toFile(), root.resolve("unplugged").toFile()));
    assertEquals(1, installed.size());
    assertEquals(BUILT, installed.getFirst().date());
    assertEquals(MzatlasInstallStatus.SAME,
        MzatlasInstallStatus.of(MzatlasArchive.read(archive).getFirst(), installed.getFirst()));
  }

  @Test
  void anUpdateReplacesTheRelease() throws IOException {
    final Path folder = Files.createDirectories(root.resolve("library"));
    final Release old = Release.of("testdb", "20261120", BUILT, "v1");
    install(archive("old.mzatlas", old, "testdb/"), folder);

    final Release update = Release.of("testdb", "20261210", BUILT.plusSeconds(86_400), "v2");
    final MzatlasArchiveRelease newer = MzatlasArchive.read(
        archive("new.mzatlas", update, "testdb/")).getFirst();
    final MzatlasInstalledRelease present = MzatlasInstalledRelease.scan(
        List.of(folder.toFile())).getFirst();
    assertEquals(MzatlasInstallStatus.NEWER, MzatlasInstallStatus.of(newer, present));

    MzatlasArchiveInstaller.install(newer, folder, (_, _) -> {
    }, () -> false);
    assertReleaseInstalled(folder, update);
    assertFalse(Files.exists(folder.resolve(MzatlasArchiveInstaller.BACKUP_DIR)));

    final MzatlasArchiveRelease older = MzatlasArchive.read(
        archive("old.mzatlas", old, "testdb/")).getFirst();
    assertEquals(MzatlasInstallStatus.OLDER, MzatlasInstallStatus.of(older,
        MzatlasInstalledRelease.scan(List.of(folder.toFile())).getFirst()));
  }

  @Test
  void aDamagedComponentLeavesTheInstalledReleaseAlone() throws IOException {
    final Path folder = Files.createDirectories(root.resolve("library"));
    final Release good = Release.of("testdb", "20261120", BUILT, "v1");
    install(archive("good.mzatlas", good, "testdb/"), folder);

    final Release update = Release.of("testdb", "20261210", BUILT.plusSeconds(60), "v2");
    final byte[] manifest = update.manifest();
    update.files().put("spectra/a.mzspec", "tampered".getBytes(StandardCharsets.UTF_8));
    final File archive = root.resolve("damaged.mzatlas").toFile();
    final Map<String, byte[]> entries = new LinkedHashMap<>();
    update.files().forEach((path, bytes) -> entries.put("testdb/" + path, bytes));
    entries.put("testdb/manifest.json", manifest);
    zip(archive, entries, update.date());

    final IOException failure = assertThrows(IOException.class,
        () -> install(archive, folder));
    assertTrue(failure.getMessage().contains("spectra/a.mzspec"), failure.getMessage());
    assertReleaseInstalled(folder, good);
    assertFalse(Files.exists(folder.resolve(MzatlasArchiveInstaller.STAGING_DIR)));
  }

  @Test
  void aCanceledInstallCleansUp() throws IOException {
    final Path folder = Files.createDirectories(root.resolve("library"));
    final File archive = archive("testdb.mzatlas", Release.of("testdb", "1", BUILT, "v1"),
        "testdb/");
    assertThrows(CancellationException.class,
        () -> MzatlasArchiveInstaller.install(MzatlasArchive.read(archive).getFirst(), folder,
            (_, _) -> {
            }, () -> true));
    try (Stream<Path> left = Files.list(folder)) {
      assertEquals(List.of(), left.toList());
    }
  }

  @Test
  void aReleaseAtTheRootWithAMissingFileCannotBeInstalled() throws IOException {
    final Release release = Release.of("testdb", "1", BUILT, "v1");
    final Map<String, byte[]> entries = new LinkedHashMap<>(Map.of("manifest.json",
        release.manifest()));
    release.files().forEach(entries::put);
    entries.remove("spectra/a.mzspec");
    final File archive = root.resolve("rootlevel.mzatlas").toFile();
    zip(archive, entries, BUILT);

    final MzatlasArchiveRelease read = MzatlasArchive.read(archive).getFirst();
    assertEquals("testdb", read.databaseId());
    assertNotNull(read.problem());
    assertTrue(read.problem().contains("spectra/a.mzspec"), read.problem());
    assertFalse(read.isInstallable());
    final Path folder = Files.createDirectories(root.resolve("library"));
    assertThrows(IOException.class,
        () -> MzatlasArchiveInstaller.install(read, folder, (_, _) -> {
        }, () -> false));
    assertFalse(Files.exists(folder.resolve("testdb")));
  }

  @Test
  void archivesWithoutReleasesOrWithUnsafePathsAreRejected() throws IOException {
    final File empty = root.resolve("empty.mzatlas").toFile();
    zip(empty, Map.of("readme.txt", new byte[]{1}), BUILT);
    assertThrows(IOException.class, () -> MzatlasArchive.read(empty));

    final File unsafe = root.resolve("unsafe.mzatlas").toFile();
    final String manifest = """
        {"database_id": "testdb", "database_version": "1",
         "catalog": {"file": "../catalog.mzcat", "sha256": "%s"}, "shards": []}
        """.formatted("0".repeat(64));
    zip(unsafe, Map.of("testdb/manifest.json", manifest.getBytes(StandardCharsets.UTF_8)), BUILT);
    assertThrows(IOException.class, () -> MzatlasArchive.read(unsafe));
  }

  @Test
  void statusFollowsTheReleaseDates() throws IOException {
    final File archive = archive("a.mzatlas", Release.of("testdb", "2", BUILT, "v2"), "testdb/");
    final MzatlasArchiveRelease release = MzatlasArchive.read(archive).getFirst();
    final MzatlasReleaseManifest otherManifest = MzatlasReleaseManifest.parse(
        Release.of("testdb", "1", BUILT, "v1").manifest());
    final File folder = root.toFile();
    assertEquals(MzatlasInstallStatus.NEW, MzatlasInstallStatus.of(release, null));
    assertEquals(MzatlasInstallStatus.NEWER, MzatlasInstallStatus.of(release,
        new MzatlasInstalledRelease(folder, otherManifest, BUILT.minusSeconds(60))));
    assertEquals(MzatlasInstallStatus.OLDER, MzatlasInstallStatus.of(release,
        new MzatlasInstalledRelease(folder, otherManifest, BUILT.plusSeconds(60))));
    assertEquals(MzatlasInstallStatus.DIFFERENT, MzatlasInstallStatus.of(release,
        new MzatlasInstalledRelease(folder, otherManifest, BUILT.plusSeconds(1))));
    assertEquals(MzatlasInstallStatus.SAME, MzatlasInstallStatus.of(release,
        new MzatlasInstalledRelease(folder, release.manifest(), BUILT.plusSeconds(600))));
  }

  private void assertReleaseInstalled(Path folder, Release release) throws IOException {
    final Path dir = folder.resolve(release.id());
    for (final Map.Entry<String, byte[]> file : release.files().entrySet()) {
      assertArrayEquals(file.getValue(), Files.readAllBytes(dir.resolve(file.getKey())),
          file.getKey());
    }
    assertArrayEquals(release.manifest(), Files.readAllBytes(dir.resolve("manifest.json")));
    assertEquals(FileTime.from(release.date()),
        Files.getLastModifiedTime(dir.resolve("manifest.json")));
  }

  private static void install(File archive, Path folder) throws IOException {
    MzatlasArchiveInstaller.install(MzatlasArchive.read(archive).getFirst(), folder, (_, _) -> {
    }, () -> false);
  }

  /**
   * An archive with the release under {@code prefix} and a file that is not part of it.
   */
  private File archive(String name, Release release, String prefix) throws IOException {
    final Map<String, byte[]> entries = new LinkedHashMap<>();
    entries.put(prefix + "manifest.json", release.manifest());
    release.files().forEach((path, bytes) -> entries.put(prefix + path, bytes));
    entries.put("readme.txt", "not part of the release".getBytes(StandardCharsets.UTF_8));
    final File archive = root.resolve(name).toFile();
    zip(archive, entries, release.date());
    return archive;
  }

  private static void zip(File archive, Map<String, byte[]> entries, Instant date)
      throws IOException {
    try (OutputStream file = Files.newOutputStream(archive.toPath());
        ZipOutputStream zip = new ZipOutputStream(file)) {
      for (final Map.Entry<String, byte[]> entry : entries.entrySet()) {
        final ZipEntry zipEntry = new ZipEntry(entry.getKey());
        zipEntry.setLastModifiedTime(FileTime.from(date));
        zip.putNextEntry(zipEntry);
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    }
  }

  private static String sha(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
