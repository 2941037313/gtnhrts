package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeSource;
import java.util.Objects;

public final class GtRecipeSource implements RecipeSource {
    private final GtRecipeReader reader;
    private final long revision;
    private final boolean available;
    private final GtReadContext context;

    GtRecipeSource(GtRecipeReader reader, long revision, boolean available, GtReadContext context) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.revision = revision;
        this.available = available;
        this.context = Objects.requireNonNull(context, "context");
    }
    @Override public String sourceId() { return "gt.recipe"; }
    @Override public long revision() { return revision; }
    @Override public boolean available() { return available; }
    @Override public RecipeCatalog read() { return reader.readAll(context).catalog(); }
}
