package com.gtnhrts.rts.automation.migrate;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.legacy.LegacyRuleCodec;
import java.util.*;
/** Rules are kept scoped; black/white conflicts and unknown dimensions are reported, not guessed. */
public final class RuleImporter implements Importer {
    @Override public ImportKind kind() { return ImportKind.FILTER; }
    @Override public String id() { return "legacy.rules"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false); ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected()); return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>(); List<ImportConflict> conflicts = new ArrayList<>();
        int records = 0, accepted = 0, skipped = 0, rejected = 0;
        try {
            Map<String,String> chosen = new LinkedHashMap<>();
            for (LegacyImportSupport.Hit h : LegacyImportSupport.hits(ctx, "filters", "blacklist", "disabled")) for (Map<String,String> o : LegacyRuleCodec.parse(h.text())) {
                records++;
                String dim = o.getOrDefault("dimension", "-1"), x = o.get("x"), y = o.get("y"), z = o.get("z");
                String list = o.getOrDefault("list", h.relative().toLowerCase(Locale.ROOT).contains("black") ? "BLACKLIST" : "WHITELIST").toUpperCase(Locale.ROOT);
                String rule = o.getOrDefault("rule", o.getOrDefault("type", "CELL"));
                if (x == null || y == null || z == null || dim.equals("-999") || dim.isBlank()
                        || dim.equalsIgnoreCase("unknown") || !Set.of("BLACKLIST","WHITELIST").contains(list)) {
                    rejected++; d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.ruleUnmappable", h.relative(), rule)); continue;
                }
                String cell = dim + ":" + x + "," + y + "," + z;
                String prior = chosen.get(cell);
                if (prior != null && !prior.equals(list)) {
                    skipped++; conflicts.add(new ImportConflict(kind(), h.relative() + "#" + records, "rules/" + cell, "black-white-conflict", List.of("BLACKLIST", "WHITELIST")));
                    d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.ruleConflict", h.relative(), cell)); continue;
                }
                chosen.put(cell, list);
                String line = "cell=" + cell + "|list=" + list + "|rule=" + QueueImporter.safe(rule) + "|scope=" + ctx.targetScope() + "|server=local-only";
                if (write) QueueImporter.put(ctx, "rule-" + h.index() + "-" + records, "legacy-rule-scoped-v1", h.sha256(), List.of(line));
                accepted++;
            }
        } catch (Exception e) { rejected++; d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "rules", "invalid")); }
        if (records == 0 && rejected == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "rules", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, skipped, conflicts.size(), rejected);
        return new ImportSummary(kind(), records, accepted, skipped, rejected, conflicts, d);
    }
}
