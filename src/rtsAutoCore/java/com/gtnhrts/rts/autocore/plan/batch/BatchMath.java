package com.gtnhrts.rts.autocore.plan.batch;

import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Stateless integer/long arithmetic for P057 BatchPlanner inheritance points. */
public final class BatchMath {

    private BatchMath() {
    }

    /** Thrown when a valid request exceeds a configured arithmetic limit. */
    public static final class BatchLimitExceededException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final long requiredBatches;
        private final int limit;

        public BatchLimitExceededException(long requiredBatches, int limit) {
            super("batches exceed limit " + limit);
            this.requiredBatches = requiredBatches;
            this.limit = limit;
        }

        public long requiredBatches() {
            return requiredBatches;
        }

        public int limit() {
            return limit;
        }
    }

    public static int batchesFor(int need, int yield, BatchLimits limits) {
        if (need <= 0 || yield <= 0 || limits == null) {
            throw new IllegalArgumentException("need/yield must be > 0 and limits non-null");
        }
        long batches = ((long) need + (long) yield - 1L) / (long) yield;
        if (batches > Integer.MAX_VALUE || batches > limits.maxBatchesPerStage()) {
            throw new BatchLimitExceededException(batches, limits.maxBatchesPerStage());
        }
        return (int) batches;
    }

    /** Surplus yielded by the smallest sufficient whole-batch count: batches*yield - need. */
    public static int carry(int need, int yield) {
        if (need <= 0 || yield <= 0) {
            throw new IllegalArgumentException("need/yield must be > 0");
        }
        long batches = ((long) need + (long) yield - 1L) / (long) yield;
        long produced = batches * (long) yield;
        if (produced > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("carry overflow");
        }
        return (int) produced - need;
    }

    /**
     * Public pure resolver used by {@link #effectiveQuantum(Recipe, Ingredient)} and tests.
     * Non-CONSUME ingredients are independent of Q and resolve to valid quantum zero.
     */
    public static QuantumResolution resolveQuantum(RecipeKind kind, int count, int declaredQuantum,
            boolean hasFluidAlternatives, boolean consumed) {
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null");
        }
        if (!consumed) {
            return QuantumResolution.ignored();
        }
        if (declaredQuantum < 0) {
            return QuantumResolution.invalid("quantum_invalid",
                    QuantumResolution.QuantumKind.EXPLICIT);
        }
        int quantum;
        QuantumResolution.QuantumKind quantumKind;
        if (declaredQuantum > 0) {
            quantum = declaredQuantum;
            quantumKind = QuantumResolution.QuantumKind.EXPLICIT;
        } else if (hasFluidAlternatives) {
            quantum = 1;
            quantumKind = QuantumResolution.QuantumKind.DERIVED_FLUID;
        } else if (kind == RecipeKind.MACHINE || kind == RecipeKind.SMELTERY) {
            quantum = count;
            quantumKind = QuantumResolution.QuantumKind.DERIVED_FIXED_SLOT;
        } else {
            quantum = 1;
            quantumKind = QuantumResolution.QuantumKind.DERIVED_UNIT;
        }
        if (count <= 0 || quantum <= 0 || quantum > count || count % quantum != 0) {
            return QuantumResolution.invalid("quantum_invalid", quantumKind);
        }
        return QuantumResolution.valid(quantum, quantumKind);
    }

    public static QuantumResolution effectiveQuantum(Recipe recipe, Ingredient ingredient) {
        if (recipe == null || ingredient == null) {
            throw new IllegalArgumentException("recipe and ingredient must not be null");
        }
        return resolveQuantum(recipe.kind(), ingredient.count(), ingredient.batchQuantum(),
                !ingredient.anyOfFluids().isEmpty(), ingredient.use() == IngredientUse.CONSUME);
    }

    /** Batches per shard: quotient plus one for the first remainder shards. */
    public static List<Integer> shardDistribution(int batches, int shardCount) {
        if (batches <= 0 || shardCount <= 0 || shardCount > batches) {
            throw new IllegalArgumentException("require 1 <= shardCount <= batches");
        }
        int quotient = batches / shardCount;
        int remainder = batches % shardCount;
        List<Integer> result = new ArrayList<>(shardCount);
        for (int i = 0; i < shardCount; i++) {
            result.add(quotient + (i < remainder ? 1 : 0));
        }
        return Collections.unmodifiableList(result);
    }

    public static int toolUses(int usesPerBatch, int batches) {
        if (usesPerBatch < 0 || batches <= 0) {
            throw new IllegalArgumentException("usesPerBatch must be >= 0 and batches > 0");
        }
        long uses = (long) usesPerBatch * batches;
        if (uses > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("toolUses overflow");
        }
        return (int) uses;
    }
}
