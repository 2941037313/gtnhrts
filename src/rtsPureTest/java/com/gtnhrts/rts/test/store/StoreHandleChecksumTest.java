package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.RecordingSink;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real filesystem CAS checksum observation: no fake filesystem and no checksum guessing. */
final class StoreHandleChecksumTest {
    private static final Instant NOW = Instant.parse("2026-12-23T15:20:00Z");
    private static final ScopeId SOLO = ScopeId.solo("World");
    private static final DataKey KEY = new DataKey(SOLO, DataKey.NO_DIMENSION, "queue", "main");

    private record Real(DataRoot root, RecordingSink sink, DataStoreImpl store) { }

    private static Real open(Path dir) {
        RecordingSink sink = new RecordingSink();
        DataRoot root = DataRoot.of(dir.resolve("game"));
        DataStoreImpl store = new DataStoreImpl(root, new KindRegistry(), new NioStoreFileOps(),
                Clock.fixed(NOW, ZoneOffset.UTC), sink, "checksum-hotfix");
        return new Real(root, sink, store);
    }
    private static StoreHandle<TestCodec.Doc> handle(DataStoreImpl store) {
        return store.handle(KEY, TestCodec.V1);
    }
    private static long regularFiles(Path dir) throws Exception {
        if (!Files.exists(dir)) return 0L;
        try (var stream = Files.walk(dir)) { return stream.filter(Files::isRegularFile).count(); }
    }

    @Test
    void newFileHasNoCurrentChecksumAndSaveReturnsTheObservedEnvelopeChecksum(@TempDir Path dir) throws Exception {
        Real real = open(dir);
        StoreHandle<TestCodec.Doc> handle = handle(real.store());
        assertEquals(Optional.empty(), handle.currentChecksum());
        TestCodec.Doc value = new TestCodec.Doc("first", 1);
        String saved = handle.save(value, null);
        assertTrue(saved.startsWith("sha256:"));
        assertEquals(saved, handle.currentChecksum().orElseThrow());
        assertEquals(value, handle.load().orElseThrow());
        assertEquals(saved, handle.currentChecksum().orElseThrow(), "read has no changing effect");

        byte[] raw = Files.readAllBytes(ScopePaths.data(real.root(), KEY));
        String rawDigest = "sha256:" + EnvelopeCodec.sha256(raw);
        assertNotEquals(rawDigest, saved, "envelope checksum is not the raw file/backup digest");
        byte[] before = Files.readAllBytes(ScopePaths.data(real.root(), KEY));
        handle.currentChecksum();
        assertArrayEquals(before, Files.readAllBytes(ScopePaths.data(real.root(), KEY)));
        assertEquals(0, regularFiles(real.root().directory().resolve("quarantine")));
    }

    @Test
    void reloadedHandleReportsPersistedChecksumAndEnablesCasContinuation(@TempDir Path dir) {
        Real first = open(dir);
        StoreHandle<TestCodec.Doc> original = handle(first.store());
        String c1 = original.save(new TestCodec.Doc("one", 1), null);

        Real reloaded = open(dir);
        StoreHandle<TestCodec.Doc> second = handle(reloaded.store());
        assertEquals(c1, second.currentChecksum().orElseThrow());
        assertEquals(new TestCodec.Doc("one", 1), second.load().orElseThrow());
        String c2 = second.save(new TestCodec.Doc("two", 2), c1);
        assertNotEquals(c1, c2);
        assertEquals(c2, second.currentChecksum().orElseThrow());

        Real again = open(dir);
        StoreHandle<TestCodec.Doc> third = handle(again.store());
        assertEquals(c2, third.currentChecksum().orElseThrow());
        assertEquals(new TestCodec.Doc("two", 2), third.load().orElseThrow());
    }

    @Test
    void staleChecksumConflicts005AndRetainedCurrentChecksumAllowsNewSave(@TempDir Path dir) throws Exception {
        Real real = open(dir);
        StoreHandle<TestCodec.Doc> handle = handle(real.store());
        String c1 = handle.save(new TestCodec.Doc("one", 1), null);
        Real reloaded = open(dir);
        StoreHandle<TestCodec.Doc> second = handle(reloaded.store());
        String c2 = second.save(new TestCodec.Doc("two", 2), c1);
        Path file = ScopePaths.data(real.root(), KEY);
        byte[] savedBytes = Files.readAllBytes(file);

        DataStoreException stale = assertThrows(DataStoreException.class,
                () -> second.save(new TestCodec.Doc("stale-writer", 9), c1));
        assertEquals("RTS-DATA-005", stale.code());
        assertEquals(c2, second.currentChecksum().orElseThrow());
        assertArrayEquals(savedBytes, Files.readAllBytes(file), "stale save leaves persisted envelope intact");
        assertEquals(new TestCodec.Doc("two", 2), handle(reloaded.store()).load().orElseThrow());

        String c3 = second.save(new TestCodec.Doc("three", 3), second.currentChecksum().orElseThrow());
        assertNotEquals(c2, c3);
        assertEquals(c3, second.currentChecksum().orElseThrow());
        assertEquals(c3, handle(open(dir).store()).currentChecksum().orElseThrow());
    }

    @Test
    void missingFileRequiresNullExpectedValueAndRejectsWrongChecksum(@TempDir Path dir) throws Exception {
        Real real = open(dir);
        StoreHandle<TestCodec.Doc> handle = handle(real.store());
        DataStoreException conflict = assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("must-not-create", 1), "sha256:0000000000000000"));
        assertEquals("RTS-DATA-005", conflict.code());
        assertEquals(Optional.empty(), handle.currentChecksum());
        assertFalse(Files.exists(ScopePaths.data(real.root(), KEY)));

        String created = handle.save(new TestCodec.Doc("created", 1), null);
        assertEquals(created, handle.currentChecksum().orElseThrow());
        handle.delete(created);
        assertFalse(Files.exists(ScopePaths.data(real.root(), KEY)));
        assertEquals(Optional.empty(), handle.currentChecksum());
        String recreated = handle.save(new TestCodec.Doc("recreated", 1), null);
        assertEquals(recreated, handle.currentChecksum().orElseThrow());
        assertEquals("RTS-DATA-005", assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("wrong", 2), created)).code());
    }

    @Test
    void closedHandleRejectsCurrentChecksumLikeOtherOperationsAndOtherHandleUnaffected(@TempDir Path dir) {
        Real real = open(dir);
        StoreHandle<TestCodec.Doc> closed = handle(real.store());
        StoreHandle<TestCodec.Doc> open = handle(real.store());
        String checksum = closed.save(new TestCodec.Doc("one", 1), null);
        closed.close();
        IllegalStateException e = assertThrows(IllegalStateException.class, closed::currentChecksum);
        assertEquals("handle closed", e.getMessage());
        assertEquals(checksum, open.currentChecksum().orElseThrow());
        assertEquals("handle closed", assertThrows(IllegalStateException.class, closed::load).getMessage());
    }

    @Test
    void checksumProbeIsReadOnlyOnCorruptFileAndPreservesQuarantineSemantics(@TempDir Path dir) throws Exception {
        Real real = open(dir);
        StoreHandle<TestCodec.Doc> handle = handle(real.store());
        String old = handle.save(new TestCodec.Doc("good", 1), null);
        Path file = ScopePaths.data(real.root(), KEY);
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        byte[] corrupt = text.replace("\"count\":1", "\"count\":8").getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);
        real.sink().clear();
        Path quarantine = real.root().directory().resolve("quarantine");

        DataStoreException probe = assertThrows(DataStoreException.class, handle::currentChecksum);
        assertEquals("RTS-DATA-001", probe.code());
        assertArrayEquals(corrupt, Files.readAllBytes(file), "query never repairs or removes corrupt data");
        assertEquals(0, regularFiles(quarantine), "query alone never quarantines");
        assertTrue(real.sink().events().isEmpty(), "query alone never emits recovery diagnostics");

        DataStoreException load = assertThrows(DataStoreException.class, handle::load);
        assertEquals("RTS-DATA-001", load.code());
        assertEquals(1, regularFiles(quarantine), "existing load quarantine policy still applies");
        assertFalse(real.sink().events().isEmpty());
        long afterLoad = real.sink().events().size();
        DataStoreException blocked = assertThrows(DataStoreException.class, handle::currentChecksum);
        assertEquals("RTS-DATA-001", blocked.code());
        assertArrayEquals(corrupt, Files.readAllBytes(file));
        assertEquals(1, regularFiles(quarantine));
        assertEquals(afterLoad, real.sink().events().size());
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("blocked", 2), old)).code());
        assertEquals(1, regularFiles(quarantine));
    }

    @Test
    void legacyFakeHandleKeepsCompilingWithExplicitEmptyChecksumDefault() {
        TestCodec.Doc value = new TestCodec.Doc("legacy", 1);
        StoreHandle<TestCodec.Doc> legacy = new StoreHandle<>() {
            public Optional<TestCodec.Doc> load() { return Optional.of(value); }
            public String save(TestCodec.Doc ignored, String expectedChecksum) { return "legacy-not-a-file-checksum"; }
            public Backup backup(String reason) { return null; }
            public void delete(String expectedChecksum) { }
            public void close() { }
        };
        assertEquals(Optional.empty(), legacy.currentChecksum());
        assertEquals(value, legacy.load().orElseThrow());
    }
}
