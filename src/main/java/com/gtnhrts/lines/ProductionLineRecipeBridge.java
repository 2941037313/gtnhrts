package com.gtnhrts.lines;

import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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

    /** Extracts the underlying {@link ProductionLine.LineRecipe#recipeId} from a bridge {@code RecipeStep.recipeId}. */
    public static String extractLineRecipeId(String stepRecipeId) {
        if (stepRecipeId == null || stepRecipeId.isEmpty()) return "";
        if (stepRecipeId.startsWith("blackbox:")) {
            // Format: "blackbox:<lineId>:<lineRecipeId>:<primaryCanonicalKey>"
            int firstColon = stepRecipeId.indexOf(':');
            int secondColon = stepRecipeId.indexOf(':', firstColon + 1);
            int thirdColon = secondColon >= 0 ? stepRecipeId.indexOf(':', secondColon + 1) : -1;
            if (secondColon >= 0 && thirdColon > secondColon) {
                return stepRecipeId.substring(secondColon + 1, thirdColon);
            }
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
