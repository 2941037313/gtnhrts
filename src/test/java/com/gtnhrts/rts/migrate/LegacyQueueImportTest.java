package com.gtnhrts.rts.migrate;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.automation.migrate.QueueImporter;
import com.gtnhrts.rts.core.migrate.legacy.LegacyQueueCodec;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LegacyQueueImportTest {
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
        assertEquals(1, ctx.writes);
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
