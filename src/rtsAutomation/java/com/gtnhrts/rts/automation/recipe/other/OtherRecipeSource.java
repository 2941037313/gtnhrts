package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeSource;

public final class OtherRecipeSource implements RecipeSource {
    private final OtherRecipeReader reader;
    private final String sourceId;
    private final long revision;
    private final boolean available;
    private final OtherReadContext context;

    OtherRecipeSource(OtherRecipeReader reader, String sourceId, long revision, boolean available,
            OtherReadContext context) {
        this.reader = reader;
        this.sourceId = sourceId;
        this.revision = revision;
        this.available = available;
        this.context = context;
    }
    @Override public String sourceId() { return sourceId; }
    @Override public long revision() { return revision; }
    @Override public boolean available() { return available; }
    @Override public RecipeCatalog read() { return reader.readSource(sourceId, context).catalog(); }
}
