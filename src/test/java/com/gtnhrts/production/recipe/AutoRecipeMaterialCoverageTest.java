package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.circuit;
import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static com.gtnhrts.production.recipe.IngredientSpec.consumedAny;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 对照 GTNH 2.9.x 实际 GT5U（5.09.54）与 Ender IO 配方结构（机器 ID、注册名、矿辞标签与初级原料白名单），
 * 核对有对应加工设备和原料时，规划能实际执行这些工艺。
 */
class AutoRecipeMaterialCoverageTest {
    private static ItemKey key(String reg, int meta, String... tags) {
        return new ItemKey(reg, meta, reg, Set.of(tags));
    }

    private static RecipeStep gt(String machineId, ItemKey output, int outCount, IngredientSpec... inputs) {
        return new RecipeStep("gt:" + machineId + ":" + output.canonicalKey(),
                RecipeStep.Kind.GT_MACHINE, machineId, 1, -1, 100,
                List.of(inputs), List.of(), false, output, outCount, List.of());
    }

    private static RecipeStep sagMill(ItemKey output, int outCount, IngredientSpec... inputs) {
        return new RecipeStep("enderio:sag_mill->" + output.canonicalKey(),
                RecipeStep.Kind.ENDER_IO, EnderIoMachine.SAG.id, 0, -1, 100,
                List.of(inputs), List.of(), false, output, outCount, List.of());
    }

    private static RecipeStep crafting(ItemKey output, int outCount, IngredientSpec... inputs) {
        return new RecipeStep("craft:" + output.canonicalKey(),
                RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                List.of(inputs), List.of(), false, output, outCount, List.of());
    }

    private static void assertPlannable(RecipeStep recipe) {
        var pos = new BlockPos3(1, 64, 0);
        var station = switch (recipe.kind) {
            case CRAFTING_3X3 -> WorldStation.craftingStation(pos, "Crafting table");
            case ENDER_IO -> new WorldStation(pos, StationType.ENDER_IO, recipe.machineId, "SAG Mill", 0, -1, -1);
            default -> WorldStation.gtMachine(pos, recipe.machineId, recipe.machineId, 2, 101, 1);
        };
        var stock = new LinkedHashMap<ItemKey, Integer>();
        for (var input : recipe.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit) continue;
            stock.merge(input.alternatives.get(input.alternatives.size() - 1), input.count, Integer::sum);
        }
        var plan = ProductionPlanner.plan(recipe.primaryOutput, recipe.primaryOutputCount, true, stock,
                List.of(station), item -> item.equals(recipe.primaryOutput) ? List.of(recipe) : List.of(), Map.of());
        assertTrue(plan.success, recipe.recipeId + " " + plan.summary);
        assertSame(recipe, plan.rootTree.recipe);
        assertEquals(stock, plan.baseResourcesUsed);
    }

    @Test
    void ironAndStainlessIngotMacerationWorksInGtMaceratorAndEnderIoSagMill() {
        ItemKey vanillaIronIngot = key("minecraft:iron_ingot", 0, "ingotIron", "ingotAnyIron");
        ItemKey plainVanillaIronIngot = key("minecraft:iron_ingot", 0);
        ItemKey gtIronDust = key("gregtech:gt.metaitem.01", 2032, "dustIron", "dustAnyIron");
        ItemKey stainlessIngot = key("gregtech:gt.metaitem.01", 11306, "ingotStainlessSteel");
        ItemKey stainlessDust = key("gregtech:gt.metaitem.01", 2306, "dustStainlessSteel");

        assertTrue(PrimaryFeedstockAllowlistPolicy.isAllowedMetalMaceratorOrArcFeedstock(
                "minecraft:iron_ingot", 0, "ingot", "ingotIron ingotAnyIron", "item.ingotIron", "Iron Ingot"));
        assertTrue(PrimaryFeedstockAllowlistPolicy.isAllowedMetalMaceratorOrArcFeedstock(
                "gregtech:gt.metaitem.01", 11306, "ingot", "ingotStainlessSteel", "gt.metaitem.01.11306", "Stainless Steel Ingot"));

        assertPlannable(gt("gt.recipe.macerator", gtIronDust, 1, consumed(vanillaIronIngot, 1)));
        assertPlannable(gt("gt.recipe.macerator", gtIronDust, 1, consumed(plainVanillaIronIngot, 1), circuit(1)));
        assertPlannable(sagMill(gtIronDust, 1, consumed(vanillaIronIngot, 1)));
        assertPlannable(gt("gt.recipe.macerator", stainlessDust, 1, consumed(stainlessIngot, 1)));
        assertPlannable(sagMill(stainlessDust, 1, consumed(stainlessIngot, 1)));
    }

    @Test
    void ironAndMetalBlockMacerationWorksAcrossVanillaAndGtUnifiedAlternatives() {
        ItemKey vanillaIronBlock = key("minecraft:iron_block", 0, "blockIron");
        ItemKey plainVanillaIronBlock = key("minecraft:iron_block", 0);
        ItemKey modIronBlock = key("chisel:iron_block", 1, "blockIron");
        ItemKey gtIronDust = key("gregtech:gt.metaitem.01", 2032, "dustIron", "dustAnyIron");

        assertTrue(PrimaryFeedstockAllowlistPolicy.isAllowedMetalMaceratorOrArcFeedstock(
                "minecraft:iron_block", 0, "block", "blockIron", "tile.blockIron", "Block of Iron"));

        assertPlannable(gt("gt.recipe.macerator", gtIronDust, 9, consumed(vanillaIronBlock, 1)));
        assertPlannable(gt("gt.recipe.macerator", gtIronDust, 9, consumed(plainVanillaIronBlock, 1)));
        assertPlannable(gt("gt.recipe.macerator", gtIronDust, 9, consumedAny(List.of(vanillaIronBlock, modIronBlock), 1, "Iron Block")));
        assertPlannable(sagMill(gtIronDust, 9, consumed(vanillaIronBlock, 1)));
    }

    @Test
    void woodPulpAndOtherCompressorRecipesRemainAvailable() {
        // GT5U CompressorRecipes: 8x dustWood (gt.metaitem.01:2809) -> 1x plateWood (gt.metaitem.01:17809)
        ItemKey gtWoodPulp = key("gregtech:gt.metaitem.01", 2809, "dustWood");
        ItemKey gtWoodPlate = key("gregtech:gt.metaitem.01", 17809, "plateWood");
        ItemKey vanillaPlank = key("minecraft:planks", 0, "plankWood");
        ItemKey ironDust = key("gregtech:gt.metaitem.01", 2032, "dustIron");
        ItemKey ironBlock = key("minecraft:iron_block", 0, "blockIron");
        ItemKey lapisDust = key("gregtech:gt.metaitem.01", 2526, "dustLapis");
        ItemKey lapisPlate = key("gregtech:gt.metaitem.01", 17526, "plateLapis");

        assertPlannable(gt("gt.recipe.compressor", gtWoodPlate, 1, consumed(gtWoodPulp, 8)));
        assertPlannable(gt("gt.recipe.compressor", vanillaPlank, 1, consumed(gtWoodPulp, 8), circuit(1)));
        assertPlannable(gt("gt.recipe.compressor", ironBlock, 1, consumed(ironDust, 9)));
        assertPlannable(gt("gt.recipe.compressor", lapisPlate, 1, consumed(lapisDust, 1)));
    }

    @Test
    void glassWoodAndMultiIngredientDustMixingRemainAvailable() {
        ItemKey glass = key("minecraft:glass", 0, "blockGlass", "blockGlassColorless", "glass");
        ItemKey redGlass = key("minecraft:stained_glass", 14, "blockGlass", "blockGlassRed");
        ItemKey glassDust = key("gregtech:gt.metaitem.01", 2890, "dustGlass");
        assertPlannable(gt("gt.recipe.macerator", glassDust, 1, consumed(glass, 1)));
        assertPlannable(gt("gt.recipe.macerator", glassDust, 1, consumed(redGlass, 1)));
        assertPlannable(sagMill(glassDust, 1, consumed(glass, 1)));

        ItemKey woodDust = key("gregtech:gt.metaitem.01", 2809, "dustWood");
        ItemKey oakLog = key("minecraft:log", 0, "logWood");
        ItemKey oakPlank = key("minecraft:planks", 0, "plankWood");
        ItemKey oakSlab = key("minecraft:wooden_slab", 0, "slabWood");
        ItemKey stick = key("minecraft:stick", 0, "stickWood");
        assertPlannable(gt("gt.recipe.macerator", woodDust, 6, consumed(oakLog, 1)));
        assertPlannable(gt("gt.recipe.macerator", woodDust, 2, consumed(oakPlank, 1)));
        assertPlannable(gt("gt.recipe.macerator", woodDust, 1, consumed(oakSlab, 1)));
        // 木棍已是加工件。既有的拆解过滤仍须生效，避免自动把成品磨回木浆。
        var reclaim = gt("gt.recipe.macerator", woodDust, 1, consumed(stick, 2));
        assertTrue(RecipeDirection.productionRecipes(List.of(reclaim)).isEmpty());

        ItemKey ironDust = key("gregtech:gt.metaitem.01", 2032, "dustIron");
        ItemKey nickelDust = key("gregtech:gt.metaitem.01", 2034, "dustNickel");
        ItemKey manganeseDust = key("gregtech:gt.metaitem.01", 2031, "dustManganese");
        ItemKey chromeDust = key("gregtech:gt.metaitem.01", 2030, "dustChrome");
        ItemKey stainlessDust = key("gregtech:gt.metaitem.01", 2306, "dustStainlessSteel");
        assertPlannable(gt("gt.recipe.mixer", stainlessDust, 9,
                consumed(ironDust, 6), consumed(nickelDust, 1), consumed(manganeseDust, 1), consumed(chromeDust, 1)));

        ItemKey copperDust = key("gregtech:gt.metaitem.01", 2035, "dustCopper");
        ItemKey tinDust = key("gregtech:gt.metaitem.01", 2057, "dustTin");
        ItemKey bronzeDust = key("gregtech:gt.metaitem.01", 2300, "dustBronze");
        assertPlannable(crafting(bronzeDust, 4,
                consumed(copperDust, 3), consumed(tinDust, 1)));
        assertPlannable(gt("gt.recipe.macerator", stainlessDust, 2,
                consumed(key("gregtech:gt.metaitem.01", 11306, "ingotStainlessSteel"), 1),
                consumed(ironDust, 1)));
    }

    @Test
    void oreCrushingChainsRemainAvailable() {
        ItemKey ironDust = key("gregtech:gt.metaitem.01", 2032, "dustIron");
        for (String tag : List.of("oreIron", "crushedIron", "crushedPurifiedIron", "rawOreIron")) {
            ItemKey feed = key("gregtech:gt.test_" + tag, 0, tag);
            assertPlannable(gt("gt.recipe.macerator", ironDust, 2, consumed(feed, 1)));
        }
    }
}
