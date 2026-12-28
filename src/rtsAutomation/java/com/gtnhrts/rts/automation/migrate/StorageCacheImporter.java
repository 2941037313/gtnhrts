package com.gtnhrts.rts.automation.migrate;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.legacy.LegacyQueueCodec;
import java.util.*;
/** Old cache is report-only STALE metadata. It never becomes StorageSnapshot, stock, reservation or supply. */
public final class StorageCacheImporter implements Importer {
    /** Neutral archive record, deliberately contains no quantity field. */
    public record StaleMetadata(String label, String position, String sourceHash, String evidence, String state) { }
    @Override public ImportKind kind() { return ImportKind.STORAGE_CACHE; }
    @Override public String id() { return "legacy.storage-cache"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false); ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected()); return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>(); int records = 0, accepted = 0, rejected = 0;
        for (LegacyImportSupport.Hit h : safeHits(ctx, "storage_cache")) for (Map<String,String> o : LegacyQueueCodec.parse(h.text())) {
            records++;
            StaleMetadata meta = new StaleMetadata(QueueImporter.safe(o.getOrDefault("label", o.getOrDefault("name", "legacy-cache-" + records))),
                    QueueImporter.safe(o.getOrDefault("position", o.getOrDefault("pos", "unknown"))), h.sha256(), "legacy-cache-untrusted", "STALE");
            if (write) QueueImporter.put(ctx, "storage-cache-" + h.index() + "-" + records, "legacy-storage-cache-stale-v1", h.sha256(),
                    List.of("label=" + meta.label() + "|position=" + meta.position() + "|state=STALE|stockAuthority=false|usableAmount=none"));
            accepted++;
            d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.storageCacheStale", h.relative(), meta.label()));
        }
        if (records == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "storage-cache", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, 0, 0, rejected);
        return new ImportSummary(kind(), records, accepted, 0, rejected, List.of(), d);
    }
    private static List<LegacyImportSupport.Hit> safeHits(ImportContext ctx, String name) {
        try { return LegacyImportSupport.hits(ctx, name); } catch (Exception e) { return List.of(); }
    }
}
