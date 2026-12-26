package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.direction.AlternativeSlotOrder;
import com.gtnhrts.rts.autocore.recipe.direction.SlotView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Slot-ordered alternative allocation. P056 determines slot and candidate order; this class
 * only performs deterministic stock/production holding, rolling back failed candidate attempts.
 */
final class SlotAllocator {

    @FunctionalInterface
    interface ShortageResolver {
        boolean ensure(ResourceKey key, int amount);
    }

    record Result(
            boolean success,
            List<AllocationLedger.Held> holds,
            Map<ResourceKey, Integer> consumed,
            ResourceKey missingResource,
            int required,
            int available,
            boolean quantumBlocked,
            int quantum,
            List<AltAttempt> attempts,
            List<String> steps,
            List<SlotAllocationEvidence> slotEvidence) {
        /** Backward-compatible legacy shape: typed slot details explicitly absent. */
        public Result(boolean success, List<AllocationLedger.Held> holds, Map<ResourceKey, Integer> consumed,
                ResourceKey missingResource, int required, int available, boolean quantumBlocked, int quantum,
                List<AltAttempt> attempts, List<String> steps) {
            this(success, holds, consumed, missingResource, required, available, quantumBlocked, quantum, attempts,
                    steps, List.of());
        }
    }

    private SlotAllocator() {
    }

    static Result allocate(AllocationLedger ledger, Recipe recipe, int batches, int quantum,
            ShortageResolver resolver) {
        Objects.requireNonNull(ledger, "ledger");
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(resolver, "resolver");
        if (batches <= 0 || quantum <= 0) {
            throw new IllegalArgumentException("batches and quantum must be > 0");
        }
        List<AllocationLedger.Held> holds = new ArrayList<>();
        List<AltAttempt> attempts = new ArrayList<>();
        List<String> steps = new ArrayList<>();
        List<SlotAllocationEvidence> slotEvidence = new ArrayList<>();
        List<SlotView> slots = AlternativeSlotOrder.slots(recipe, ledger.availableForOrdering());
        int slotOrdinal = 0;
        for (SlotView slot : slots) {
            int attemptMark = attempts.size();
            Ingredient ingredient = recipe.inputs().get(slot.ingredientIndex());
            if (ingredient.use() != IngredientUse.CONSUME) {
                slotOrdinal++;
                continue;
            }
            List<ResourceKey> ordered = AlternativeSlotOrder.candidates(slot,
                    ledger.availableForOrdering());
            int rawAvailable = 0;
            for (ResourceKey candidate : ordered) {
                long sum = (long) rawAvailable + ledger.availableRaw(candidate);
                rawAvailable = sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
            }
            long provision = 1L + ((long) (batches - 1) * ingredient.consumeChanceBp() + 9_999L)
                    / 10_000L;
            long requiredLong = provision * ingredient.count();
            if (requiredLong > Integer.MAX_VALUE) {
                slotEvidence.add(new SlotAllocationEvidence(slotOrdinal, slot.ingredientIndex(), Integer.MAX_VALUE,
                        rawAvailable, false, quantum > 1, quantum, List.of()));
                return failure(holds, ledger, ordered.get(0), Integer.MAX_VALUE, rawAvailable,
                        quantum > 1, quantum, attempts, steps, slotEvidence);
            }
            int required = (int) requiredLong;
            steps.add("slot:" + slot.ingredientIndex() + ":required=" + required
                    + ":available=" + rawAvailable);
            if (required % quantum != 0) {
                slotEvidence.add(new SlotAllocationEvidence(slotOrdinal, slot.ingredientIndex(), required,
                        rawAvailable, false, true, quantum, attempts.subList(attemptMark, attempts.size())));
                return failure(holds, ledger, ordered.get(0), required, rawAvailable, true,
                        quantum, attempts, steps, slotEvidence);
            }
            int remaining = required;
            int heldStockInSlot = 0;
            for (ResourceKey candidate : ordered) {
                if (remaining <= 0) {
                    break;
                }
                int held = ledger.holdAvailable(candidate, remaining, 1, holds);
                remaining -= held;
                if (held > 0) {
                    steps.add("alt:" + candidate.canonical() + ":held=" + held);
                    attempts.add(new AltAttempt(candidate, held, true, "allocated", AlternativeOutcome.STOCK_HELD));
                    heldStockInSlot += held;
                }
            }
            if (remaining > 0) {
                // Existing stock across all alternatives is held first; only the true shortage
                // is produced. This permits stock+produced and cross-alternative completion to a
                // total quantum multiple without splitting a slot into fractional units.
                int shortage = remaining;
                AllocationLedger.Snapshot productionBase = ledger.snapshot();
                int productionHoldMark = holds.size();
                for (ResourceKey candidate : ordered) {
                    if (remaining <= 0) {
                        break;
                    }
                    int before = remaining;
                    if (resolver.ensure(candidate, remaining)) {
                        int producedHeld = ledger.holdAvailable(candidate, remaining, 1, holds);
                        remaining -= producedHeld;
                        if (producedHeld > 0) {
                            steps.add("alt:" + candidate.canonical() + ":produced=" + producedHeld);
                            attempts.add(new AltAttempt(candidate, producedHeld, remaining == 0,
                                    remaining == 0 ? "produced" : "insufficient_production",
                                    remaining == 0 ? AlternativeOutcome.PLAN_PRODUCED
                                            : AlternativeOutcome.PLAN_PRODUCTION_INSUFFICIENT));
                        }
                    } else {
                        attempts.add(new AltAttempt(candidate, shortage, false, "production_failed",
                                AlternativeOutcome.PLAN_PRODUCTION_FAILED));
                    }
                    if (remaining > 0) {
                        ledger.restore(productionBase);
                        while (holds.size() > productionHoldMark) {
                            holds.remove(holds.size() - 1);
                        }
                        remaining = before;
                    }
                }
            }
            if (remaining > 0) {
                boolean quantumBlocked = quantum > 1;
                boolean typedQuantumBlocked = quantum > 1 && heldStockInSlot > 0;
                steps.add("sum:missing=" + remaining + ":quantum=" + quantum);
                slotEvidence.add(new SlotAllocationEvidence(slotOrdinal, slot.ingredientIndex(), required,
                        rawAvailable, false, typedQuantumBlocked, quantum,
                        attempts.subList(attemptMark, attempts.size())));
                return failure(holds, ledger, ordered.get(0), required, rawAvailable,
                        quantumBlocked, quantum, attempts, steps, slotEvidence);
            }
            slotEvidence.add(new SlotAllocationEvidence(slotOrdinal, slot.ingredientIndex(), required,
                    rawAvailable, true, false, quantum, attempts.subList(attemptMark, attempts.size())));
            slotOrdinal++;
        }
        return new Result(true, Collections.unmodifiableList(new ArrayList<>(holds)),
                ledger.consumedFrom(holds), null, 0, 0, false, quantum,
                Collections.unmodifiableList(attempts), Collections.unmodifiableList(steps),
                Collections.unmodifiableList(slotEvidence));
    }

    private static Result failure(List<AllocationLedger.Held> holds, AllocationLedger ledger,
            ResourceKey missing, int required, int available, boolean quantumBlocked, int quantum,
            List<AltAttempt> attempts, List<String> steps, List<SlotAllocationEvidence> slotEvidence) {
        return new Result(false, Collections.unmodifiableList(new ArrayList<>(holds)),
                ledger.consumedFrom(holds), missing, required, available, quantumBlocked, quantum,
                Collections.unmodifiableList(attempts), Collections.unmodifiableList(steps),
                Collections.unmodifiableList(slotEvidence));
    }
}
