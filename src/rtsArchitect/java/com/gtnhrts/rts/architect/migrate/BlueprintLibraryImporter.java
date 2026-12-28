package com.gtnhrts.rts.architect.migrate;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.legacy.LegacyQueueCodec;
import java.util.*;
/** Rebuilds only reference metadata. No source copy, no anchor from old coordinates, no build work order. */
public final class BlueprintLibraryImporter implements Importer {
    @Override public ImportKind kind() { return ImportKind.BLUEPRINT; }
    @Override public String id() { return "legacy.blueprints"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false); ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected()); return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>(); int records = 0, accepted = 0, skipped = 0, rejected = 0;
        List<ImportConflict> conflicts = new ArrayList<>();
        List<BlueprintFileScanner.Entry> entries;
        try { entries = BlueprintFileScanner.scan(ctx.sourceRoot()); }
        catch (RuntimeException unavailable) {
            d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "blueprint", "scan-failed"));
            ctx.reportCounts(1, 0, 0, 0, 1);
            return new ImportSummary(kind(), 1, 0, 0, 1, List.of(), d);
        }
        Set<String> seenHash = new LinkedHashSet<>();
        for (BlueprintFileScanner.Entry e : entries) {
            records++;
            if (e.status() != BlueprintFileScanner.Status.KNOWN_ARCHIVE) {
                skipped++;
                d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.blueprintSkipped", e.relative(), e.status().name()));
                continue;
            }
            if (!seenHash.add(e.sha256())) {
                skipped++; conflicts.add(new ImportConflict(kind(), e.relative(), "blueprints/" + e.sha256(), "content-duplicate", List.of("SKIP", "KEEP_BOTH")));
                continue;
            }
            String name = QueueImporterNames.safe(e.relative());
            if (write) ctx.put(new DataKey(ctx.targetScopeId(), DataKey.NO_DIMENSION, "migrate-legacy", "blueprint-" + records),
                    new LegacyQueueCodec.ManifestCodec(), new LegacyQueueCodec.Manifest("legacy-blueprint-archive-reference-v1", e.sha256(),
                            List.of("source=" + name + "|bytes=" + e.bytes() + "|sha256=" + e.sha256()
                                    + "|readOnlyCopy=false|anchorImported=false|buildOrderCreated=false")));
            accepted++;
            d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.blueprintArchiveOnly", e.relative(), "NEEDS_HOST_COPY_PORT"));
        }
        if (records == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "blueprints", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, skipped, conflicts.size(), rejected);
        return new ImportSummary(kind(), records, accepted, skipped, rejected, conflicts, d);
    }
    /** Local bounded filename sanitizer; references only, never a filesystem write name. */
    private static final class QueueImporterNames {
        static String safe(String value) { return value.replaceAll("[^A-Za-z0-9_.-]", "_"); }
    }
}
