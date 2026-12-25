package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeSource;
import java.util.Objects;

public final class VanillaRecipeSource implements RecipeSource {
    private final VanillaRecipeReader reader;
    private final String sourceId;
    private final long revision;
    private final boolean available;
    private final RecipeReadContext context;

    VanillaRecipeSource(VanillaRecipeReader reader, String sourceId, long revision,
            boolean available, RecipeReadContext context) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
        this.revision = revision;
        this.available = available;
        this.context = Objects.requireNonNull(context, "context");
    }

    @Override public String sourceId() { return sourceId; }
    @Override public long revision() { return revision; }
    @Override public boolean available() { return available; }
    @Override public RecipeCatalog read() { return reader.readProvider(sourceId, context).catalog(); }
}
