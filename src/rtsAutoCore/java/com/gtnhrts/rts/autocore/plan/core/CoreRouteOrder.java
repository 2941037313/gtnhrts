package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.autocore.recipe.direction.DirectionKind;

/** Deterministic default order: pinned first, non-recycle before recycle, recipe id, stage. */
public final class CoreRouteOrder implements RouteOrder {

    @Override
    public int compare(RouteFacts left, RouteFacts right) {
        boolean leftPinned = left.option().pinned();
        boolean rightPinned = right.option().pinned();
        if (leftPinned != rightPinned) {
            return leftPinned ? -1 : 1;
        }
        boolean leftRecycle = left.option().kind() == DirectionKind.RECYCLE;
        boolean rightRecycle = right.option().kind() == DirectionKind.RECYCLE;
        if (leftRecycle != rightRecycle) {
            return leftRecycle ? 1 : -1;
        }
        int recipe = left.option().recipe().id().canonical()
                .compareTo(right.option().recipe().id().canonical());
        if (recipe != 0) {
            return recipe;
        }
        return Integer.compare(left.stageIndex(), right.stageIndex());
    }
}
