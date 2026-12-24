package com.gtnhrts.rts.api.recipe;

/** Read-only recipe source port. */
public interface RecipeSource {

    String sourceId();

    long revision();

    boolean available();

    RecipeCatalog read();
}
