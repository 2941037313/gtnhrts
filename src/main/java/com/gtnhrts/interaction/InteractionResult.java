package com.gtnhrts.interaction;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 一次原子交互结束后的不可变回执账单。
 *
 * <p>无论成功还是部分失败，交互层只如实汇报“实际发生了哪些物理转移”，
 * 由上层生产账本决定如何记账、抵扣或重规划。
 */
public final class InteractionResult {
    private final boolean ok;
    private final InteractionFailure failure;
    private final String detail;
    private final BlockPos3 targetPos;
    private final Map<ItemKey, Integer> itemsTakenFromTarget;
    private final Map<ItemKey, Integer> itemsPutIntoTarget;
    private final Map<String, Integer> fluidsDrainedMb;
    private final int craftedItems;

    private InteractionResult(boolean ok,
                              InteractionFailure failure,
                              String detail,
                              BlockPos3 targetPos,
                              Map<ItemKey, Integer> itemsTakenFromTarget,
                              Map<ItemKey, Integer> itemsPutIntoTarget,
                              Map<String, Integer> fluidsDrainedMb,
                              int craftedItems) {
        if (ok && failure != null) {
            throw new IllegalArgumentException("Successful InteractionResult cannot carry a failure code");
        }
        if (!ok && failure == null) {
            throw new IllegalArgumentException("Failed InteractionResult must specify an InteractionFailure");
        }
        this.ok = ok;
        this.failure = failure;
        this.detail = detail == null ? "" : detail;
        this.targetPos = targetPos;
        this.itemsTakenFromTarget = freezePositive(itemsTakenFromTarget);
        this.itemsPutIntoTarget = freezePositive(itemsPutIntoTarget);
        this.fluidsDrainedMb = freezePositiveStrings(fluidsDrainedMb);
        this.craftedItems = Math.max(0, craftedItems);
    }

    public static Builder success(BlockPos3 targetPos) {
        return new Builder(true, null, targetPos);
    }

    public static Builder fail(InteractionFailure failure, BlockPos3 targetPos, String detail) {
        return new Builder(false, Objects.requireNonNull(failure, "failure"), targetPos).detail(detail);
    }

    public boolean isOk() { return ok; }
    public InteractionFailure failure() { return failure; }
    public String detail() { return detail; }
    public BlockPos3 targetPos() { return targetPos; }

    /** 实际从目标容器/机器取入玩家背包的物品数量。 */
    public Map<ItemKey, Integer> itemsTakenFromTarget() { return itemsTakenFromTarget; }

    /** 实际从玩家背包放入目标容器/机器（含燃料）的物品数量。 */
    public Map<ItemKey, Integer> itemsPutIntoTarget() { return itemsPutIntoTarget; }

    /** 实际从目标机器/储罐直接排出的流体数量（单位 mB）。 */
    public Map<String, Integer> fluidsDrainedMb() { return fluidsDrainedMb; }

    /** 工作台/特殊制作交互实际产出的件数。 */
    public int craftedItems() { return craftedItems; }

    public boolean hasAnyPhysicalTransfer() {
        return !itemsTakenFromTarget.isEmpty()
                || !itemsPutIntoTarget.isEmpty()
                || !fluidsDrainedMb.isEmpty()
                || craftedItems > 0;
    }

    public static final class Builder {
        private final boolean ok;
        private final InteractionFailure failure;
        private final BlockPos3 targetPos;
        private String detail = "";
        private final Map<ItemKey, Integer> taken = new LinkedHashMap<>();
        private final Map<ItemKey, Integer> put = new LinkedHashMap<>();
        private final Map<String, Integer> fluids = new LinkedHashMap<>();
        private int crafted;

        private Builder(boolean ok, InteractionFailure failure, BlockPos3 targetPos) {
            this.ok = ok;
            this.failure = failure;
            this.targetPos = targetPos;
        }

        public Builder detail(String detail) {
            this.detail = detail == null ? "" : detail;
            return this;
        }

        public Builder took(ItemKey key, int amount) {
            if (key != null && amount > 0) taken.merge(key, amount, Integer::sum);
            return this;
        }

        public Builder put(ItemKey key, int amount) {
            if (key != null && amount > 0) put.merge(key, amount, Integer::sum);
            return this;
        }

        public Builder drainedFluid(String fluidName, int mb) {
            if (fluidName != null && !fluidName.isEmpty() && mb > 0) fluids.merge(fluidName, mb, Integer::sum);
            return this;
        }

        public Builder crafted(int items) {
            if (items > 0) crafted += items;
            return this;
        }

        public InteractionResult build() {
            return new InteractionResult(ok, failure, detail, targetPos, taken, put, fluids, crafted);
        }
    }

    private static Map<ItemKey, Integer> freezePositive(Map<ItemKey, Integer> src) {
        if (src == null || src.isEmpty()) return Collections.emptyMap();
        Map<ItemKey, Integer> copy = new LinkedHashMap<>();
        src.forEach((k, v) -> {
            if (k != null && v != null && v > 0) copy.put(k, v);
        });
        return copy.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(copy);
    }

    private static Map<String, Integer> freezePositiveStrings(Map<String, Integer> src) {
        if (src == null || src.isEmpty()) return Collections.emptyMap();
        Map<String, Integer> copy = new LinkedHashMap<>();
        src.forEach((k, v) -> {
            if (k != null && !k.isEmpty() && v != null && v > 0) copy.put(k, v);
        });
        return copy.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(copy);
    }
}
