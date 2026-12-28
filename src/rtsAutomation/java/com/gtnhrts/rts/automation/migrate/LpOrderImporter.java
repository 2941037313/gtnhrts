package com.gtnhrts.rts.automation.migrate;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.legacy.LegacyLpOrderCodec;
import java.util.*;
/** Old .order files become NEEDS_ATTENTION references. Never submit, resend, cancel or delete old files. */
public final class LpOrderImporter implements Importer {
    @Override public ImportKind kind() { return ImportKind.LP_ORDER; }
    @Override public String id() { return "legacy.lp-orders"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false); ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected()); return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>(); int records = 0, accepted = 0, rejected = 0;
        try {
            for (LegacyImportSupport.Hit h : LegacyImportSupport.hits(ctx, ".order", "lp_orders")) for (Map<String,String> o : LegacyLpOrderCodec.parse(h.text())) {
                records++;
                List<String> safeLines = new ArrayList<>();
                for (String line : o.values()) safeLines.add(QueueImporter.safe(line));
                if (safeLines.isEmpty()) { rejected++; continue; }
                if (write) QueueImporter.put(ctx, "lp-order-" + h.index() + "-" + records, "legacy-lp-order-needs-attention-v1", h.sha256(), safeLines);
                accepted++;
                d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.lpOrderNeedsAttention", h.relative(), "NEEDS_ATTENTION"));
            }
        } catch (Exception e) { rejected++; d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "lp-orders", "invalid")); }
        if (records == 0 && rejected == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "lp-orders", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, 0, 0, rejected);
        return new ImportSummary(kind(), records, accepted, 0, rejected, List.of(), d);
    }
}
