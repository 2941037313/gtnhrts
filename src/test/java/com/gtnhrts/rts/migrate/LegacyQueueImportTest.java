package com.gtnhrts.rts.migrate;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.automation.migrate.QueueImporter;
import com.gtnhrts.rts.core.migrate.legacy.LegacyQueueCodec;
import com.gtnhrts.rts.core.migrate.*;
import com.gtnhrts.rts.core.scope.*;
import com.gtnhrts.rts.core.store.*;
import java.time.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LegacyQueueImportTest {
    @Test void realP143FrameworkDryRunApplyRollbackUsesOnlyImportContextPut(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("legacy");
        Files.createDirectories(source);
        Path old = source.resolve("queue.json");
        Files.writeString(old, "[{\"id\":\"q1\",\"target\":\"test:iron\",\"count\":4,\"state\":\"RUNNING\",\"confirmedDone\":2}]");
        byte[] before = Files.readAllBytes(old);
        DiagnosticSink sink = new DiagnosticSink() { public void emit(com.gtnhrts.rts.api.diag.DiagnosticEvent e) { } };
        KindRegistry kinds = new KindRegistry();
        kinds.register(new KindSpec("migrate-legacy", Set.of(com.gtnhrts.rts.api.data.ScopeKind.SOLO,
                com.gtnhrts.rts.api.data.ScopeKind.MULTIPLAYER, com.gtnhrts.rts.api.data.ScopeKind.PLAYER,
                com.gtnhrts.rts.api.data.ScopeKind.GLOBAL), false, FailurePolicy.QUARANTINE, "migrate", false,
                8L * 1024L * 1024L, 1));
        DataStoreImpl store = new DataStoreImpl(DataRoot.of(dir.resolve("game")), kinds, new NioStoreFileOps(),
                Clock.fixed(Instant.parse("2026-12-28T13:00:00Z"), ZoneOffset.UTC), sink, "p144-it");
        ImportRegistry registry = new ImportRegistry();
        assertTrue(registry.register(new QueueImporter()));
        BackupStore backups = new BackupStore(dir.resolve("backups"), new NioStoreFileOps());
        ImportFramework framework = new ImportFramework(new NioStoreFileOps(), store, registry, backups, sink,
                Clock.fixed(Instant.parse("2026-12-28T13:00:00Z"), ZoneOffset.UTC));
        ScopeId target = ScopeId.solo("World");
        framework.registerScope(target);
        framework.discover(source);
        EnumMap<ImportKind, ImportKindPolicy> policies = new EnumMap<>(ImportKind.class);
        policies.put(ImportKind.QUEUE, ImportKindPolicy.IMPORT);
        ImportDecision dry = new ImportDecision("p144-real", ImportMode.DRY_RUN, policies, ConflictPolicy.SKIP,
                ScopeKey.of(target).value(), null, false);
        ImportReport dryReport = framework.dryRun("p144-real", dry);
        assertTrue(dryReport.applyAllowed(), dryReport.diagnostics().toString());
        assertEquals(1, dryReport.records().get(ImportKind.QUEUE));
        assertEquals(1, dryReport.accepted().get(ImportKind.QUEUE));
        DataKey key = new DataKey(target, DataKey.NO_DIMENSION, "migrate-legacy", "queue-0-1");
        assertTrue(store.handle(key, new LegacyQueueCodec.ManifestCodec()).currentChecksum().isEmpty(), "dry-run writes nothing");
        ImportDecision apply = new ImportDecision("p144-real", ImportMode.APPLY, policies, ConflictPolicy.SKIP,
                ScopeKey.of(target).value(), dryReport.dryRunDigest(), true);
        ImportReport applied = framework.apply(apply);
        assertTrue(applied.applyAllowed());
        LegacyQueueCodec.Manifest manifest = store.handle(key, new LegacyQueueCodec.ManifestCodec()).load().orElseThrow();
        assertTrue(manifest.lines().get(0).contains("WAITING_MANUAL"));
        assertTrue(manifest.lines().get(0).contains("running=false"));
        assertEquals(1, manifest.lines().size());
        assertArrayEquals(before, Files.readAllBytes(old));
        framework.discover(source);
        ImportReport skipDry = framework.dryRun("p144-skip", new ImportDecision("p144-skip", ImportMode.DRY_RUN,
                policies, ConflictPolicy.SKIP, ScopeKey.of(target).value(), null, false));
        ImportReport skipped = framework.apply(new ImportDecision("p144-skip", ImportMode.APPLY, policies,
                ConflictPolicy.SKIP, ScopeKey.of(target).value(), skipDry.dryRunDigest(), true));
        assertTrue(skipped.applyAllowed(), skipped.diagnostics().toString());
        assertEquals(0, skipped.accepted().get(ImportKind.QUEUE), "existing target key is not overwritten");
        assertTrue(skipped.conflicts().get(ImportKind.QUEUE) >= 1 || skipped.skipped().get(ImportKind.QUEUE) >= 1);
        assertEquals(manifest, store.handle(key, new LegacyQueueCodec.ManifestCodec()).load().orElseThrow(),
                "skip conflict keeps pre-existing value byte/record equivalent");
        ImportReport rolled = framework.rollback("p144-real");
        assertTrue(rolled.applyAllowed());
        assertTrue(store.handle(key, new LegacyQueueCodec.ManifestCodec()).load().isEmpty(), "rollback removes only new key");
        assertArrayEquals(before, Files.readAllBytes(old));
        framework.discover(source);
        ImportReport dryAgain = framework.dryRun("p144-again", new ImportDecision("p144-again", ImportMode.DRY_RUN,
                policies, ConflictPolicy.SKIP, ScopeKey.of(target).value(), null, false));
        ImportDecision applyAgain = new ImportDecision("p144-again", ImportMode.APPLY, policies, ConflictPolicy.SKIP,
                ScopeKey.of(target).value(), dryAgain.dryRunDigest(), true);
        assertTrue(framework.apply(applyAgain).applyAllowed(), "repeat after rollback is idempotent");
        assertTrue(store.handle(key, new LegacyQueueCodec.ManifestCodec()).load().isPresent());
    }
    @Test void runningBecomesWaitingManualUnknownRejectedAndDryRunWritesNothing(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("queue.json");
        Files.writeString(source, "[{\"id\":\"q1\",\"target\":\"test:iron\",\"title\":\"Iron\",\"count\":4,\"state\":\"RUNNING\",\"confirmedDone\":2,\"orderIndex\":0},{\"id\":\"q2\",\"target\":\"unknown:item\",\"count\":1}]");
        byte[] before = Files.readAllBytes(source);
        LegacyImportTestSupport.Ctx ctx = LegacyImportTestSupport.ctx(dir);
        QueueImporter importer = new QueueImporter();
        List<ImportDiagnostic> dry = importer.dryRun(ctx);
        assertEquals(0, ctx.writes);
        assertTrue(ctx.counts.contains("2,1,0,0,1"));
        assertTrue(dry.stream().anyMatch(d -> d.messageKey().contains("queueTargetUnresolved")));
        ImportSummary s = importer.apply(ctx, LegacyImportTestSupport.decision(ImportMode.APPLY));
        assertEquals(2, s.records()); assertEquals(1, s.accepted()); assertEquals(1, s.rejected());
        assertEquals(2, ctx.writes, "one readable manifest plus one real ProductionQueue record");
        assertArrayEquals(before, Files.readAllBytes(source));
        LegacyQueueCodec.Manifest m = (LegacyQueueCodec.Manifest) ctx.puts.values().iterator().next();
        assertTrue(m.lines().get(0).contains("state=WAITING_MANUAL"));
        assertTrue(m.lines().get(0).contains("confirmedDone=2"));
        assertTrue(m.lines().get(0).contains("running=false|autoStart=false"));
    }
}

final class LegacyImportTestSupport {
    private LegacyImportTestSupport() { }
    static final class Ctx implements ImportContext {
        final Path root; final ScopeId scope = ScopeId.solo("legacy-test");
        final Map<DataKey, Object> puts = new LinkedHashMap<>();
        final List<String> counts = new ArrayList<>();
        int writes;
        Ctx(Path root) { this.root = root; }
        public String importId() { return "import-test"; }
        public ImportKind kind() { return ImportKind.QUEUE; }
        public ImportMode mode() { return ImportMode.DRY_RUN; }
        public long atMs() { return 7L; }
        public Path sourceRoot() { return root; }
        public String targetScope() { return "solo:s_test"; }
        public ScopeId targetScopeId() { return scope; }
        public ConflictPolicy onConflict() { return ConflictPolicy.SKIP; }
        public <T> Optional<T> read(DataKey key, Codec<T> codec) { return Optional.empty(); }
        public <T> WriteResult put(DataKey key, Codec<T> codec, T value) {
            writes++; puts.put(key, value);
            return new WriteResult(key, "sha256:test", true, false);
        }
        public void reportCounts(int records, int accepted, int skipped, int conflicts, int rejected) {
            counts.add(records + "," + accepted + "," + skipped + "," + conflicts + "," + rejected);
        }
        public DiagnosticSink diagnostics() { return new DiagnosticSink() { public void emit(com.gtnhrts.rts.api.diag.DiagnosticEvent e) { } }; }
    }
    static Ctx ctx(Path root) { return new Ctx(root); }
    static ImportDecision decision(ImportMode mode) {
        return new ImportDecision("import-test", mode, Map.of(), ConflictPolicy.SKIP, "solo:s_test", "", mode == ImportMode.APPLY);
    }
    static Path file(Path dir, String name, String text) throws Exception {
        Path p = dir.resolve(name); Files.createDirectories(p.getParent()); Files.writeString(p, text); return p;
    }
}
