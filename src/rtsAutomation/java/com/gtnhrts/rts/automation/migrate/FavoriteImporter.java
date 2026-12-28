package com.gtnhrts.rts.automation.migrate;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.legacy.LegacyFavoriteCodec;
import java.util.*;
/** Pins/favorites: ambiguous pins are quarantined in the report, never enabled by old id. */
public final class FavoriteImporter implements Importer {
    @Override public ImportKind kind() { return ImportKind.FAVORITE; }
    @Override public String id() { return "legacy.favorites"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false);
        ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected());
        return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>();
        int records = 0, accepted = 0, skipped = 0, rejected = 0;
        try {
            Map<String, Integer> seen = new LinkedHashMap<>();
            for (LegacyImportSupport.Hit h : LegacyImportSupport.hits(ctx, "favorites", "pins")) for (Map<String,String> o : LegacyFavoriteCodec.parse(h.text())) {
                records++;
                String name = QueueImporter.safe(o.getOrDefault("name", o.getOrDefault("title", "legacy")));
                String target = QueueImporter.safe(o.getOrDefault("target", o.getOrDefault("recipe", o.getOrDefault("id", ""))));
                String candidates = o.getOrDefault("candidates", o.getOrDefault("matches", ""));
                if (target.isBlank() || candidates.matches(".*[,;].*")) {
                    skipped++;
                    d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.favoriteNeedsRepair", h.relative(), name));
                    continue;
                }
                String content = target + "|" + QueueImporter.safe(o.getOrDefault("process", o.getOrDefault("traits", "")));
                String group = h.relative() + ":" + name;
                int occurrence = seen.merge(group + ":" + content, 1, Integer::sum);
                if (occurrence > 1) { skipped++; continue; }
                int used = seen.merge(group + ":__used", 1, Integer::sum);
                String unique = used == 1 ? name : name + "-" + used;
                if (write) QueueImporter.put(ctx, "favorite-" + h.index() + "-" + records, "legacy-favorite-verified-v1", h.sha256(), List.of("name=" + unique + "|target=" + target + "|enabled=false"));
                accepted++;
            }
        } catch (Exception e) { rejected++; d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "favorites", "invalid")); }
        if (records == 0 && rejected == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "favorites", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, skipped, 0, rejected);
        return new ImportSummary(kind(), records, accepted, skipped, rejected, List.of(), d);
    }
}
