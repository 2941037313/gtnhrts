package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.WaterFillAction;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 回归测试：耐火砖多波次陶桶打水稳定性（初次同步宽限、水源重判退避、
 * 打水前腾槽阈值与桶位校验对齐、以及缺空桶失败后的自动重规划恢复）。
 */
class WaterFillStabilityTest {

    @Test
    void missingEmptyBucketWaitsForInitialInventorySyncEvenAtZeroAttempts() {
        assertTrue(WaterFillAction.PacingPolicy.shouldWaitForMissingEmpty(0, 0, false));
        assertTrue(WaterFillAction.PacingPolicy.shouldWaitForMissingEmpty(0, WaterFillAction.PacingPolicy.INITIAL_SYNC_TICKS - 1, false));
        assertFalse(WaterFillAction.PacingPolicy.shouldWaitForMissingEmpty(0, WaterFillAction.PacingPolicy.INITIAL_SYNC_TICKS, false));

        // 光标仍持有物品或已有发包记录时给予更长的同步窗口
        assertTrue(WaterFillAction.PacingPolicy.shouldWaitForMissingEmpty(0, WaterFillAction.PacingPolicy.INITIAL_SYNC_TICKS, true));
        assertTrue(WaterFillAction.PacingPolicy.shouldWaitForMissingEmpty(1, WaterFillAction.PacingPolicy.INVENTORY_SYNC_TICKS - 1, false));
        assertFalse(WaterFillAction.PacingPolicy.shouldWaitForMissingEmpty(1, WaterFillAction.PacingPolicy.INVENTORY_SYNC_TICKS, false));
    }

    @Test
    void liquidSourceSettleRetryCoversWaterRegenerationAndServerRoundTrip() {
        int liquidRetry = WaterFillAction.PacingPolicy.settleRetryTicks(true, false, false, false);
        assertTrue(liquidRetry >= WaterFillAction.PacingPolicy.LIQUID_RETRY_TICKS);
        assertTrue(liquidRetry > WaterFillAction.PacingPolicy.MAX_SETTLE_TICKS);
        assertEquals(WaterFillAction.PacingPolicy.RESERVOIR_RETRY_TICKS,
                WaterFillAction.PacingPolicy.settleRetryTicks(false, true, false, false));
        assertEquals(WaterFillAction.PacingPolicy.INVENTORY_SYNC_TICKS,
                WaterFillAction.PacingPolicy.settleRetryTicks(false, false, true, false));
        assertEquals(WaterFillAction.PacingPolicy.INVENTORY_SYNC_TICKS,
                WaterFillAction.PacingPolicy.settleRetryTicks(true, false, false, true));
    }

    @Test
    void waterFillMinFreeSlotsAlwaysSatisfiesBucketGrowthGuard() {
        ItemKey clayEmpty = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "烤制的黏土桶");
        ItemKey clayWater = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater", 0, "烤制的粘土水桶");
        RecipeStep fillStep = new RecipeStep(
                "water_fill:clay_bucket",
                RecipeStep.Kind.WATER_FILL,
                "gtnhrts:water_source",
                0, -1, 10,
                List.of(IngredientSpec.consumed(clayEmpty, 1)),
                List.of(),
                false,
                clayWater,
                1,
                List.of());
        WorldStation pool = WorldStation.waterSource(new BlockPos3(0, 64, 0));

        for (int batches : new int[]{1, 2, 3, 4, 8}) {
            ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(
                    0, fillStep, pool, batches, batches,
                    Map.of(clayEmpty, batches), Collections.emptyList(), Collections.emptySet());
            int requiredAfterFetch = ProductionJob.requiredFreeSlotsForBucketGrowth(stage);
            int minFree = ProductionJob.computeMinFreeSlotsForPendingStage(stage, 0);
            assertTrue(minFree >= requiredAfterFetch,
                    "batches=" + batches + " minFree=" + minFree + " must be >= " + requiredAfterFetch);
        }
    }

    @Test
    void missingWaterContainerFailureTriggersBoundedAutoReplan() {
        String zhReason = "本批打水已取得 0/3，背包还缺 3 个烤制的黏土桶";
        String enReason = "Filled 0/3; missing 3 more Clay Bucket";

        assertTrue(WaterFillAction.PacingPolicy.isMissingEmptyContainerFailure(zhReason));
        assertTrue(WaterFillAction.PacingPolicy.isMissingEmptyContainerFailure(enReason));
        assertFalse(WaterFillAction.PacingPolicy.isMissingEmptyContainerFailure("Cannot reach Water Source at (0,64,0)"));

        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanMissingWaterContainer(zhReason, 0));
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanMissingWaterContainer(enReason, 11));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanMissingWaterContainer(zhReason, 12));
    }
}
