package com.gtnhrts.rts.autocore.plan.batch;

import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** Arithmetic tool-use totals; availability, replacement and fuel remain P060/P057 duties. */
public record ToolDurabilityPlan(
        List<ItemKey> tools,
        int usesPerBatch,
        int totalUses,
        boolean usageKnown,
        List<ToolShardUses> perShard) {

    public record ToolShardUses(int shardIndex, int toolUses) {
        public ToolShardUses {
            if (shardIndex < 0 || toolUses < 0) {
                throw new IllegalArgumentException("shardIndex/toolUses must be >= 0");
            }
        }
    }

    public ToolDurabilityPlan {
        List<ItemKey> toolCopy = new ArrayList<>();
        for (ItemKey tool : Objects.requireNonNull(tools, "tools")) {
            toolCopy.add(Objects.requireNonNull(tool, "tool"));
        }
        toolCopy.sort(Comparator.comparing(ItemKey::canonical));
        LinkedHashSet<ItemKey> unique = new LinkedHashSet<>();
        for (ItemKey tool : toolCopy) {
            unique.add(tool);
        }
        tools = Collections.unmodifiableList(new ArrayList<>(unique));
        if (usesPerBatch < 0 || totalUses < 0) {
            throw new IllegalArgumentException("tool uses must be >= 0");
        }
        List<ToolShardUses> shardCopy = new ArrayList<>();
        for (ToolShardUses uses : Objects.requireNonNull(perShard, "perShard")) {
            shardCopy.add(Objects.requireNonNull(uses, "shard tool uses"));
        }
        shardCopy.sort(Comparator.comparingInt(ToolShardUses::shardIndex));
        long sum = 0L;
        for (int i = 0; i < shardCopy.size(); i++) {
            if (shardCopy.get(i).shardIndex() != i) {
                throw new IllegalArgumentException("shard tool-use indexes must be contiguous");
            }
            sum += shardCopy.get(i).toolUses();
        }
        if (sum > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("tool uses overflow");
        }
        if (!shardCopy.isEmpty() && sum != totalUses) {
            throw new IllegalArgumentException("perShard tool uses must sum to totalUses");
        }
        perShard = Collections.unmodifiableList(shardCopy);
    }

    public static ToolDurabilityPlan plan(Recipe recipe, int batches, List<Integer> shardBatches) {
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(shardBatches, "shardBatches");
        if (batches <= 0 || shardBatches.isEmpty()) {
            throw new IllegalArgumentException("batches and shardBatches must be non-empty/positive");
        }
        long uses = 0L;
        boolean known = true;
        LinkedHashSet<ItemKey> tools = new LinkedHashSet<>();
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient == null || ingredient.use() != IngredientUse.TOOL) {
                continue;
            }
            if (ingredient.toolUsesPerBatch() == 0 || ingredient.anyOfItems().isEmpty()) {
                known = false;
            }
            uses += ingredient.toolUsesPerBatch();
            if (uses > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("tool uses per batch overflow");
            }
            tools.addAll(ingredient.anyOfItems());
        }
        int usesPerBatch = (int) uses;
        int totalUses = BatchMath.toolUses(usesPerBatch, batches);
        long shardSum = 0L;
        List<ToolShardUses> perShard = new ArrayList<>();
        for (int i = 0; i < shardBatches.size(); i++) {
            Integer shardBatchesValue = shardBatches.get(i);
            if (shardBatchesValue == null || shardBatchesValue <= 0) {
                throw new IllegalArgumentException("shard batches must be > 0");
            }
            shardSum += shardBatchesValue;
            perShard.add(new ToolShardUses(i, BatchMath.toolUses(usesPerBatch, shardBatchesValue)));
        }
        if (shardSum != batches) {
            throw new IllegalArgumentException("shard batches must sum to batches");
        }
        List<ItemKey> toolList = new ArrayList<>(tools);
        toolList.sort(Comparator.comparing(ItemKey::canonical));
        return new ToolDurabilityPlan(toolList, usesPerBatch, totalUses, known, perShard);
    }
}
