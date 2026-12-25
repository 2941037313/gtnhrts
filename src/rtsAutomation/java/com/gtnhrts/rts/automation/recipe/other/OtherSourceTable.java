package com.gtnhrts.rts.automation.recipe.other;

import java.util.*;

/** Frozen explicit source/API whitelist. No source may be discovered dynamically outside this table. */
public final class OtherSourceTable {
    public enum ApiMode { GT_DIRECT, COMPILE_ONLY, REFLECTION }
    public record Entry(String sourceId, String machineGroup, ApiMode apiMode,
            List<String> probeTargets, List<String> requiredTargets,
            List<String> limitations, String versionProbe) {
        public Entry {
            if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("sourceId required");
            if (machineGroup == null || machineGroup.isBlank()) throw new IllegalArgumentException("machineGroup required");
            if (apiMode == null) throw new IllegalArgumentException("apiMode required");
            probeTargets = copy(probeTargets, "probeTargets");
            requiredTargets = copy(requiredTargets, "requiredTargets");
            limitations = copy(limitations, "limitations");
            if (versionProbe == null || versionProbe.isBlank()) throw new IllegalArgumentException("versionProbe required");
        }
        private static List<String> copy(List<String> source, String name) {
            if (source == null) throw new IllegalArgumentException(name + " must not be null");
            List<String> copy = new ArrayList<>();
            for (String value : source) {
                if (value == null || value.isBlank()) throw new IllegalArgumentException("blank " + name);
                copy.add(value);
            }
            return List.copyOf(copy);
        }
    }
    private static final Map<String, Entry> FROZEN;
    private static final List<Entry> ORDERED;
    static {
        LinkedHashMap<String, Entry> map = new LinkedHashMap<>();
        put(map, "tinkers.smeltery", "tinkers.smeltery", ApiMode.REFLECTION,
                List.of("tconstruct.library.crafting.Smeltery",
                        "tconstruct.library.crafting.Smeltery#smelteryRecipes",
                        "tconstruct.library.crafting.Smeltery#alloyRecipes",
                        "tconstruct.library.crafting.Smeltery#castingRecipes"),
                List.of("tconstruct.library.crafting.Smeltery",
                        "tconstruct.library.crafting.Smeltery#smelteryRecipes",
                        "tconstruct.library.crafting.Smeltery#alloyRecipes",
                        "tconstruct.library.crafting.Smeltery#castingRecipes"),
                List.of("tinkers.tool_station", "tinkers.part_assembly", "tinkers.infitool_assembly"), "TConstruct");
        put(map, "railcraft.coke_oven", "railcraft.coke_oven", ApiMode.COMPILE_ONLY,
                List.of("mods.railcraft.common.util.crafting.RailcraftCraftingManager",
                        "mods.railcraft.common.util.crafting.RailcraftCraftingManager#cokeOven",
                        "mods.railcraft.common.carts.ICokeOvenRecipe#getInput",
                        "mods.railcraft.common.carts.ICokeOvenRecipe#getOutput",
                        "mods.railcraft.common.carts.ICokeOvenRecipe#getFluidOutput",
                        "mods.railcraft.common.carts.ICokeOvenRecipe#getCookTime"),
                List.of("mods.railcraft.common.util.crafting.RailcraftCraftingManager",
                        "mods.railcraft.common.util.crafting.RailcraftCraftingManager#cokeOven",
                        "mods.railcraft.common.carts.ICokeOvenRecipe#getInput",
                        "mods.railcraft.common.carts.ICokeOvenRecipe#getOutput",
                        "mods.railcraft.common.carts.ICokeOvenRecipe#getFluidOutput",
                        "mods.railcraft.common.carts.ICokeOvenRecipe#getCookTime"),
                List.of("railcraft.full_bucket_fill", "railcraft.canning"), "Railcraft");
        put(map, "gt.cokeoven", "gt.cokeoven", ApiMode.GT_DIRECT,
                List.of("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", "gregtech.api.util.GTRecipe"),
                List.of("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", "gregtech.api.util.GTRecipe"),
                List.of("gt.unregistered_special_map"), "GT5u");
        put(map, "gt.industrialcokeoven", "gt.industrialcokeoven", ApiMode.GT_DIRECT,
                List.of("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", "gregtech.api.util.GTRecipe"),
                List.of("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", "gregtech.api.util.GTRecipe"),
                List.of("gt.unregistered_special_map"), "GT5u");
        put(map, "nasa.workbench", "nasa.workbench", ApiMode.REFLECTION,
                List.of("micdoodle8.mods.galacticraft.core.util.RecipeUtil",
                        "micdoodle8.mods.galacticraft.core.util.RecipeUtil#nasaWorkbenchRecipes",
                        "micdoodle8.mods.galacticraft.core.recipe.NasaWorkbenchRecipe#getTier",
                        "micdoodle8.mods.galacticraft.core.recipe.NasaWorkbenchRecipe#getInput",
                        "micdoodle8.mods.galacticraft.core.recipe.NasaWorkbenchRecipe#getOutput"),
                List.of("micdoodle8.mods.galacticraft.core.util.RecipeUtil",
                        "micdoodle8.mods.galacticraft.core.util.RecipeUtil#nasaWorkbenchRecipes",
                        "micdoodle8.mods.galacticraft.core.recipe.NasaWorkbenchRecipe#getTier",
                        "micdoodle8.mods.galacticraft.core.recipe.NasaWorkbenchRecipe#getInput",
                        "micdoodle8.mods.galacticraft.core.recipe.NasaWorkbenchRecipe#getOutput"),
                List.of("nasa.tier2_plus"), "Galacticraft");
        put(map, "chisel", "gt.industrialchisel", ApiMode.GT_DIRECT,
                List.of("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", "gregtech.api.util.GTRecipe"),
                List.of("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", "gregtech.api.util.GTRecipe"),
                List.of("chisel.hand", "chisel.tool_durability"), "GT5u/Chisel");
        put(map, "cauldron", "cauldron", ApiMode.GT_DIRECT,
                List.of("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", "gregtech.api.util.GTRecipe"),
                List.of("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", "gregtech.api.util.GTRecipe"),
                List.of("cauldron.water_mix"), "GT5u");
        put(map, "water.fill", "water.source", ApiMode.REFLECTION,
                List.of("net.minecraftforge.fluids.FluidContainerRegistry",
                        "net.minecraftforge.fluids.FluidContainerRegistry#fluidContainers",
                        "net.minecraftforge.fluids.FluidContainerRegistry#getContainerForFilledItem",
                        "net.minecraftforge.fluids.FluidContainerRegistry#getFluidForFilledItem",
                        "net.minecraftforge.fluids.FluidContainerRegistry#getFilledContainer"),
                List.of("net.minecraftforge.fluids.FluidContainerRegistry",
                        "net.minecraftforge.fluids.FluidContainerRegistry#fluidContainers",
                        "net.minecraftforge.fluids.FluidContainerRegistry#getContainerForFilledItem"),
                List.of("water.infinite_source", "water.non_water_container"), "Forge/GT");
        FROZEN = Collections.unmodifiableMap(map);
        ORDERED = List.copyOf(map.values());
    }
    private static void put(Map<String, Entry> map, String sourceId, String group, ApiMode mode,
            List<String> probes, List<String> required, List<String> limitations, String version) {
        map.put(sourceId, new Entry(sourceId, group, mode, probes, required, limitations, version));
    }
    private static final class Holder { static final Map<String, Entry> FROZEN_MAP = FROZEN; }
    private OtherSourceTable() { }
    public static Optional<Entry> find(String sourceId) {
        return sourceId == null ? Optional.empty() : Optional.ofNullable(FROZEN.get(sourceId));
    }
    public static Map<String, Entry> frozen() { return FROZEN; }
    public static List<Entry> all() { return ORDERED; }
    public static List<String> sourceIds() { return ORDERED.stream().map(Entry::sourceId).toList(); }
}
