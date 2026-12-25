package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import java.util.*;

public record GtRecipeReadResult(RecipeCatalog catalog, List<String> groups,
        GtRecipeLayoutIndex layouts, List<GtScanIssue> issues) {
    public GtRecipeReadResult {
        Objects.requireNonNull(catalog, "catalog");
        groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
        Objects.requireNonNull(layouts, "layouts");
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
    }
}
