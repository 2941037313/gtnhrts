package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import net.minecraft.item.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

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
            var models = GregTechModels.byMap.get(recipe.machineId);
            var model = models == null ? null : models.ceilingEntry(recipe.minTier);
            return model == null ? null : DeviceIcons.gtKey(-1, model.getValue());
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /** Lazy, once per client. Never scan the machine registry once per recipe or during each frame. */
    private static final class GregTechModels {
        static final Map<String, NavigableMap<Integer, Integer>> byMap = index();

        private static Map<String, NavigableMap<Integer, Integer>> index() {
            Map<String, NavigableMap<Integer, Integer>> models = new HashMap<>();
            var prototypes = gregtech.api.GregTechAPI.METATILEENTITIES;
            for (int id = 1; id < prototypes.length; id++) {
                if (!(prototypes[id] instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine machine))
                    continue;
                try {
                    var map = machine.getRecipeMap();
                    if (map == null || map.unlocalizedName == null) continue;
                    models.computeIfAbsent(map.unlocalizedName, ignored -> new TreeMap<>())
                            .putIfAbsent((int) machine.mTier, id);
                } catch (RuntimeException | LinkageError ignored) {
                    // Some add-on prototypes need a placed tile to select a recipe map.
                }
            }
            return models;
        }
    }
}
