package com.gtnhrts.external;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S7 外部合成树的 JSON 模型纯逻辑测试（不碰 Minecraft）：ItemRef / TreeNodeJson（路径、字段、截断）/
 * PlanJson（缺料、失败计划）/ 配方候选 JSON（all 与 feasible 阶段）。
 */
class RtsCraftTreeAdapterJsonTest {
    private static final ItemKey PLATE = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
    private static final ItemKey ORE = ItemKey.of("minecraft:iron_ore", 0, "Iron Ore");
    private static final ItemKey HAMMER = ItemKey.of("minecraft:stone", 0, "Stone");
    private static final BlockPos3 POS = new BlockPos3(3, 64, 7);

    private static WorldStation station() {
        return WorldStation.gtMachine(POS, "gt.recipe.macerator", "Macerator", 2, 500, -1);
    }

    private static RecipeStep step() {
        IngredientSpec in = new IngredientSpec(Collections.singletonList(ORE), 2, false, false, 0, "Iron Ore");
        return new RecipeStep("r:test", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator", 1, -1, 100,
                Collections.singletonList(in), Collections.emptyList(), false, PLATE, 1, Collections.emptyList());
    }

    @Test
    void itemRefCarriesCanonicalKeyRegistryMetaNameAndFluidFlag() {
        JsonObject ref = RtsCraftTreeAdapter.itemRef(PLATE);
        assertEquals(PLATE.canonicalKey(), ref.get("key").getAsString());
        assertEquals("minecraft:iron_ingot", ref.get("registryId").getAsString());
        assertEquals(0, ref.get("meta").getAsInt());
        assertEquals("Iron Ingot", ref.get("displayName").getAsString());
        assertFalse(ref.get("fluid").getAsBoolean());

        JsonObject fluid = RtsCraftTreeAdapter.itemRef(ItemKey.fluid("steam"));
        assertTrue(fluid.get("fluid").getAsBoolean(), "fluid ItemKeys must be flagged");
        assertEquals("fluid:steam", fluid.get("registryId").getAsString());
    }

    @Test
    void treeNodeJsonUsesStablePathsAndAllFields() {
        RecipeTreeNode leaf = new RecipeTreeNode(ORE, 8, 0, 0, null, null, 0, false, true,
                "missing ore", Collections.<RecipeTreeNode>emptyList());
        RecipeTreeNode root = new RecipeTreeNode(PLATE, 4, 0, 4, step(), station(), 2, false, false,
                "Macerator x2", Collections.singletonList(leaf));

        int[] counter = new int[1];
        JsonObject tree = RtsCraftTreeAdapter.treeNodeJson(root, "0", counter, 50);
        assertNotNull(tree);
        assertEquals("0", tree.get("path").getAsString());
        assertEquals(PLATE.canonicalKey(), tree.getAsJsonObject("item").get("key").getAsString());
        assertEquals(4, tree.get("required").getAsInt());
        assertEquals(4, tree.get("crafted").getAsInt());
        assertEquals(2, tree.get("batches").getAsInt());
        assertFalse(tree.get("missing").getAsBoolean());
        assertEquals("Macerator x2", tree.get("statusNote").getAsString());
        assertEquals("gt.recipe.macerator", tree.getAsJsonObject("station").get("machineId").getAsString());
        JsonObject recipe = tree.getAsJsonObject("recipe");
        assertEquals("gt.recipe.macerator", recipe.get("machineId").getAsString());
        assertEquals("GT_MACHINE", recipe.get("kind").getAsString());
        assertEquals(100, recipe.get("durationTicks").getAsInt());
        assertFalse(recipe.get("pin").getAsString().isEmpty(), "node recipe must expose a usable pin");
        assertEquals(-1, recipe.get("requiredCircuit").getAsInt(), "requiredCircuit is passed through as-is");

        JsonArray children = tree.getAsJsonArray("children");
        assertEquals(1, children.size());
        JsonObject c = children.get(0).getAsJsonObject();
        assertEquals("0/0", c.get("path").getAsString());
        assertEquals(ORE.canonicalKey(), c.getAsJsonObject("item").get("key").getAsString());
        assertTrue(c.get("missing").getAsBoolean());
        assertTrue(c.get("recipe").isJsonNull(), "missing leaf has no recipe");
        assertTrue(c.get("station").isJsonNull(), "missing leaf has no station");
        assertEquals(0, c.getAsJsonArray("children").size());
        assertEquals(2, counter[0]);
    }

    @Test
    void treeNodeJsonTruncatesAtMaxNodesWithoutHanging() {
        RecipeTreeNode leaf = new RecipeTreeNode(ORE, 8, 0, 0, null, null, 0, false, true,
                "missing", Collections.<RecipeTreeNode>emptyList());
        RecipeTreeNode mid = new RecipeTreeNode(PLATE, 8, 0, 8, step(), station(), 4, false, false,
                "Macerator x4", Collections.singletonList(leaf));
        RecipeTreeNode root = new RecipeTreeNode(PLATE, 8, 0, 8, step(), station(), 4, false, false,
                "Macerator x4", Collections.singletonList(mid));

        int[] counter = new int[1];
        JsonObject truncated = RtsCraftTreeAdapter.treeNodeJson(root, "0", counter, 2);
        assertNotNull(truncated);
        assertEquals(1, truncated.getAsJsonArray("children").size());
        JsonObject midJson = truncated.getAsJsonArray("children").get(0).getAsJsonObject();
        assertEquals(0, midJson.getAsJsonArray("children").size(), "third level must be cut at maxNodes=2");
        assertEquals(2, counter[0]);
    }

    @Test
    void failedPlanJsonHasMissingListAndDiagnosticTree() {
        RecipeTreeNode root = new RecipeTreeNode(PLATE, 4, 0, 0, null, null, 0, false, true,
                "no recipe", Collections.<RecipeTreeNode>emptyList());
        List<ProductionPlan.MissingRequirement> missing = Collections.singletonList(
                new ProductionPlan.MissingRequirement(ORE, 8, "no stock"));
        ProductionPlan plan = ProductionPlan.fail(PLATE, 4, Collections.<ItemKey, Integer>emptyMap(),
                missing, root, "Cannot make it");

        JsonObject pj = RtsCraftTreeAdapter.planJson(plan, "snapshot", true, 50);
        assertFalse(pj.get("success").getAsBoolean());
        assertEquals("snapshot", pj.get("source").getAsString());
        assertTrue(pj.get("fresh").getAsBoolean());
        assertEquals(PLATE.canonicalKey(), pj.getAsJsonObject("target").get("key").getAsString());
        assertEquals(4, pj.get("targetCount").getAsInt());
        assertEquals("Cannot make it", pj.get("summary").getAsString());
        assertEquals(0, pj.get("stageCount").getAsInt());
        assertFalse(pj.get("truncated").getAsBoolean());
        JsonArray miss = pj.getAsJsonArray("missing");
        assertEquals(1, miss.size());
        JsonObject m = miss.get(0).getAsJsonObject();
        assertEquals(ORE.canonicalKey(), m.getAsJsonObject("item").get("key").getAsString());
        assertEquals(8, m.get("missingCount").getAsInt());
        assertEquals("no stock", m.get("reason").getAsString());
        assertEquals("0", pj.getAsJsonObject("root").get("path").getAsString());
    }

    @Test
    void successfulPlanJsonReportsStageCountAndTruncationFlag() {
        RecipeTreeNode leaf = new RecipeTreeNode(ORE, 8, 8, 0, null, null, 0, false, false,
                "In Stock", Collections.<RecipeTreeNode>emptyList());
        RecipeTreeNode root = new RecipeTreeNode(PLATE, 4, 0, 4, step(), station(), 2, false, false,
                "Macerator x2", Collections.singletonList(leaf));
        ProductionPlan.PlannedStage st = new ProductionPlan.PlannedStage(0, step(), station(), 2, 4,
                Collections.singletonMap(ORE, 8), Collections.<ItemKey>emptyList());
        ProductionPlan plan = ProductionPlan.ok(PLATE, 4, Collections.singletonList(st),
                Collections.singletonMap(ORE, 8), Collections.<ItemKey, Integer>emptyMap(), root);

        JsonObject pj = RtsCraftTreeAdapter.planJson(plan, "snapshot", true, 1);
        assertTrue(pj.get("success").getAsBoolean());
        assertEquals(1, pj.get("stageCount").getAsInt());
        assertTrue(pj.get("truncated").getAsBoolean(), "maxNodes=1 truncates the child level");
        assertEquals(0, pj.getAsJsonObject("root").getAsJsonArray("children").size());
        assertEquals(0, pj.getAsJsonArray("missing").size());
    }

    @Test
    void stepChoiceJsonExposesPinMachineDetailInputsAndOutput() {
        RecipeStep s = step();
        JsonObject c = RtsCraftTreeAdapter.stepChoiceJson(s, "enc-pin", true);
        assertEquals("enc-pin", c.get("pin").getAsString());
        assertEquals("gt.recipe.macerator", c.get("machineId").getAsString());
        assertEquals("r:test", c.get("recipeId").getAsString());
        assertEquals("GT_MACHINE", c.get("kind").getAsString());
        assertEquals(100, c.get("durationTicks").getAsInt());
        assertTrue(c.get("matched").getAsBoolean());
        assertTrue(c.get("detail").getAsString().contains("tick"), "detail: " + c.get("detail").getAsString());
        assertEquals(1, c.get("batches").getAsInt());
        JsonObject out = c.getAsJsonObject("output");
        assertEquals(PLATE.canonicalKey(), out.getAsJsonObject("item").get("key").getAsString());
        assertEquals(1, out.get("count").getAsInt());
        JsonArray inputs = c.getAsJsonArray("inputs");
        assertEquals(1, inputs.size());
        JsonObject io = inputs.get(0).getAsJsonObject();
        assertEquals(ORE.canonicalKey(), io.getAsJsonObject("item").get("key").getAsString());
        assertEquals(2, io.get("count").getAsInt());
        assertFalse(io.get("tool").getAsBoolean());
    }

    @Test
    void stageChoiceJsonUsesAllocatedInputsToolsAndBatchCount() {
        ProductionPlan.PlannedStage st = new ProductionPlan.PlannedStage(0, step(), station(), 2, 4,
                Collections.singletonMap(ORE, 8), Collections.singletonList(HAMMER));
        JsonObject c = RtsCraftTreeAdapter.stageChoiceJson(st, "pin", false);
        assertEquals("pin", c.get("pin").getAsString());
        assertEquals(2, c.get("batches").getAsInt());
        assertEquals(4, c.get("outputCount").getAsInt());
        assertEquals("Macerator", c.get("stationName").getAsString());
        assertFalse(c.get("matched").getAsBoolean());
        JsonArray inputs = c.getAsJsonArray("inputs");
        assertEquals(2, inputs.size(), "one consumed input + one required tool");
        boolean sawTool = false;
        boolean sawOre = false;
        for (int i = 0; i < inputs.size(); i++) {
            JsonObject io = inputs.get(i).getAsJsonObject();
            if (io.get("tool").getAsBoolean()) {
                sawTool = true;
                assertEquals(HAMMER.canonicalKey(), io.getAsJsonObject("item").get("key").getAsString());
                assertEquals(1, io.get("count").getAsInt());
            } else {
                sawOre = true;
                assertEquals(ORE.canonicalKey(), io.getAsJsonObject("item").get("key").getAsString());
                assertEquals(8, io.get("count").getAsInt());
            }
        }
        assertTrue(sawTool && sawOre);
    }

    @Test
    void allInputsIncludingCircuitAreSerialized() {
        IngredientSpec circuit = new IngredientSpec(Collections.<ItemKey>emptyList(), 1, false, true, 24, "Circuit #24");
        IngredientSpec ore = new IngredientSpec(Arrays.asList(ORE, PLATE), 3, false, false, 0, "Ore");
        RecipeStep s = new RecipeStep("r:c", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator", 1, 24, 200,
                Arrays.asList(circuit, ore), Collections.emptyList(), false, PLATE, 1, Collections.emptyList());
        JsonObject c = RtsCraftTreeAdapter.stepChoiceJson(s, "p", false);
        JsonArray inputs = c.getAsJsonArray("inputs");
        assertEquals(2, inputs.size());
        assertEquals(24, inputs.get(0).getAsJsonObject().get("circuit").getAsInt());
        assertEquals(2, inputs.get(1).getAsJsonObject().get("alternatives").getAsInt());
        assertEquals(3, inputs.get(1).getAsJsonObject().get("count").getAsInt());
    }
}
