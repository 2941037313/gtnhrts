package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import java.util.*;

public record OtherRecipeReadResult(RecipeCatalog catalog, OtherRecipeLayoutIndex layouts,
        List<OtherLimitation> limitations, List<OtherSourceStatus> statuses,
        List<OtherScanIssue> issues) {
    public OtherRecipeReadResult {
        if (catalog == null) throw new IllegalArgumentException("catalog required");
        if (layouts == null) throw new IllegalArgumentException("layouts required");
        if (limitations == null) throw new IllegalArgumentException("limitations required");
        if (statuses == null) throw new IllegalArgumentException("statuses required");
        if (issues == null) throw new IllegalArgumentException("issues required");
        limitations = List.copyOf(limitations);
        statuses = List.copyOf(statuses);
        issues = List.copyOf(issues);
    }
}
