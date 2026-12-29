package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.MissingMachineCraft;
import com.gtnhrts.production.recipe.MissingMachineCraft.Model;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Display-only station art. A representative machine never becomes an available station. */
final class RecipeStations {
    private RecipeStations() {}

    static ItemStack icon(RecipeStep recipe, WorldStation station) {
        if (recipe == null) return null;
        if (station != null) {
            try {
                var stack = DeviceIcons.icon(station);
                if (stack != null && stack.getItem() != null) return stack;
            } catch (RuntimeException | LinkageError ignored) {
                // A stale preview can outlive the loaded chunk or a connected terminal.
            }
        }
        ItemKey key = switch (recipe.kind) {
            case CRAFTING_3X3 -> ItemKey.of("minecraft:crafting_table");
            case SMELTING -> ItemKey.of("minecraft:furnace");
            case CAULDRON_WASH -> ItemKey.of("minecraft:cauldron");
            case WATER_FILL -> ItemKey.of("minecraft:water_bucket");
            case NASA_T1_WORKBENCH -> ItemKey.of("GalacticraftCore:tile.rocketWorkbench");
            case ENDER_IO -> recipe.enderIo() == null ? null : ItemKey.of(recipe.enderIo().machine().block);
            case GT_MACHINE -> model(recipe, station);
            default -> null;
        };
        return ItemKeyAdapter.toStack(key);
    }

    private static ItemKey model(RecipeStep recipe, WorldStation station) {
        if (station != null && station.metaTileId > 0) return DeviceIcons.gtKey(-1, station.metaTileId);
        try {
            if (!GtMachineInspector.isGregTechLoaded()) return null;
            return MissingMachineCraft.resolve(recipe, models(recipe), key -> true);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static List<Model> models(RecipeStep step) {
        return step.kind == RecipeStep.Kind.GT_MACHINE && GtMachineInspector.isGregTechLoaded()
                ? GregTechModels.byMap.getOrDefault(step.machineId, List.of()) : List.of();
    }

    private record Requirement(RecipeStep.Kind kind, String map, int tier, boolean circuit, boolean cleanroom,
                               StageMetrics.MachineSlots slots, int outputSlot) {}
    private static final Map<Requirement, Optional<ItemKey>> targets = new HashMap<>();
    private static final Map<ProductionPlan, Optional<ItemKey>> firstByPlan = new WeakHashMap<>();
    private static long revision = -1;

    private static void syncIndex(InGameRecipeSource source) {
        long next = source.getIndexRevision();
        if (revision == next) return;
        targets.clear();
        firstByPlan.clear();
        revision = next;
    }

    static ItemKey craft(RecipeStep step) {
        if (step == null) return null;
        try {
            var source = InGameRecipeSource.get();
            if (!source.isIndexed()) return null;
            syncIndex(source);
            var key = new Requirement(step.kind, step.machineId, step.minTier, step.requiredCircuit >= 0,
                    step.requiresCleanroom, StageMetrics.machineSlots(step), step.primaryOutputSlotIndex);
            return targets.computeIfAbsent(key, ignored -> Optional.ofNullable(
                    MissingMachineCraft.resolve(step, models(step), item -> {
                        var stack = ItemKeyAdapter.toStack(item);
                        return stack != null && stack.getItem() != null && !source.enabledProductionRecipes(item).isEmpty();
                    }))).orElse(null);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static String hint(ItemKey item) {
        return zhEn("查看如何制作 ", "See how to craft ") + RecipeLabels.name(item);
    }

    static ItemKey missing(ProductionPlan plan) {
        if (plan == null || plan.success || plan.routeStationShortfalls.isBlank()) return null;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) return null;
        syncIndex(source);
        return firstByPlan.computeIfAbsent(plan, p -> Optional.ofNullable(first(p.rootTree))).orElse(null);
    }

    private static ItemKey first(RecipeTreeNode node) {
        if (node == null) return null;
        var item = node.isStationMissing() ? craft(node.recipe) : null;
        if (item != null) return item;
        for (var child : node.children) {
            var found = first(child);
            if (found != null) return found;
        }
        return null;
    }

    /** Lazy, once per client. Never scan the machine registry once per recipe or during each frame. */
    private static final class GregTechModels {
        static final Map<String, List<Model>> byMap = index();

        private static Map<String, List<Model>> index() {
            Map<String, List<Model>> models = new HashMap<>();
            var prototypes = gregtech.api.GregTechAPI.METATILEENTITIES;
            for (int id = 1; id < prototypes.length; id++) {
                try {
                    var proto = prototypes[id];
                    if (proto == null) continue;
                    Model model;
                    if (proto instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine machine) {
                        var map = machine.getRecipeMap();
                        if (map == null) continue;
                        boolean steam = machine instanceof gregtech.api.metatileentity.implementations.MTEBasicMachineBronze;
                        int outputs = machine.mOutputItems == null ? 1 : Math.max(1, machine.mOutputItems.length);
                        model = new Model(map.unlocalizedName, DeviceIcons.gtKey(-1, id),
                                steam ? 1 : Math.max(1, machine.mTier), steam, false, machine.allowSelectCircuit(),
                                Math.max(1, machine.mInputSlotCount), outputs);
                    } else if (proto instanceof gregtech.api.metatileentity.implementations.MTEMultiBlockBase multi) {
                        var map = multi.getRecipeMap();
                        if (map == null) continue;
                        boolean blast = multi instanceof gregtech.common.tileentities.machines.multi.MTEElectricBlastFurnace;
                        boolean steam = multi.getClass().getSimpleName().contains("Steam");
                        model = new Model(map.unlocalizedName, DeviceIcons.gtKey(-1, id),
                                blast ? 0 : 1, steam, true, true);
                    } else continue;
                    models.computeIfAbsent(model.map(), ignored -> new ArrayList<>()).add(model);
                } catch (RuntimeException | LinkageError ignored) {
                    // Some add-on prototypes need a placed tile to select a recipe map.
                }
            }
            return models;
        }
    }
}
