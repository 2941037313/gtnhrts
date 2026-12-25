package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.RecipeSource;
import java.util.*;

public final class GtRecipeReader {
    private final GtRecipeScanner scanner;
    public GtRecipeReader(GtRecipeScanner scanner) {
        this.scanner = Objects.requireNonNull(scanner, "scanner");
    }
    public GtRecipeReadResult readAll(GtReadContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        return GtRecipeMapper.map(ctx, scanner.scan(ctx));
    }
    public GtRecipeReadResult readMap(String mapKey, GtReadContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        if (mapKey == null || mapKey.isBlank()) throw new IllegalArgumentException("mapKey required");
        GtRecipeSnapshot snapshot = scanner.scan(ctx);
        List<GtMapScan> maps = new ArrayList<>();
        for (GtMapScan map : snapshot.maps()) {
            if (GtRecipeMapper.mapKeyOf(map.registeredName()).equals(mapKey)) maps.add(map);
        }
        List<GtScanIssue> issues = new ArrayList<>();
        if (available(snapshot)) {
            for (GtScanIssue issue : snapshot.issues()) {
                Object m = issue.args().get("mapKey");
                if (mapKey.equals(m) || "gt.recipe".equals(m) || "gt".equals(m)) issues.add(issue);
            }
            if (maps.isEmpty()) {
                issues.add(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "map_unsupported", mapKey,
                        Map.of("sample", mapKey)));
            }
        } else {
            issues.addAll(snapshot.issues());
        }
        GtRecipeSnapshot filtered = new GtRecipeSnapshot(snapshot.observedAtTick(), maps, issues,
                snapshot.circuitTable());
        return GtRecipeMapper.map(ctx, filtered);
    }
    public List<RecipeSource> sources(GtReadContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        GtRecipeSnapshot snapshot = scanner.scan(ctx);
        return List.of(new GtRecipeSource(this, ctx.revision(), available(snapshot), ctx));
    }
    static boolean available(GtRecipeSnapshot snapshot) {
        if (!snapshot.circuitTable().available()) return false;
        for (GtScanIssue issue : snapshot.issues()) {
            if (issue.messageKey().endsWith(".gt_api_incompatible")) return false;
        }
        return true;
    }
}
