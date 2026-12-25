package com.gtnhrts.rts.autocore.recipe.favorite;

/**
 * How a favorite may influence planning. {@link #PINNED} is the only mode that can be turned into
 * a C04 {@code PlanPolicy.pins} entry, and only through the explicit pure policy helper.
 * {@link #PREFERRED} is an advisory common choice and {@link #MANUAL} is an advisory manual-branch
 * choice; neither is silently written into a running order or a planner policy.
 */
public enum FavoriteSelectionMode {
    PINNED,
    PREFERRED,
    MANUAL
}
