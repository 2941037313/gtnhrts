package com.gtnhrts.api.ui;

import com.gtnhrts.world.BlockPos3;

/** Identity of the actual order, independent of the player's current recipe filter. */
public record MagicTaskTarget(String recipeId, String product, BlockPos3 station) {}
