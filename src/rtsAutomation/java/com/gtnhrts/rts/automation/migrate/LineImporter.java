package com.gtnhrts.rts.automation.migrate;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.legacy.LegacyLineCodec;
import java.util.*;
/** Lines/external IO are imported as unverified configuration records only; nothing is dispatched. */
public final class LineImporter implements Importer {
    @Override public ImportKind kind() { return ImportKind.LINE; }
    @Override public String id() { return "legacy.lines"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false); ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected()); return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>(); int records = 0, accepted = 0, rejected = 0;
        try {
            for (LegacyImportSupport.Hit h : LegacyImportSupport.hits(ctx, "line")) for (Map<String,String> o : LegacyLineCodec.parse(h.text())) {
                records++;
                if (o.isEmpty() || (o.containsKey("malformed") && Boolean.parseBoolean(o.get("malformed")))) { rejected++; continue; }
                String binding = QueueImporter.safe(o.getOrDefault("id", "legacy-line-" + records));
                String coords = QueueImporter.safe(o.getOrDefault("pos", o.getOrDefault("binding", "unbound")));
                String mode = QueueImporter.safe(o.getOrDefault("mode", "UNKNOWN"));
                String line = "binding=" + binding + "|coordinates=" + coords + "|mode=" + mode + "|status=NEEDS_REVERIFY|dispatch=false";
                if (write) QueueImporter.put(ctx, "line-" + h.index() + "-" + records, "legacy-line-needs-reverify-v1", h.sha256(), List.of(line));
                accepted++;
                d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.lineNeedsReverify", h.relative(), binding));
            }
        } catch (Exception e) { rejected++; d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "lines", "invalid")); }
        if (records == 0 && rejected == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "lines", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, 0, 0, rejected);
        return new ImportSummary(kind(), records, accepted, 0, rejected, List.of(), d);
    }
}
