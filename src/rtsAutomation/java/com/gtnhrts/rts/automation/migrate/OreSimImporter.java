package com.gtnhrts.rts.automation.migrate;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.legacy.LegacyOreSimCodec;
import java.util.*;
/** Historical measured/predicted evidence is separated. No prediction is treated as an explored ore block. */
public final class OreSimImporter implements Importer {
    /** Neutral read-only history; grade/time retained, seed and live cache deliberately absent. */
    public record OreHistory(String grade, long observedAt, String summary, String sourceHash, boolean authoritative) { }
    @Override public ImportKind kind() { return ImportKind.OTHER; }
    @Override public String id() { return "legacy.oresim"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false); ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected()); return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>(); int records = 0, accepted = 0, rejected = 0;
        for (LegacyImportSupport.Hit h : safeHits(ctx)) for (Map<String,String> o : LegacyOreSimCodec.parse(h.text())) {
            records++;
            String oldGrade = o.getOrDefault("grade", o.getOrDefault("evidence", "PREDICTED")).toUpperCase(Locale.ROOT);
            String grade = oldGrade.contains("MEASURED") || oldGrade.contains("CONFIRMED") ? "MEASURED_HISTORY" : "PREDICTED_HISTORY";
            OreHistory history = new OreHistory(grade, QueueImporter.integer(o.getOrDefault("observedAt", o.getOrDefault("time", "0")), 0),
                    QueueImporter.safe(o.getOrDefault("summary", o.getOrDefault("note", "legacy-history"))), h.sha256(), false);
            if (write) QueueImporter.put(ctx, "oresim-" + h.index() + "-" + records, "legacy-oresim-history-v1", h.sha256(),
                    List.of("grade=" + history.grade() + "|observedAt=" + history.observedAt() + "|summary=" + history.summary()
                            + "|authoritative=false|provenBlock=false|runtimeCache=false"));
            accepted++;
            d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.oresimHistoryOnly", h.relative(), history.grade()));
        }
        if (records == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "oresim", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, 0, 0, rejected);
        return new ImportSummary(kind(), records, accepted, 0, rejected, List.of(), d);
    }
    private static List<LegacyImportSupport.Hit> safeHits(ImportContext ctx) {
        try { return LegacyImportSupport.hits(ctx, "oresim"); } catch (Exception e) { return List.of(); }
    }
}
