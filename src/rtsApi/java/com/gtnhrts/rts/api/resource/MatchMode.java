package com.gtnhrts.rts.api.resource;

/** EXACT is the only mode allowed for taking stock; the other two are planning-only. */
public enum MatchMode {
    EXACT,
    RECIPE_EQUIVALENT,
    ORE_EQUIVALENT
}
