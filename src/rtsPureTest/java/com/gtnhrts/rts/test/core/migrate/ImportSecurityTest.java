package com.gtnhrts.rts.test.core.migrate;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.migrate.BackupStore;
import com.gtnhrts.rts.core.migrate.FileSnapshot;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.migrate.SourceScanner;
import com.gtnhrts.rts.core.store.StoreFileOps;
import com.gtnhrts.rts.test.testkit.FakeFileOps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ImportSecurityTest {
    private static final Path BACKUPS = Path.of("backups/imports-security");
    private static final Path SOURCE = Path.of("legacy-security-src");

    /** Test-only wrapper: can reverse directory enumeration and mark synthetic paths as symlinks. */
    private static final class ProbeOps implements StoreFileOps {
        final FakeFileOps delegate = new FakeFileOps();
        final Set<Path> links = new HashSet<>();
        final List<Path> reads = new ArrayList<>();
        final boolean reverse;
        ProbeOps(boolean reverse) { this.reverse = reverse; }
        static Path norm(Path p) { return p.toAbsolutePath().normalize(); }
        void markLink(Path p) { links.add(norm(p)); }
        public byte[] readAllBytes(Path p) throws IOException { reads.add(norm(p)); return delegate.readAllBytes(p); }
        public boolean exists(Path p) throws IOException { return delegate.exists(p); }
        public long size(Path p) throws IOException { return delegate.size(p); }
        public void createDirectories(Path p) throws IOException { delegate.createDirectories(p); }
        public List<Path> list(Path d) throws IOException { List<Path> out = new ArrayList<>(delegate.list(d)); if (reverse) Collections.reverse(out); return List.copyOf(out); }
        public void writeNew(Path p, byte[] b) throws IOException { delegate.writeNew(p, b); }
        public void forceFile(Path p) throws IOException { delegate.forceFile(p); }
        public void moveAtomic(Path s, Path t) throws IOException { delegate.moveAtomic(s, t); }
        public void forceDir(Path p) throws IOException { delegate.forceDir(p); }
        public void delete(Path p) throws IOException { delegate.delete(p); }
        public void deleteDir(Path p) throws IOException { delegate.deleteDir(p); }
        public boolean isSymbolicLink(Path p) throws IOException { return links.contains(norm(p)) || delegate.isSymbolicLink(p); }
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static FileSnapshot snapshot(String relative, String value) {
        byte[] data = bytes(value);
        return new FileSnapshot(relative, data.length, ImportCodec.sha256(data), 0L);
    }

    @Test
    void rejectsUnsafeImportIdsWithoutReadingOutsideBackupRoot() throws Exception {
        ProbeOps ops = new ProbeOps(false);
        BackupStore store = new BackupStore(BACKUPS, ops);
        Path outside = BACKUPS.resolve("..").resolve("outside").normalize();
        ops.delegate.seed(outside.resolve("manifest.json"), bytes("{\"outside\":\"must-not-read\"}"));
        String[] invalid = {"", ".", "..", "../outside", "..\\outside", "/outside", "C:/outside", "C:\\outside",
                "//server/share", "\\\\server\\share", "a/b", "a\\b", "trailing.", "...", "a\nb", "a\u0000b", "a b", "x".repeat(65)};
        for (String id : invalid) {
            assertThrows(IllegalArgumentException.class, () -> store.directory(id), id);
            assertThrows(IOException.class, () -> store.manifest(id), id);
            assertThrows(IOException.class, () -> store.backupSources(id, SOURCE, List.of(snapshot("safe.json", "safe"))), id);
        }
        assertThrows(IllegalArgumentException.class, () -> store.directory(null));
        assertThrows(IOException.class, () -> store.manifest(null));
        assertTrue(ops.reads.isEmpty(), "invalid ids must be rejected before any read (including ../outside/manifest.json)");
        assertFalse(ops.delegate.exists(BACKUPS.resolve("outside")));
        for (String valid : List.of("apply-1", "tenant.import-1", "A_Z-09", ".hidden", "a..b", "x".repeat(64))) {
            assertEquals(valid, store.directory(valid).getFileName().toString());
        }
    }

    @Test
    void validDottedIdAndNestedUnicodeOrSpaceSourcePathsRemainCompatible() throws Exception {
        ProbeOps ops = new ProbeOps(false);
        BackupStore store = new BackupStore(BACKUPS, ops);
        ops.delegate.seed(SOURCE.resolve("config/queues/a.json"), bytes("queue"));
        ops.delegate.seed(SOURCE.resolve("config/sub dir/数据.json"), bytes("data"));
        List<FileSnapshot> snapshots = List.of(snapshot("config/queues/a.json", "queue"), snapshot("config/sub dir/数据.json", "data"));
        Path base = store.backupSources("tenant.import-1", SOURCE, snapshots);
        assertEquals(store.directory("tenant.import-1"), base);
        assertEquals("tenant.import-1", base.getFileName().toString());
        assertTrue(base.startsWith(store.directory("tenant.import-1").getParent()));
        assertArrayEquals(bytes("queue"), ops.delegate.readAllBytes(base.resolve("files/config/queues/a.json")));
        assertArrayEquals(bytes("data"), ops.delegate.readAllBytes(base.resolve("files/config/sub dir/数据.json")));
        String manifest = store.manifest("tenant.import-1");
        assertTrue(manifest.contains("\"importId\":\"tenant.import-1\""));
        assertTrue(manifest.contains("\"path\":\"config/queues/a.json\""));
        assertTrue(manifest.contains("\"path\":\"config/sub dir/数据.json\""));
        assertTrue(manifest.contains(snapshots.get(0).sha256()));
        assertEquals(3, ops.reads.size(), "two source reads plus one manifest read");
    }

    @Test
    void traversalAbsoluteDriveUncBackslashAndControlSnapshotsAreSkippedBeforeAnyReadWhileValidPathWorks() throws Exception {
        ProbeOps ops = new ProbeOps(false);
        BackupStore store = new BackupStore(BACKUPS, ops);
        Path outside = Path.of("outside-secret");
        ops.delegate.seed(SOURCE.resolve("ok.txt"), bytes("ok"));
        ops.delegate.seed(outside.resolve("secret.txt"), bytes("secret"));
        String[] invalid = {"", ".", "..", "../outside-secret/secret.txt", "..\\outside-secret\\secret.txt", "/outside-secret/secret.txt",
                "C:/outside-secret/secret.txt", "C:\\outside-secret\\secret.txt", "//server/share/secret.txt", "\\\\server\\share\\secret.txt",
                "safe/../../outside-secret/secret.txt", "safe/./x", "safe//x", "a\u0000b", "a\nb", "a\\b", "a:b"};
        List<FileSnapshot> snapshots = new ArrayList<>();
        snapshots.add(snapshot("ok.txt", "ok"));
        for (String rel : invalid) snapshots.add(snapshot(rel, "secret"));
        Path base = store.backupSources("safe-id", SOURCE, snapshots);
        assertArrayEquals(bytes("ok"), ops.delegate.readAllBytes(base.resolve("files/ok.txt")));
        String manifest = store.manifest("safe-id");
        assertTrue(manifest.contains("\"path\":\"ok.txt\""));
        assertFalse(manifest.contains("outside-secret"));
        assertFalse(manifest.contains("secret.txt"));
        assertFalse(manifest.contains("\"path\":\"/"));
        assertFalse(manifest.contains("\"path\":\".."));
        for (Path read : ops.reads) assertFalse(read.startsWith(outside), "outside source must never be read: " + read);
        assertEquals(List.of(ProbeOps.norm(SOURCE.resolve("ok.txt")), ProbeOps.norm(BACKUPS.resolve("safe-id/manifest.json"))), ops.reads);
    }

    @Test
    void rejectsSymlinkedRootParentFileAndBackupTargetOrManifestBeforeReading() throws Exception {
        ProbeOps rootLink = new ProbeOps(false);
        rootLink.delegate.seed(SOURCE.resolve("ok.txt"), bytes("ok"));
        rootLink.markLink(SOURCE);
        BackupStore rootStore = new BackupStore(BACKUPS, rootLink);
        IOException rootFailure = assertThrows(IOException.class, () -> rootStore.backupSources("root-link", SOURCE, List.of(snapshot("ok.txt", "ok"))));
        assertEquals("symlink refused", rootFailure.getMessage());
        assertTrue(rootLink.reads.isEmpty());

        ProbeOps parentLink = new ProbeOps(false);
        parentLink.markLink(SOURCE.resolve("link"));
        parentLink.delegate.seed(SOURCE.resolve("link/secret.txt"), bytes("secret"));
        BackupStore parentStore = new BackupStore(BACKUPS, parentLink);
        IOException parentFailure = assertThrows(IOException.class, () -> parentStore.backupSources("parent-link", SOURCE, List.of(snapshot("link/secret.txt", "secret"))));
        assertEquals("symlink refused", parentFailure.getMessage());
        assertTrue(parentLink.reads.isEmpty());

        ProbeOps fileLink = new ProbeOps(false);
        fileLink.markLink(SOURCE.resolve("config/queues/a.json"));
        fileLink.delegate.seed(SOURCE.resolve("config/queues/a.json"), bytes("queue"));
        BackupStore fileStore = new BackupStore(BACKUPS, fileLink);
        IOException fileFailure = assertThrows(IOException.class, () -> fileStore.backupSources("file-link", SOURCE, List.of(snapshot("config/queues/a.json", "queue"))));
        assertEquals("symlink refused", fileFailure.getMessage());
        assertTrue(fileLink.reads.isEmpty());

        ProbeOps targetLink = new ProbeOps(false);
        targetLink.delegate.seed(SOURCE.resolve("config/queues/a.json"), bytes("queue"));
        Path linkedParent = BACKUPS.resolve("target-link").resolve("files").resolve("config");
        targetLink.delegate.seed(linkedParent, new byte[0]);
        targetLink.markLink(linkedParent);
        BackupStore targetStore = new BackupStore(BACKUPS, targetLink);
        IOException targetFailure = assertThrows(IOException.class, () -> targetStore.backupSources("target-link", SOURCE, List.of(snapshot("config/queues/a.json", "queue"))));
        assertEquals("unsafe backup path", targetFailure.getMessage());
        assertTrue(targetLink.reads.isEmpty());

        ProbeOps baseLink = new ProbeOps(false);
        Path linkedBase = BACKUPS.resolve("linked-id");
        baseLink.delegate.seed(linkedBase, new byte[0]);
        baseLink.markLink(linkedBase);
        BackupStore linkedStore = new BackupStore(BACKUPS, baseLink);
        assertEquals("unsafe backup path", assertThrows(IllegalArgumentException.class, () -> linkedStore.directory("linked-id")).getMessage());
        assertEquals("unsafe backup path", assertThrows(IOException.class, () -> linkedStore.manifest("linked-id")).getMessage());
        assertTrue(baseLink.reads.isEmpty());
    }

    @Test
    void changedOrUnavailableSourceErrorsAreStableAndDoNotLeakPaths() throws Exception {
        ProbeOps ops = new ProbeOps(false);
        BackupStore store = new BackupStore(BACKUPS, ops);
        ops.delegate.seed(SOURCE.resolve("config/queues/a.json"), bytes("changed-secret-content"));
        IOException changed = assertThrows(IOException.class, () -> store.backupSources("changed-id", SOURCE, List.of(snapshot("config/queues/a.json", "original"))));
        assertEquals("source changed while backing up", changed.getMessage());
        assertFalse(changed.getMessage().contains("config/queues"));
        assertFalse(changed.getMessage().contains(SOURCE.toString()));
        assertFalse(ops.delegate.exists(BACKUPS.resolve("changed-id/files/config/queues/a.json")));
        IOException missing = assertThrows(IOException.class, () -> store.backupSources("missing-id", SOURCE, List.of(snapshot("config/missing.json", "x"))));
        assertEquals("source unavailable", missing.getMessage());
        assertFalse(missing.getMessage().contains("missing.json"));
        IOException noManifest = assertThrows(IOException.class, () -> store.manifest("absent-id"));
        assertEquals("manifest unavailable", noManifest.getMessage());
        assertFalse(noManifest.getMessage().contains("absent-id"));
    }

    @Test
    void scannerTruncationUsesCanonicalRelativePathOrderRegardlessOfListingOrder() {
        ProbeOps normal = new ProbeOps(false);
        ProbeOps reversed = new ProbeOps(true);
        for (ProbeOps ops : List.of(normal, reversed)) {
            ops.delegate.seed(SOURCE.resolve("a.txt"), bytes("A"));
            ops.delegate.seed(SOURCE.resolve("a/z.txt"), bytes("Z"));
            ops.delegate.seed(SOURCE.resolve("a0.txt"), bytes("A0"));
            ops.delegate.seed(SOURCE.resolve("b.txt"), bytes("B"));
        }
        for (int max = 1; max <= 4; max++) {
            SourceScanner.ScanOutcome forward = new SourceScanner(normal, max, 1024).scan(SOURCE);
            SourceScanner.ScanOutcome backward = new SourceScanner(reversed, max, 1024).scan(SOURCE);
            List<String> expected = List.of("a.txt", "a/z.txt", "a0.txt", "b.txt").subList(0, max);
            assertEquals(expected, forward.files().stream().map(FileSnapshot::relativePath).toList(), "max=" + max);
            assertEquals(expected, backward.files().stream().map(FileSnapshot::relativePath).toList(), "max=" + max);
            assertEquals(forward.files(), backward.files());
            assertEquals(forward.warnings(), backward.warnings());
            if (max < 4) assertTrue(forward.warnings().contains("file-count-limit-exceeded")); else assertFalse(forward.warnings().contains("file-count-limit-exceeded"));
        }
    }

    @Test
    void scannerWarningsForSymlinksOversizedFilesAndMissingRootRemainDeterministic() throws Exception {
        ProbeOps ops = new ProbeOps(true);
        ops.delegate.seed(SOURCE.resolve("a.txt"), bytes("A"));
        ops.delegate.seed(SOURCE.resolve("a/z.txt"), bytes("emphasis-too-large"));
        ops.delegate.seed(SOURCE.resolve("a0.txt"), bytes("A0"));
        ops.delegate.seed(SOURCE.resolve("b.txt"), bytes("B"));
        ops.markLink(SOURCE.resolve("b.txt"));
        SourceScanner.ScanOutcome out = new SourceScanner(ops, 2, 4).scan(SOURCE);
        assertEquals(List.of("a.txt", "a0.txt"), out.files().stream().map(FileSnapshot::relativePath).toList());
        assertTrue(out.warnings().contains("file-too-large:a/z.txt"));
        assertTrue(out.warnings().contains("symlink-skipped:b.txt"));
        assertFalse(out.warnings().contains("file-count-limit-exceeded"));
        assertTrue(new SourceScanner(ops, 2, 4).scan(Path.of("missing-security-root")).warnings().contains("source-root-missing"));
        ProbeOps rootLink = new ProbeOps(false);
        rootLink.delegate.seed(SOURCE.resolve("dir/f.txt"), bytes("x"));
        rootLink.markLink(SOURCE);
        assertEquals(List.of("source-root-symlink-skipped"), new SourceScanner(rootLink, 2, 4).scan(SOURCE).warnings());
        assertTrue(rootLink.reads.isEmpty());
    }
}
