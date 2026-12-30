package com.gtnhrts;

import com.gtnhrts.building.projection.MultiblockStructureExtractor;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.ChestIndexAction;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.world.StationRegistry.Confidence;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ReachabilityMap;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 覆盖第 1 批 Bug（#1、#5、#7、#8、#11、#12、#13）的无头 JUnit 5 回归测试，
 * 不依赖任何 Minecraft 或 LWJGL 运行时环境。
 */
public class BugBatch1FixesTest {

    private static final class MapRecipeSource implements IRecipeSource {
        private final Map<String, List<RecipeStep>> byOutput = new LinkedHashMap<>();

        void add(RecipeStep step) {
            byOutput.computeIfAbsent(step.primaryOutput.canonicalKey(), k -> new ArrayList<>()).add(step);
        }

        @Override
        public List<RecipeStep> findRecipesProducing(ItemKey target) {
            List<RecipeStep> direct = byOutput.get(target.canonicalKey());
            if (direct != null) return direct;
            if (target.meta == ItemKey.WILDCARD_META) {
                List<RecipeStep> merged = new ArrayList<>();
                for (List<RecipeStep> list : byOutput.values()) {
                    for (RecipeStep s : list) {
                        if (s.primaryOutput.registryId.equals(target.registryId)) {
                            merged.add(s);
                        }
                    }
                }
                return merged;
            }
            return Collections.emptyList();
        }
    }

    @Test
    void reachabilityDoesNotPoisonConcreteVariantWithSiblingWildcard() {
        Map<String, Integer> depths = new HashMap<>();
        Map<String, Integer> wildcards = new HashMap<>();
        ItemKey birchLog = ItemKey.of("minecraft:log", 2, "Birch Wood");
        ItemKey oakLog = ItemKey.of("minecraft:log", 0, "Oak Wood");
        ItemKey anyLog = ItemKey.of("minecraft:log", ItemKey.WILDCARD_META, "Any Wood");
        depths.put(birchLog.canonicalKey(), 0);
        wildcards.put(anyLog.registryId, 0);

        ReachabilityMap map = new ReachabilityMap(depths, wildcards);
        assertEquals(0, map.getDepth(birchLog));
        assertEquals(0, map.getDepth(anyLog));
        assertEquals(-1, map.getDepth(oakLog), "Concrete Oak Log must NOT be poisoned as reachable via Any Log wildcard");

        ItemKey rodPattern = ItemKey.of("TConstruct:woodPattern", 2, "Tool Rod Pattern");
        ItemKey pickPattern = ItemKey.of("TConstruct:woodPattern", 1, "Pickaxe Head Pattern");
        ItemKey anyPattern = ItemKey.of("TConstruct:woodPattern", ItemKey.WILDCARD_META, "Pattern");
        Map<String, Integer> pDepths = new HashMap<>();
        Map<String, Integer> pWilds = new HashMap<>();
        pDepths.put(pickPattern.canonicalKey(), 1);
        pWilds.put(anyPattern.registryId, 1);
        ReachabilityMap pMap = new ReachabilityMap(pDepths, pWilds);
        assertEquals(1, pMap.getDepth(pickPattern));
        assertEquals(-1, pMap.getDepth(rodPattern), "Missing Tool Rod Pattern must NOT look reachable via sibling pattern");
    }

    @Test
    void plannerSplitsMixedWoodVariantsAndExpandsNonConsumedCatalystDiagnostics() {
        ItemKey oakLog = ItemKey.of("minecraft:log", 0, "Oak Wood");
        ItemKey birchLog = ItemKey.of("minecraft:log", 2, "Birch Wood");
        ItemKey oakPlank = ItemKey.of("minecraft:planks", 0, "Oak Planks");
        ItemKey birchPlank = ItemKey.of("minecraft:planks", 2, "Birch Planks");
        ItemKey anyPlank = ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META, "Any Planks");
        ItemKey stick = ItemKey.of("minecraft:stick", 0, "Stick");
        ItemKey woodenPick = ItemKey.of("minecraft:wooden_pickaxe", 0, "Wooden Pickaxe");

        MapRecipeSource src = new MapRecipeSource();
        src.add(new RecipeStep("craft:oak_plank", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(oakLog, 1)),
                null, false, oakPlank, 2, Collections.emptyList()));
        src.add(new RecipeStep("craft:birch_plank", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(birchLog, 1)),
                null, false, birchPlank, 2, Collections.emptyList()));
        src.add(new RecipeStep("craft:wooden_pick", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                Arrays.asList(
                        IngredientSpec.consumedAny(Arrays.asList(oakPlank, birchPlank), 3, "Planks"),
                        IngredientSpec.consumed(stick, 2)),
                null, true, woodenPick, 1, Collections.emptyList()));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(oakLog, 1);    // 产出 2 个橡木木板（单独不足以满足 3 个的需求！）
        stock.put(birchLog, 1);  // 产出 2 个白桦木板 -> 合计 4 个木板 >= 3，满足矿辞混用需求！
        stock.put(stick, 2);

        List<WorldStation> stations = Collections.singletonList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table"));

        ProductionPlan plan = ProductionPlanner.plan(
                woodenPick, 1, true, stock, stations, src, Collections.emptyMap(), null);
        assertTrue(plan.success, "Mixed Oak + Birch logs should satisfy 3 planks for Wooden Pickaxe: " + plan.summary);

        // 诊断树测试：缺失不消耗模具时，应继续向下展开模具合成链直至空白模具！
        ItemKey blankPattern = ItemKey.of("TConstruct:blankPattern", 0, "Blank Pattern");
        ItemKey rodPattern = ItemKey.of("TConstruct:woodPattern", 2, "Tool Rod Pattern");
        ItemKey toolRod = ItemKey.of("TConstruct:toolRod", 0, "Wooden Tool Rod");
        src.add(new RecipeStep("tic:stencil:rod", RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table",
                0, -1, 5,
                Collections.singletonList(IngredientSpec.consumed(blankPattern, 1)),
                null, false, rodPattern, 1, Collections.emptyList()));
        src.add(new RecipeStep("tic:part:rod", RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder",
                0, -1, 5,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(rodPattern), IngredientSpec.consumed(anyPlank, 1)),
                null, false, toolRod, 1, Collections.emptyList()));

        ProductionPlan failedPlan = ProductionPlanner.plan(
                toolRod, 1, true, Collections.emptyMap(), Collections.emptyList(), src, Collections.emptyMap(), null);
        RecipeTreeNode diag = failedPlan.rootTree;
        assertNotNull(diag);
        assertFalse(diag.children.isEmpty(), "Diagnostic tree must expand Tinkers Part Builder inputs");
        RecipeTreeNode patternNode = diag.children.get(0);
        assertEquals(rodPattern.canonicalKey(), patternNode.item.canonicalKey());
        assertFalse(patternNode.children.isEmpty(), "Non-consumed pattern catalyst must recursively expand to Blank Pattern");
        assertEquals(blankPattern.canonicalKey(), patternNode.children.get(0).item.canonicalKey());
    }

    @Test
    void fastFurnaceUsesEffectiveDurationForFuelAndCreditsRemainingBurn() {
        assertEquals(5, MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(5, 1, 0, 0, 0));
        assertEquals(0, MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(5, 1, 5, 0, 0));
        assertEquals(5, MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(3, 10, 5, 1, 20));
    }

    @Test
    void furnaceFuelLogicComputesAccurateGtnhNerfedBurnMath() {
        // 烧制 25 个石头共需 5000 tick。
        // GTNH 削弱后的橡木木板每个仅燃烧 75 tick -> ceil(5000 / 75) = 67 个（单次装填受限于上限 64，烧制中途再自动补料！）
        int needed = MachineProcessAction.FurnaceFuelLogic.computeNeededBurnTicks(25);
        assertEquals(5000, needed);

        int deficitEmpty = MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(25, 0, 0, 0);
        assertEquals(5000, deficitEmpty);

        int firstLoadPlanks = MachineProcessAction.FurnaceFuelLogic.computeFuelItemsToLoad(deficitEmpty, 75, 64, 64);
        assertEquals(64, firstLoadPlanks);

        // 假设熔炉已完成 25 个物品中的一多半（剩余 10 个 = 2000 tick），当前余火 35 tick，燃料槽为空：
        int midDeficit = MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(10, 35, 0, 0);
        assertEquals(1965, midDeficit);
        int coalNeed = MachineProcessAction.FurnaceFuelLogic.computeFuelItemsToLoad(midDeficit, 1600, 10, 64);
        assertEquals(2, coalNeed);

        // 若燃料槽内已有 4 个煤炭（可燃烧 6400 tick），则无需补充任何额外燃料：
        assertEquals(0, MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(25, 0, 4, 1600));
    }

    @Test
    void aShortageCanCheckNearbyUnknownStockWithoutVisitingEveryDistantChest() {
        var feet = new BlockPos3(8, 64, 7);
        var near = feet.offset(3, 0, 0);
        var far = feet.offset(24, 0, 0);
        assertTrue(ChestIndexAction.inspectUncertainSource(Confidence.UNKNOWN, feet, near));
        assertTrue(ChestIndexAction.inspectUncertainSource(Confidence.HISTORICAL, feet, near));
        assertFalse(ChestIndexAction.inspectUncertainSource(Confidence.CONFIRMED, feet, near));
        assertFalse(ChestIndexAction.inspectUncertainSource(Confidence.UNKNOWN, feet, far));
        assertTrue(ChestIndexAction.inspectUncertainSource(Confidence.CONFLICT, feet, far));
    }

    @Test
    void queueDispatchLogicAllowsEnqueueWhileRunningAndAutoAdvances() {
        assertEquals(TaskManager.QueueDispatchLogic.EnqueueDecision.START_IMMEDIATELY,
                TaskManager.QueueDispatchLogic.decideOnAdd(false));
        assertEquals(TaskManager.QueueDispatchLogic.EnqueueDecision.APPEND_TO_RUNNING_QUEUE,
                TaskManager.QueueDispatchLogic.decideOnAdd(true));

        assertTrue(TaskManager.QueueDispatchLogic.shouldAutoAdvanceAfterCompletion(true, 2));
        assertFalse(TaskManager.QueueDispatchLogic.shouldAutoAdvanceAfterCompletion(true, 0));
        assertFalse(TaskManager.QueueDispatchLogic.shouldAutoAdvanceAfterCompletion(false, 2));

        assertEquals(0, TaskManager.QueueDispatchLogic.nextIndexAfterRemoving(0, 1));
        assertEquals(-1, TaskManager.QueueDispatchLogic.nextIndexAfterRemoving(0, 0));

        assertTrue(TaskManager.QueueDispatchLogic.shouldPauseForShortage(false, false));
        assertFalse(TaskManager.QueueDispatchLogic.shouldPauseForShortage(true, false));
        assertFalse(TaskManager.QueueDispatchLogic.shouldPauseForShortage(false, true));
    }

    @Test
    void multiblockExtractorBuildsCokeOvenTemplateAndRotatesCleanly() {
        MultiblockStructureExtractor.MultiblockBlueprint bp =
                MultiblockStructureExtractor.BuiltInTemplates.forRegistryAndMeta("Railcraft:machine.alpha", 7);
        assertNotNull(bp, "Railcraft Coke Oven built-in template must exist");
        assertEquals(26, bp.blocks.size(), "3x3x3 hollow Coke Oven must have exact 26 bricks");
        assertEquals(3, bp.sizeX);
        assertEquals(3, bp.sizeY);
        assertEquals(3, bp.sizeZ);
        assertEquals(0, bp.minY);

        for (MultiblockStructureExtractor.BlockSpec sp : bp.blocks) {
            assertFalse(sp.dx == 0 && sp.dy == 1 && sp.dz == 0, "Center interior (0,1,0) must be hollow air");
        }

        // 连续 4 次顺时针旋转 90 度后，必须精确回到初始坐标与朝向
        int dx = 1, dy = 2, dz = -3;
        int curFacing = 2; // NORTH
        for (int i = 0; i < 4; i++) {
            int[] next = MultiblockStructureExtractor.PureMath.rotateOffset(dx, dy, dz, 1);
            dx = next[0];
            dy = next[1];
            dz = next[2];
            curFacing = MultiblockStructureExtractor.PureMath.rotateFacing(curFacing, 1);
        }
        assertArrayEquals(new int[]{1, 2, -3}, new int[]{dx, dy, dz});
        assertEquals(2, curFacing);

        // 从北向 NORTH(2) 顺时针旋转 90 度后变为东向 EAST(5)，坐标由 (0, 1, -1) 变为 (1, 1, 0)
        assertEquals(5, MultiblockStructureExtractor.PureMath.rotateFacing(2, 1));
        assertArrayEquals(new int[]{1, 1, 0},
                MultiblockStructureExtractor.PureMath.rotateOffset(0, 1, -1, 1));
    }
}
