package com.gtnhrts.production.scheduling.policy;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** 空排液流体单元与桶兜底保护策略（纯 Java 零副作用）。 */
public final class EmptyDrainContainerPolicy {
    public static final int MAX_SAFE_BUCKET_DRAIN_FALLBACK = 2;

    private EmptyDrainContainerPolicy() {}

    public static int computeSafeBucketDrainCap(int remainingCellNeed,
                                                int freeMainInvSlots,
                                                boolean bucketCanAcceptStageFluid) {
        if (!bucketCanAcceptStageFluid || remainingCellNeed <= 0) {
            return 0;
        }
        int safeByFreeSlots = Math.max(0, freeMainInvSlots - 3);
        return Math.min(MAX_SAFE_BUCKET_DRAIN_FALLBACK, Math.min(remainingCellNeed, safeByFreeSlots));
    }

    public static Set<ItemKey> computeProtectedDrainContainerKeys(boolean hasFluidWork,
                                                                  ItemKey ufcKey,
                                                                  boolean allowStandardCells,
                                                                  boolean allowBuckets) {
        if (!hasFluidWork) {
            return Collections.emptySet();
        }
        Set<ItemKey> keep = new LinkedHashSet<>(4);
        keep.add(ufcKey != null ? ufcKey : ItemKey.of("IC2:itemFluidCell", 0, "Universal Fluid Cell"));
        if (allowStandardCells) {
            keep.add(ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell"));
        }
        if (allowBuckets) {
            keep.add(ItemKey.of("minecraft:bucket", 0, "Bucket"));
            keep.add(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket"));
        }
        return keep;
    }
}
