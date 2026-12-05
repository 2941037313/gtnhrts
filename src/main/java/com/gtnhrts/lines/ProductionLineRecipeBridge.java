package com.gtnhrts.lines;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java recipe &amp; virtual station bridge converting {@link ProductionLine} entries
 * ({@link ProductionLine.Mode#BLACK_BOX} and {@link ProductionLine.Mode#PASSIVE}) into
 * standard {@link RecipeStep}s and {@link WorldStation}s for {@code ProductionPlanner}.
 *
 * <p>Note: {@link ProductionLine.Mode#SINGLE_MACHINE_PROXY} does NOT need custom recipes here —
 * its bound machine station remains discovered normally and automatically inherits 100% of its native
 * GT/vanilla recipes, while {@code ProductionJob} routes execution through {@code ProductionLineAction}
 * + {@link VirtualMachineShadow}.</p>
 */
public final class ProductionLineRecipeBridge {
    private ProductionLineRecipeBridge() {}

    /**
     * Pure-Java headless-testable policies for ProductionLine port routing, AE2 wireless output ports,
     * BLACK_BOX baseline withdrawal clamping, and partial-feed shadow batch accounting.
     */
    public static final class LineExecutionPolicy {
        private LineExecutionPolicy() {}

        /** True when {@code portPos} is the zero-walk {@link WorldStation#AE2_WIRELESS_POS} virtual port (never walk to y=-1000!). */
        public static boolean isWirelessAe2Port(BlockPos3 portPos) {
            return WorldStation.AE2_WIRELESS_POS.equals(portPos);
        }

        /**
         * Clamps output withdrawal quantity so {@link ProductionLine.Mode#BLACK_BOX} never withdraws below
         * pre-existing {@code baseline} stock across AE2, Storage Drawers, or Chests.
         */
        public static int computeClampableHarvest(ProductionLine.Mode mode, int remainingNeed, int liveCount, int baseline) {
            if (remainingNeed <= 0 || liveCount <= 0) return 0;
            int avail = (mode == ProductionLine.Mode.BLACK_BOX)
                    ? Math.max(0, liveCount - Math.max(0, baseline))
                    : liveCount;
            return Math.min(remainingNeed, avail);
        }

        /**
         * Computes how many complete recipe batches have had 100% of their required inputs fed into
         * {@code INPUT_PORT}(s) so far, preventing phantom {@link VirtualMachineShadow} batches when a port fills up.
         */
        public static int computeFullyFedBatches(int totalBatches,
                                                 Map<ItemKey, Integer> totalConsumedInputs,
                                                 Map<ItemKey, Integer> remainingItems,
                                                 Map<ItemKey, Integer> remainingFluids) {
            if (totalBatches <= 0) return 0;
            if (totalConsumedInputs == null || totalConsumedInputs.isEmpty()) return totalBatches;
            int minComplete = totalBatches;
            for (Map.Entry<ItemKey, Integer> e : totalConsumedInputs.entrySet()) {
                ItemKey key = e.getKey();
                int totalReq = e.getValue() != null ? e.getValue() : 0;
                if (key == null || totalReq <= 0) continue;
                int rem = lookupRemaining(key.isFluid() ? remainingFluids : remainingItems, key);
                int fed = Math.max(0, totalReq - Math.max(0, rem));
                int perBatch = Math.max(1, totalReq / totalBatches);
                int batchesForInput = Math.min(totalBatches, fed / perBatch);
                if (batchesForInput < minComplete) {
                    minComplete = batchesForInput;
                }
            }
            return Math.max(0, minComplete);
        }

        private static int lookupRemaining(Map<ItemKey, Integer> remMap, ItemKey key) {
            if (remMap == null || remMap.isEmpty() || key == null) return 0;
            Integer exact = remMap.get(key);
            if (exact != null) return Math.max(0, exact);
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> re : remMap.entrySet()) {
                if (re.getKey() != null && re.getValue() != null && re.getValue() > 0 && re.getKey().matches(key)) {
                    sum += re.getValue();
                }
            }
            return sum;
        }
    }

    /**
     * Extracts the underlying learned-cycle key ({@link ProductionLine.LineRecipe#recipeId} for BLACK_BOX,
     * or {@code "passive:" + pout.canonicalKey()} for PASSIVE) from a bridge {@code RecipeStep.recipeId}.
     */
    public static String extractLineRecipeId(String stepRecipeId) {
        return extractLineRecipeId(stepRecipeId, null);
    }

    public static String extractLineRecipeId(String stepRecipeId, String lineId) {
        if (stepRecipeId == null || stepRecipeId.isEmpty()) return "";
        if (stepRecipeId.startsWith("blackbox:")) {
            // Format: "blackbox:<lineId>:<lineRecipeId>:<primaryCanonicalKey>"
            int afterPrefix;
            if (lineId != null && !lineId.isEmpty() && stepRecipeId.startsWith("blackbox:" + lineId + ":")) {
                afterPrefix = ("blackbox:" + lineId + ":").length();
            } else {
                int firstColon = stepRecipeId.indexOf(':');
                int secondColon = stepRecipeId.indexOf(':', firstColon + 1);
                if (secondColon < 0) return stepRecipeId;
                afterPrefix = secondColon + 1;
            }
            int lastAt = stepRecipeId.lastIndexOf('@');
            int searchEnd = lastAt > afterPrefix ? lastAt : stepRecipeId.length();
            int lastColon = stepRecipeId.lastIndexOf(':', searchEnd - 1);
            if (lastColon < afterPrefix) {
                return stepRecipeId.substring(afterPrefix);
            }
            // <primaryCanonicalKey> is typically "<namespace>:<path>@<meta>" (1 internal colon);
            // if there is an earlier colon at >= afterPrefix, that earlier colon separates <lineRecipeId> from <namespace>.
            int prevColon = stepRecipeId.lastIndexOf(':', lastColon - 1);
            int cutAt = prevColon >= afterPrefix ? prevColon : lastColon;
            return stepRecipeId.substring(afterPrefix, cutAt);
        }
        if (stepRecipeId.startsWith("passive:")) {
            // Format from bridge: "passive:<lineId>:<pout.canonicalKey()>" -> unify to "passive:<pout.canonicalKey()>"
            if (lineId != null && !lineId.isEmpty() && stepRecipeId.startsWith("passive:" + lineId + ":")) {
                return "passive:" + stepRecipeId.substring(("passive:" + lineId + ":").length());
            }
            int firstColon = stepRecipeId.indexOf(':');
            int secondColon = stepRecipeId.indexOf(':', firstColon + 1);
            if (secondColon > firstColon) {
                int thirdColon = stepRecipeId.indexOf(':', secondColon + 1);
                if (thirdColon > secondColon) {
                    return "passive:" + stepRecipeId.substring(secondColon + 1);
                }
            }
            return stepRecipeId;
        }
        return stepRecipeId;
    }

    /** Builds virtual {@link WorldStation} entries for all enabled BLACK_BOX and PASSIVE production lines. */
    public static List<WorldStation> buildVirtualLineStations(List<ProductionLine> lines) {
        if (lines == null || lines.isEmpty()) return Collections.emptyList();
        List<WorldStation> out = new ArrayList<>();
        for (ProductionLine line : lines) {
            if (line == null || !line.enabled) continue;
            if (line.mode == ProductionLine.Mode.BLACK_BOX || line.mode == ProductionLine.Mode.PASSIVE) {
                if (!line.outputPorts.isEmpty()) {
                    out.add(WorldStation.productionLine(line));
                }
            }
        }
        return out;
    }

    /**
     * Finds all {@link RecipeStep}s produced by enabled {@link ProductionLine.Mode#BLACK_BOX}
     * and {@link ProductionLine.Mode#PASSIVE} lines matching {@code target}.
     */
    public static List<RecipeStep> findRecipesProducing(ItemKey target) {
        return findRecipesProducing(target, ProductionLineStore.get().getAllLines(), ProductionLineStore.get());
    }

    public static List<RecipeStep> findRecipesProducing(ItemKey target, List<ProductionLine> lines, ProductionLineStore store) {
        if (target == null || lines == null || lines.isEmpty()) return Collections.emptyList();
        List<RecipeStep> out = new ArrayList<>();
        for (ProductionLine line : lines) {
            if (line == null || !line.enabled || line.outputPorts.isEmpty()) continue;
            if (line.mode == ProductionLine.Mode.BLACK_BOX && !line.inputPorts.isEmpty()) {
                for (ProductionLine.LineRecipe r : line.blackBoxRecipes) {
                    if (r == null || r.outputs.isEmpty()) continue;
                    int matchIdx = -1;
                    for (int i = 0; i < r.outputs.size(); i++) {
                        RecipeStep.ItemAmount oa = r.outputs.get(i);
                        if (oa != null && oa.item != null && oa.count > 0 && oa.item.matches(target)) {
                            matchIdx = i;
                            break;
                        }
                    }
                    if (matchIdx < 0) continue;

                    RecipeStep.ItemAmount primary = r.outputs.get(matchIdx);
                    List<IngredientSpec> inputs = new ArrayList<>();
                    for (RecipeStep.ItemAmount ia : r.inputs) {
                        if (ia != null && ia.item != null && ia.count > 0) {
                            inputs.add(IngredientSpec.consumed(ia.item, ia.count));
                        }
                    }
                    List<RecipeStep.ItemAmount> extras = new ArrayList<>();
                    for (int i = 0; i < r.outputs.size(); i++) {
                        if (i == matchIdx) continue;
                        RecipeStep.ItemAmount ex = r.outputs.get(i);
                        if (ex != null && ex.item != null && ex.count > 0) {
                            extras.add(ex);
                        }
                    }
                    int estTicks = store != null
                            ? (int) Math.round(store.getLearnedCycleTicks(line.id, r.recipeId, 80.0D))
                            : 80;
                    out.add(new RecipeStep(
                            "blackbox:" + line.id + ":" + r.recipeId + ":" + primary.item.canonicalKey(),
                            RecipeStep.Kind.BLACKBOX_LINE,
                            line.virtualStationMachineId(),
                            0, -1, 0, false, false, 10000, -1, 0,
                            Math.max(20, estTicks),
                            inputs,
                            Collections.emptyList(),
                            false,
                            primary.item,
                            primary.count,
                            extras
                    ));
                }
            } else if (line.mode == ProductionLine.Mode.PASSIVE) {
                for (ItemKey pout : line.passiveOutputs) {
                    if (pout != null && pout.matches(target)) {
                        int perBatch = pout.isFluid() ? 1000 : 1;
                        int estTicks = store != null
                                ? (int) Math.round(store.getLearnedCycleTicks(line.id, "passive:" + pout.canonicalKey(), 60.0D))
                                : 60;
                        out.add(new RecipeStep(
                                "passive:" + line.id + ":" + pout.canonicalKey(),
                                RecipeStep.Kind.PASSIVE_LINE,
                                line.virtualStationMachineId(),
                                0, -1, 0, false, false, 10000, -1, 0,
                                Math.max(20, estTicks),
                                Collections.emptyList(),
                                Collections.emptyList(),
                                false,
                                pout,
                                perBatch,
                                Collections.emptyList()
                        ));
                    }
                }
            }
        }
        return out;
    }
}
