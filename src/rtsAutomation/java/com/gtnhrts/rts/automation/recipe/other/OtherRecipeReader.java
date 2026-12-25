package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.recipe.RecipeSource;
import java.util.*;

public final class OtherRecipeReader {
    private final OtherRecipeScanner scanner;
    public OtherRecipeReader(OtherRecipeScanner scanner) {
        if (scanner == null) throw new IllegalArgumentException("scanner must not be null");
        this.scanner = scanner;
    }
    public OtherRecipeReadResult readAll(OtherReadContext ctx) {
        if (ctx == null) throw new IllegalArgumentException("ctx must not be null");
        return OtherRecipeMapper.map(ctx, scanner.scan(ctx));
    }
    public OtherRecipeReadResult readSource(String sourceId, OtherReadContext ctx) {
        if (ctx == null) throw new IllegalArgumentException("ctx must not be null");
        OtherSourceTable.Entry entry = OtherSourceTable.find(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("unsupported sourceId: " + sourceId));
        OtherRecipeSnapshot snapshot = scanner.scan(ctx);
        List<OtherRawRecipe> raws = new ArrayList<>();
        for (OtherRawRecipe raw : snapshot.sources()) if (sourceId.equals(raw.sourceId())) raws.add(raw);
        List<OtherSourceStatus> statuses = new ArrayList<>();
        boolean found = false;
        for (OtherSourceStatus status : snapshot.statuses()) {
            if (sourceId.equals(status.sourceId())) { statuses.add(status); found = true; }
        }
        if (!found) {
            statuses.add(OtherSourceStatus.unavailable(sourceId, entry.apiMode(), "provider_unavailable", "unverified"));
        }
        List<OtherScanIssue> issues = new ArrayList<>();
        for (OtherScanIssue issue : snapshot.issues()) if (sourceId.equals(issue.sourceId())) issues.add(issue);
        OtherRecipeSnapshot filtered = new OtherRecipeSnapshot(snapshot.observedAtTick(), raws, issues, statuses);
        return OtherRecipeMapper.map(ctx, filtered);
    }
    public List<RecipeSource> sources(OtherReadContext ctx) {
        if (ctx == null) throw new IllegalArgumentException("ctx must not be null");
        OtherRecipeSnapshot snapshot = scanner.scan(ctx);
        Map<String, OtherSourceStatus> bySource = new LinkedHashMap<>();
        for (OtherSourceStatus status : snapshot.statuses()) bySource.putIfAbsent(status.sourceId(), status);
        List<RecipeSource> result = new ArrayList<>();
        for (OtherSourceTable.Entry entry : OtherSourceTable.all()) {
            OtherSourceStatus status = bySource.get(entry.sourceId());
            boolean available = status != null && status.available();
            result.add(new OtherRecipeSource(this, entry.sourceId(), ctx.revision(), available, ctx));
        }
        return List.copyOf(result);
    }
}
