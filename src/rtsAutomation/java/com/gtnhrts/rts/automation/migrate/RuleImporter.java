package com.gtnhrts.rts.automation.migrate;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.migrate.legacy.LegacyRuleCodec;
import com.gtnhrts.rts.autocore.policy.*;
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
                if (write) {
                    int px = QueueImporter.integer(x, 0), py = QueueImporter.integer(y, 0), pz = QueueImporter.integer(z, 0);
                    int dimension = dim.equalsIgnoreCase("overworld") ? 0 : QueueImporter.integer(dim, 0);
                    PolicyRegion region = new PolicyRegion(h.index() + "-" + records, RegionKind.AREA_LIST, dimension,
                            new PolicyBox(px, py, pz, px, py, pz), TargetMask.BOTH,
                            "BLACKLIST".equals(list) ? ListMode.BLACKLIST : ListMode.WHITELIST, true);
                    ctx.put(new com.gtnhrts.rts.api.data.DataKey(ctx.targetScopeId(), com.gtnhrts.rts.api.data.DataKey.NO_DIMENSION,
                            "migrate-legacy", "rule-record-" + h.index() + "-" + records), new PolicyRulesCodec(), PolicyRules.empty().withRegions(List.of(region)));
                }
                accepted++;
            }
        } catch (Exception e) { rejected++; d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "rules", "invalid")); }
        if (records == 0 && rejected == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "rules", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, skipped, conflicts.size(), rejected);
        return new ImportSummary(kind(), records, accepted, skipped, rejected, conflicts, d);
    }
}

/** Persists the real P047 aggregate record in the migration archive namespace; no policy store mutation. */
final class PolicyRulesCodec implements com.gtnhrts.rts.api.data.Codec<PolicyRules> {
    public int dataVersion() { return 1; }
    public Json encode(EncodeContext ctx, PolicyRules value) {
        LinkedHashMap<String, Json> root = new LinkedHashMap<>();
        List<Json> regions = new ArrayList<>();
        for (PolicyRegion r : value.regions()) {
            LinkedHashMap<String, Json> row = new LinkedHashMap<>();
            row.put("id", new Json.Str(r.id())); row.put("kind", new Json.Str(r.kind().name()));
            row.put("dimension", new Json.Num(java.math.BigDecimal.valueOf(r.dimension())));
            row.put("listMode", new Json.Str(r.listMode().name())); row.put("enabled", new Json.Bool(r.enabled()));
            row.put("minX", new Json.Num(java.math.BigDecimal.valueOf(r.box().minX())));
            row.put("minY", new Json.Num(java.math.BigDecimal.valueOf(r.box().minY())));
            row.put("minZ", new Json.Num(java.math.BigDecimal.valueOf(r.box().minZ())));
            row.put("maxX", new Json.Num(java.math.BigDecimal.valueOf(r.box().maxX())));
            row.put("maxY", new Json.Num(java.math.BigDecimal.valueOf(r.box().maxY())));
            row.put("maxZ", new Json.Num(java.math.BigDecimal.valueOf(r.box().maxZ())));
            regions.add(new Json.Obj(row));
        }
        root.put("schema", new Json.Str("policy-rules-real-record-v1")); root.put("regions", new Json.Arr(regions));
        return new Json.Obj(root);
    }
    public PolicyRules decode(DecodeContext ctx, Json json) { throw new DataCodecException("$", "archive write-only"); }
}
