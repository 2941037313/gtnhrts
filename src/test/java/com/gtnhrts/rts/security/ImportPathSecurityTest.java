package com.gtnhrts.rts.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Severity;
import com.gtnhrts.rts.architect.blueprint.format.FormatOptions;
import com.gtnhrts.rts.architect.blueprint.format.ZipSafety;
import com.gtnhrts.rts.core.migrate.BackupStore;
import com.gtnhrts.rts.core.migrate.FileSnapshot;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.migrate.SourceScanner;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.core.module.config.NioConfigFileOps;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P150 path/size/zip-slip checks on P009/P145 import and blueprint archive readers. All roots
 * are fresh @TempDir directories; no legacy game files are read or modified.
 */
final class ImportPathSecurityTest {

    private static byte[] zip(String... nameAndText) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < nameAndText.length; i += 2) {
                zip.putNextEntry(new ZipEntry(nameAndText[i]));
                if (nameAndText[i + 1] != null) zip.write(nameAndText[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] gzip(String text) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    private static void assertZipBlocked(String expectedCode, Runnable action) {
        ZipSafety.ZipProblem problem = assertThrows(ZipSafety.ZipProblem.class, action::run);
        assertEquals(expectedCode, problem.diagnostic().code());
        assertEquals(Severity.BLOCKER, problem.diagnostic().severity());
    }

    @Test
    void sourceScannerReadRejectsTraversalAbsoluteRootAndMissingWhileContainedFileWorks(@TempDir Path temp)
            throws Exception {
        Path root = Files.createDirectory(temp.resolve("source-root"));
        Files.writeString(root.resolve("inside.txt"), "inside-ok", StandardCharsets.UTF_8);
        Files.writeString(temp.resolve("outside.txt"), "outside-canary", StandardCharsets.UTF_8);
        SourceScanner scanner = new SourceScanner(new NioStoreFileOps());
        assertEquals("inside-ok", new String(scanner.read(root, "inside.txt"), StandardCharsets.UTF_8));
        for (String bad : List.of("../outside.txt", "sub/../../outside.txt", "..", ".", "",
                temp.resolve("outside.txt").toAbsolutePath().toString(), "C:\\Windows\\win.ini", "/etc/passwd")) {
            assertThrows(IOException.class, () -> scanner.read(root, bad), "must refuse: " + bad);
        }
        assertThrows(IOException.class, () -> scanner.read(root, "missing.txt"));
    }

    @Test
    void sourceScannerSkipsSymlinksAndEnforcesFileAndByteCaps(@TempDir Path temp) throws Exception {
        Path root = Files.createDirectory(temp.resolve("scan-root"));
        Files.writeString(root.resolve("a.txt"), "a", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("b.txt"), "bb", StandardCharsets.UTF_8);
        SourceScanner limited = new SourceScanner(new NioStoreFileOps(), 1, 1024L);
        SourceScanner.ScanOutcome filesLimited = limited.scan(root);
        assertEquals(1, filesLimited.files().size());
        assertTrue(filesLimited.warnings().contains("file-count-limit-exceeded"));
        assertTrue(java.util.Set.of("a.txt", "b.txt").contains(filesLimited.files().get(0).relativePath()),
                "one file was kept before the cap; filesystem enumeration order may choose which one");

        Path bytesRoot = Files.createDirectory(temp.resolve("bytes-root"));
        Files.writeString(bytesRoot.resolve("large.txt"), "12345", StandardCharsets.UTF_8);
        SourceScanner bytesLimited = new SourceScanner(new NioStoreFileOps(), 8, 4L);
        SourceScanner.ScanOutcome bytesOutcome = bytesLimited.scan(bytesRoot);
        assertTrue(bytesOutcome.files().isEmpty());
        assertTrue(bytesOutcome.warnings().contains("file-too-large:large.txt"));

        Path canary = temp.resolve("canary.txt");
        Files.writeString(canary, "do-not-read-or-modify", StandardCharsets.UTF_8);
        Path linkRoot = Files.createDirectory(temp.resolve("link-root"));
        boolean symlinkSupported = true;
        try {
            Files.createSymbolicLink(linkRoot.resolve("escape.txt"), canary);
        } catch (UnsupportedOperationException | IOException | SecurityException unsupported) {
            symlinkSupported = false;
        }
        if (symlinkSupported) {
            SourceScanner.ScanOutcome linked = new SourceScanner(new NioStoreFileOps()).scan(linkRoot);
            assertTrue(linked.files().isEmpty(), "symlink target must not be scanned");
            assertTrue(linked.warnings().stream().anyMatch(w -> w.startsWith("symlink-skipped:escape.txt")));
            assertThrows(IOException.class, () -> new SourceScanner(new NioStoreFileOps())
                    .read(linkRoot, "escape.txt"));
        }
        assertEquals("do-not-read-or-modify", Files.readString(canary, StandardCharsets.UTF_8));
        Path outside = Files.createDirectory(temp.resolve("outside-root"));
        Files.writeString(outside.resolve("secret.txt"), "x", StandardCharsets.UTF_8);
        assertTrue(new SourceScanner(new NioStoreFileOps()).scan(outside.resolve("missing")).warnings()
                .contains("source-root-missing"));
    }

    @Test
    void backupStoreRejectsUnsafeImportIdsSkipsTraversalSnapshotsAndVerifiesHashes(@TempDir Path temp)
            throws Exception {
        Path root = Files.createDirectory(temp.resolve("legacy"));
        byte[] good = "legacy-good".getBytes(StandardCharsets.UTF_8);
        Files.write(root.resolve("good.txt"), good);
        Files.writeString(temp.resolve("outside.txt"), "outside-secret-canary", StandardCharsets.UTF_8);
        BackupStore store = new BackupStore(temp.resolve("backups"), new NioStoreFileOps());
        for (String id : List.of("", "../escape", "a/b", "a\\b", "x".repeat(65), "bad id")) {
            assertThrows(IOException.class, () -> store.backupSources(id, root, List.of()), id);
        }
        String outsideText = "outside-secret-canary";
        byte[] outside = outsideText.getBytes(StandardCharsets.UTF_8);
        List<FileSnapshot> snapshots = List.of(
                new FileSnapshot("good.txt", good.length, ImportCodec.sha256(good), 0L),
                new FileSnapshot("../outside.txt", outside.length, ImportCodec.sha256(outside), 0L),
                new FileSnapshot("/abs", outside.length, ImportCodec.sha256(outside), 0L),
                new FileSnapshot("dir\\outside.txt", outside.length, ImportCodec.sha256(outside), 0L));
        Path backup = store.backupSources("import-ok", root, snapshots);
        assertEquals(temp.resolve("backups").toAbsolutePath().normalize().resolve("import-ok").normalize(),
                backup.toAbsolutePath().normalize());
        assertEquals("legacy-good", Files.readString(backup.resolve("files").resolve("good.txt")));
        String manifest = store.manifest("import-ok");
        assertTrue(manifest.contains("good.txt"));
        assertFalse(manifest.contains("outside-secret-canary"));
        assertFalse(manifest.contains("../outside"));
        assertFalse(Files.exists(temp.resolve("backups").resolve("outside.txt")));
        assertEquals(outsideText, Files.readString(temp.resolve("outside.txt")));

        byte[] tampered = "changed".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> new BackupStore(temp.resolve("backups-tamper"), new NioStoreFileOps())
                .backupSources("tamper", root, List.of(new FileSnapshot("good.txt", tampered.length,
                        ImportCodec.sha256("different".getBytes(StandardCharsets.UTF_8)), 0L))));
        Files.writeString(root.resolve("good2.txt"), "legacy-two", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> store.backupSources("no-overwrite", root, List.of(
                new FileSnapshot("good2.txt", 4, ImportCodec.sha256("1234".getBytes(StandardCharsets.UTF_8)), 0L),
                new FileSnapshot("good2.txt", 10, ImportCodec.sha256("legacy-two".getBytes(StandardCharsets.UTF_8)), 0L))));
    }

    @Test
    void configFileOpsAndSecretStoreStayUnderConfiguredRoot(@TempDir Path temp) throws Exception {
        NioConfigFileOps ops = new NioConfigFileOps(temp.resolve("config-root"));
        ops.writeAtomic("sub/settings.txt", "safe-setting");
        assertEquals("safe-setting", ops.read("sub/settings.txt").orElseThrow());
        for (String bad : List.of("../escape.txt", "sub/../../escape.txt", "..", "/absolute.txt")) {
            assertThrows(IllegalArgumentException.class, () -> ops.writeAtomic(bad, "must-not-write"), bad);
        }
        FileSecretStore secrets = new FileSecretStore(ops);
        secrets.write("rts.ai.httpToken", "fake-secret-value-for-test");
        String path = secrets.pathFor("rts.ai.httpToken");
        assertTrue(path.startsWith("config-root/ai/") || path.contains("/ai/") || path.contains("\\ai\\"), path);
        assertEquals("fake-secret-value-for-test", secrets.read("rts.ai.httpToken"));
        assertTrue(secrets.isConfigured("rts.ai.httpToken"));
        secrets.delete("rts.ai.httpToken");
        assertFalse(secrets.isConfigured("rts.ai.httpToken"));
        assertFalse(ops.read(path).isPresent());
    }

    @Test
    void zipSafetyRejectsSlipTraversalControlNamesMultipleEntriesNestedArchivesAndSizeBombs(@TempDir Path temp)
            throws Exception {
        FormatOptions options = FormatOptions.standard();
        String safe = "{\"model\":\"ok\"}";
        byte[] safeZip = zip("model.json", safe);
        assertEquals(safe, new String(ZipSafety.extractSinglePayload(safeZip, options), StandardCharsets.UTF_8));
        for (String unsafeName : List.of("../evil.json", "a/../../evil.json", "/absolute.json", "\\absolute.json",
                "C:/outside.json", "a\\evil.json", "evil\u0001.json")) {
            byte[] archive = zip(unsafeName, safe);
            assertZipBlocked("RTS-BLD-009", () -> ZipSafety.extractSinglePayload(archive, options));
        }
        byte[] multiple = zip("one.json", "a", "two.json", "b");
        assertZipBlocked("RTS-BLD-009", () -> ZipSafety.extractSinglePayload(multiple, options));
        byte[] nested = zip("nested.json", new String(safeZip, StandardCharsets.ISO_8859_1));
        // zip payload bytes are not valid UTF-8 JSON, so this is blocked either as nested or invalid payload;
        // build a nested zip using a JSON suffix is still binary but starts with PK and is checked explicitly.
        assertZipBlocked("RTS-BLD-009", () -> ZipSafety.extractSinglePayload(nested, options));
        FormatOptions oneEntry = options.withArchiveLimit(1, 100.0D);
        assertZipBlocked("RTS-BLD-007", () -> ZipSafety.extractSinglePayload(multiple, oneEntry));
        FormatOptions tiny = options.withUncompressedLimit(16L);
        byte[] large = zip("large.json", "{\"x\":\"" + "A".repeat(100) + "\"}");
        assertZipBlocked("RTS-BLD-007", () -> ZipSafety.extractSinglePayload(large, tiny));
        byte[] bomb = gzip("A".repeat(2000));
        assertZipBlocked("RTS-BLD-007", () -> ZipSafety.gunzip(bomb, tiny));
        assertEquals(2000, ZipSafety.gunzip(bomb, options).length);
        assertZipBlocked("RTS-BLD-009", () -> ZipSafety.gunzip("not-gzip".getBytes(StandardCharsets.UTF_8), options));
    }
}
