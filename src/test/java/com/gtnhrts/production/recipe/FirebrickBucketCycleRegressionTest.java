package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 回归测试：耐火砖 -> 桶装混凝土 -> 水桶多跳容器返还循环与铁/陶可选桶材质守恒（v0.1.21.1 Bug ③）。
 */
class FirebrickBucketCycleRegressionTest {
    private record BucketSet(ItemKey empty, ItemKey water, ItemKey cement, String name) {}

    private static ItemKey key(String id) {
        return ItemKey.of(id, 0, id);
    }

    private static final BucketSet IRON = new BucketSet(
            key("minecraft:bucket"),
            key("minecraft:water_bucket"),
            key("dreamcraft:dreamcraft_Concrete_bucket"),
            "iron");
    private static final BucketSet CLAY = new BucketSet(
            key("IguanaTweaksTConstruct:clayBucketFired"),
            key("IguanaTweaksTConstruct:clayBucketWater"),
            key("dreamcraft:clayBucketConcrete"),
            "clay");
    private static final BucketSet CLAY_ALT = new BucketSet(
            CLAY.empty,
            CLAY.water,
            key("IguanaTweaksTConstruct:clayBucketConcrete"),
            "clay_alt");

    private static final ItemKey FIREBRICKS = ItemKey.of("gregtech:gt.blockcasings4", 15, "Firebricks");
    private static final ItemKey BRICK = key("qa:brick");
    private static final ItemKey CALCITE = key("qa:calcite");
    private static final ItemKey STONE = key("qa:stone");
    private static final ItemKey CLAY_DUST = key("qa:clay");
    private static final ItemKey SAND = key("qa:sand");
    private static final ItemKey GYPSUM = key("qa:gypsum");
    private static final ItemKey IRON_PLATES = key("qa:ironplates");

    private static final List<WorldStation> MACHINES = List.of(
            WorldStation.waterSource(new BlockPos3(2, 74, 0)),
            WorldStation.craftingStation(new BlockPos3(0, 74, 0), "Craft"));

    private static RecipeStep step(String id, ItemKey out, List<IngredientSpec> in, ItemKey leftover) {
        boolean fill = id.startsWith("water_fill:");
        return new RecipeStep(
                id,
                fill ? RecipeStep.Kind.WATER_FILL : RecipeStep.Kind.CRAFTING_3X3,
                fill ? "gtnhrts:water_source" : "vanilla:crafting_table",
                0, -1, 1, in, List.of(), false, out, 1,
                leftover == null ? List.of() : List.of(new RecipeStep.ItemAmount(leftover, 1)));
    }

    @Test
    void fixedMaterialConcreteFirebrickChainsConserveBucketsAndReportAccurateShortages() {
        for (BucketSet waterSet : List.of(IRON, CLAY)) {
            for (BucketSet cementSet : List.of(IRON, CLAY, CLAY_ALT)) {
                boolean sameMaterial = waterSet.empty.equals(cementSet.empty);
                for (boolean strict : new boolean[]{false, true}) {
                    for (boolean returns : new boolean[]{true, false}) {
                        for (int n : new int[]{1, 2, 8, 36}) {
                            verifyFixedChain(waterSet, cementSet, sameMaterial, strict, returns, n, "normal");
                            verifyFixedChain(waterSet, cementSet, sameMaterial, strict, returns, n, "short");
                            verifyFixedChain(waterSet, cementSet, sameMaterial, strict, returns, n, "oneConcrete");
                            verifyFixedChain(waterSet, cementSet, sameMaterial, strict, returns, n, "oneWater");
                            verifyFixedChain(waterSet, cementSet, sameMaterial, strict, returns, n, "missingPowder");
                            verifyFixedChain(waterSet, cementSet, sameMaterial, strict, returns, n, "allConcrete");
                        }
                    }
                }
            }
        }
    }

    private void verifyFixedChain(BucketSet waterSet, BucketSet cementSet, boolean sameMaterial,
                                  boolean strict, boolean returns, int n, String mode) {
        List<RecipeStep> recipes = new ArrayList<>();
        recipes.add(step("water_fill:" + waterSet.name, waterSet.water, List.of(consumed(waterSet.empty, 1)), null));
        recipes.add(step("make_cement_" + cementSet.name + "_" + waterSet.name, cementSet.cement, List.of(
                consumed(CALCITE, 2), consumed(cementSet.empty, 1), consumed(STONE, 1),
                consumed(waterSet.water, 1), consumed(SAND, 1), consumed(CLAY_DUST, 1)),
                returns ? waterSet.empty : null));
        recipes.add(step("make_bricks_" + cementSet.name, FIREBRICKS, List.of(
                consumed(BRICK, 6), consumed(GYPSUM, 2), consumed(cementSet.cement, 1)),
                returns ? cementSet.empty : null));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(BRICK, n * 6);
        stock.put(CALCITE, "missingPowder".equals(mode) ? Math.max(0, n * 2 - 1) : n * 2);
        stock.put(STONE, n);
        stock.put(CLAY_DUST, n);
        stock.put(SAND, n);
        stock.put(GYPSUM, n * 2);

        switch (mode) {
            case "normal":
            case "missingPowder":
                if (sameMaterial) {
                    stock.put(cementSet.empty, 2);
                } else {
                    stock.put(cementSet.empty, 1);
                    stock.put(waterSet.empty, 1);
                }
                break;
            case "short":
                stock.put(cementSet.empty, 1);
                break;
            case "oneConcrete":
                stock.put(cementSet.cement, 1);
                if (sameMaterial) stock.put(cementSet.empty, 1);
                else stock.put(waterSet.empty, 1);
                break;
            case "oneWater":
                stock.put(waterSet.water, 1);
                stock.put(cementSet.empty, 1);
                break;
            case "allConcrete":
                stock.put(cementSet.cement, n);
                break;
            default:
                throw new IllegalArgumentException(mode);
        }

        Map<String, String> pins = new HashMap<>();
        if (strict) {
            pins.put(ProductionQueue.MANUAL_TREE_KEY, "1");
            for (RecipeStep r : recipes) {
                pins.put(r.primaryOutput.canonicalKey(), PinnedRecipeSpec.encode(r));
            }
        }

        String label = waterSet.name + "->" + cementSet.name + " n=" + n + " strict=" + strict + " ret=" + returns + " " + mode;
        ProductionPlan plan = ProductionPlanner.plan(FIREBRICKS, n, true, stock, MACHINES,
                k -> recipes.stream().filter(r -> r.primaryOutput.equals(k)).toList(), pins);

        boolean expectedSuccess;
        if ("allConcrete".equals(mode)) {
            expectedSuccess = true;
        } else if ("missingPowder".equals(mode) || "short".equals(mode)) {
            expectedSuccess = false;
        } else if (!returns) {
            expectedSuccess = n == 1 || ("oneConcrete".equals(mode) && n == 2 && !sameMaterial);
            // Without returns:
            // normal: 1 concrete needs 1 cement.empty + 1 water.empty (2 buckets total) -> only n=1 succeeds.
            // oneConcrete: 1 stocked concrete + 1 empty/water -> only n=1 succeeds (making 2nd needs 2 buckets).
            // oneWater: 1 stocked water + 1 empty -> only n=1 succeeds.
            expectedSuccess = n == 1;
        } else {
            expectedSuccess = true;
        }

        assertEquals(expectedSuccess, plan.success, "success mismatch for " + label + " missing=" + plan.missing);
        if (plan.success) {
            replayAndVerifyConservation(plan, stock, n, returns, 0, label);
        } else if (returns && "short".equals(mode)) {
            int lackingBuckets = plan.missing.stream()
                    .filter(m -> m.item != null && (IRON.empty.equals(m.item) || CLAY.empty.equals(m.item)))
                    .mapToInt(m -> m.missingCount)
                    .sum();
            assertEquals(1, lackingBuckets, "short mode with 1 bucket must report missing 1 bucket, not n: " + label + " missing=" + plan.missing);
        } else if (returns && "missingPowder".equals(mode)) {
            int lackingBuckets = plan.missing.stream()
                    .filter(m -> m.item != null && (IRON.empty.equals(m.item) || CLAY.empty.equals(m.item)))
                    .mapToInt(m -> m.missingCount)
                    .sum();
            assertEquals(0, lackingBuckets, "missing powder must not fabricate bucket shortage: " + label + " missing=" + plan.missing);
        }
    }

    @Test
    void alternativeIronAndClayBucketsFollowActualConsumedMaterialWithoutExtraCrafting() {
        for (boolean strict : new boolean[]{false, true}) {
            for (int n : new int[]{2, 8, 36}) {
                for (int[] pair : List.of(
                        new int[]{2, 0}, new int[]{1, 1}, new int[]{0, 2},
                        new int[]{1, 0}, new int[]{0, 1}, new int[]{0, 0},
                        new int[]{4, 0}, new int[]{0, 4})) {
                    verifyAltChain(n, pair[0], pair[1], 0, 0, 0, 0, strict, 0, false);
                }
                for (int i = 0; i < 2; i++) {
                    for (int k = 0; k < 2; k++) {
                        verifyAltChain(n, i, 1 - i, k, 1 - k, 0, 0, strict, 0, false);
                        verifyAltChain(n, i, 1 - i, 0, 0, k, 1 - k, strict, 0, false);
                    }
                }
                verifyAltChain(n, 2, 0, 0, 0, 0, 0, strict, 1, false);
                verifyAltChain(n, 0, 2, 0, 0, 0, 0, strict, 1, false);
                verifyAltChain(n, 2, 0, 0, 0, 0, 0, strict, 0, true);
                verifyAltChain(n, 0, 2, 0, 0, 0, 0, strict, 0, true);
                verifyAltChain(n, 1, 0, 0, 0, 0, 0, strict, 0, true);
                verifyAltChain(n, 0, 0, 0, 0, 0, 0, strict, 0, true);
            }
        }
    }

    private void verifyAltChain(int n, int ii, int cc, int iw, int cw, int ic, int cm,
                                boolean strict, int missingPowder, boolean canCraft) {
        List<RecipeStep> recipes = new ArrayList<>();
        if (canCraft) {
            recipes.add(step("make_bucket", IRON.empty, List.of(consumed(IRON_PLATES, 3)), null));
        }
        for (BucketSet b : List.of(IRON, CLAY)) {
            recipes.add(step("water_fill:" + b.name, b.water, List.of(consumed(b.empty, 1)), null));
        }
        for (BucketSet b : List.of(IRON, CLAY)) {
            recipes.add(step("make_cement_" + b.name, b.cement, List.of(
                    consumed(CALCITE, 2), consumed(b.empty, 1), consumed(STONE, 1),
                    IngredientSpec.consumedAny(List.of(IRON.water, CLAY.water), 1, "water container"),
                    consumed(SAND, 1), consumed(CLAY_DUST, 1)),
                    IRON.empty));
        }
        recipes.add(step("make_bricks", FIREBRICKS, List.of(
                consumed(BRICK, 6), consumed(GYPSUM, 2),
                IngredientSpec.consumedAny(List.of(IRON.cement, CLAY.cement), 1, "concrete bucket")),
                IRON.empty));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(BRICK, n * 6);
        stock.put(CALCITE, n * 2 - missingPowder);
        stock.put(STONE, n);
        stock.put(CLAY_DUST, n);
        stock.put(SAND, n);
        stock.put(GYPSUM, n * 2);
        int physical = ii + cc + iw + cw + ic + cm;
        Map<ItemKey, Integer> extras = new LinkedHashMap<>();
        extras.put(IRON.empty, ii);
        extras.put(CLAY.empty, cc);
        extras.put(IRON.water, iw);
        extras.put(CLAY.water, cw);
        extras.put(IRON.cement, ic);
        extras.put(CLAY.cement, cm);
        extras.put(IRON_PLATES, canCraft ? Math.max(6, 3 * n) : 0);
        for (Map.Entry<ItemKey, Integer> e : extras.entrySet()) {
            if (e.getValue() > 0) stock.put(e.getKey(), e.getValue());
        }

        Map<String, String> pins = new HashMap<>();
        if (strict) {
            pins.put(ProductionQueue.MANUAL_TREE_KEY, "1");
            for (RecipeStep r : recipes) {
                pins.put(r.primaryOutput.canonicalKey(), PinnedRecipeSpec.encode(r));
            }
        }

        String label = "alt n=" + n + " empty=" + ii + "," + cc + " water=" + iw + "," + cw
                + " cement=" + ic + "," + cm + " strict=" + strict + " powder=" + missingPowder + " make=" + canCraft;
        ProductionPlan plan = ProductionPlanner.plan(FIREBRICKS, n, true, stock, MACHINES,
                k -> recipes.stream().filter(r -> r.primaryOutput.equals(k)).toList(), pins);

        boolean expected = ic + cm >= n
                || (((physical >= 2 && (ii + cc + ic + cm) > 0) || canCraft) && missingPowder <= 2 * (ic + cm));
        int need = ic + cm >= n ? 0 : Math.max(Math.max(0, 2 - physical), (ii + cc + ic + cm) == 0 ? 1 : 0);
        assertEquals(expected, plan.success, "success mismatch for " + label + " missing=" + plan.missing);
        if (!plan.success) {
            if (!canCraft) {
                int lacked = plan.missing.stream()
                        .filter(m -> m.item != null && (IRON.empty.equals(m.item) || CLAY.empty.equals(m.item)))
                        .mapToInt(m -> m.missingCount)
                        .sum();
                assertEquals(need, lacked,
                        "wrong bucket shortage for " + label + " missing=" + plan.missing);
            }
            return;
        }
        replayAndVerifyConservation(plan, stock, n, true, need, label);
    }

    @Test
    void mixedIronAndClayZeroToThreeBucketMatrixNeverWastesIronPlatesOrHidesWaterOnlyShortage() {
        for (boolean strict : new boolean[]{false, true}) {
            for (int n : new int[]{1, 2, 5, 8}) {
                for (int ii = 0; ii <= 3; ii++) {
                    for (int cc = 0; cc + ii <= 3; cc++) {
                        for (int iw = 0; iw + cc + ii <= 3; iw++) {
                            for (int cw = 0; cw + iw + cc + ii <= 3; cw++) {
                                for (int ic = 0; ic + cw + iw + cc + ii <= 3; ic++) {
                                    for (int cm = 0; cm + ic + cw + iw + cc + ii <= 3; cm++) {
                                        verifyAltChain(n, ii, cc, iw, cw, ic, cm, strict, 0, false);
                                        verifyAltChain(n, ii, cc, iw, cw, ic, cm, strict, 0, true);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private void replayAndVerifyConservation(ProductionPlan plan, Map<ItemKey, Integer> stock, int n,
                                             boolean returns, int maxCraftedBuckets, String label) {
        Map<ItemKey, Integer> inv = new LinkedHashMap<>(stock);
        Set<ItemKey> allBuckets = Set.of(IRON.empty, CLAY.empty, IRON.water, CLAY.water, IRON.cement, CLAY.cement, CLAY_ALT.cement);
        int initialBuckets = inv.entrySet().stream()
                .filter(e -> allBuckets.contains(e.getKey()))
                .mapToInt(Map.Entry::getValue)
                .sum();
        int craftedBuckets = 0;

        for (ProductionPlan.PlannedStage st : plan.stages) {
            for (Map.Entry<ItemKey, Integer> in : st.consumedInputs.entrySet()) {
                int after = inv.merge(in.getKey(), -in.getValue(), Integer::sum);
                assertTrue(after >= 0, "overdraft at stage " + st.stageIndex + " item=" + in.getKey() + " for " + label);
            }
            inv.merge(st.recipe.primaryOutput, st.expectedOutputCount, Integer::sum);
            if (IRON.empty.equals(st.recipe.primaryOutput) || CLAY.empty.equals(st.recipe.primaryOutput)) {
                craftedBuckets += st.expectedOutputCount;
            }
            if (returns) {
                // 验证 actualExtraOutputs() 与真实 Minecraft 材质返还完全一致
                Map<ItemKey, Integer> expectedReturns = new LinkedHashMap<>();
                if (st.recipe.kind != RecipeStep.Kind.WATER_FILL && !st.recipe.extraOutputs.isEmpty()) {
                    int ironRet = st.consumedInputs.getOrDefault(IRON.water, 0)
                            + st.consumedInputs.getOrDefault(IRON.cement, 0);
                    int clayRet = st.consumedInputs.getOrDefault(CLAY.water, 0)
                            + st.consumedInputs.getOrDefault(CLAY.cement, 0)
                            + st.consumedInputs.getOrDefault(CLAY_ALT.cement, 0);
                    if (ironRet > 0) expectedReturns.merge(IRON.empty, ironRet, Integer::sum);
                    if (clayRet > 0) expectedReturns.merge(CLAY.empty, clayRet, Integer::sum);
                }
                Map<ItemKey, Integer> actualReturns = new LinkedHashMap<>();
                for (RecipeStep.ItemAmount ex : st.actualExtraOutputs()) {
                    actualReturns.merge(ex.item, ex.count, Integer::sum);
                }
                assertEquals(expectedReturns, actualReturns,
                        "actualExtraOutputs mismatch at stage " + st.stageIndex + " for " + label);
                for (Map.Entry<ItemKey, Integer> ret : actualReturns.entrySet()) {
                    inv.merge(ret.getKey(), ret.getValue(), Integer::sum);
                }
            } else {
                assertTrue(st.actualExtraOutputs().isEmpty(),
                        "non-returning recipe must not fabricate extraOutputs for " + label);
            }
        }

        assertTrue(craftedBuckets <= maxCraftedBuckets,
                "extra buckets crafted=" + craftedBuckets + " max=" + maxCraftedBuckets + " for " + label);
        assertEquals(n, inv.getOrDefault(FIREBRICKS, 0), "wrong final output count for " + label);
        if (returns) {
            int finalBuckets = inv.entrySet().stream()
                    .filter(e -> allBuckets.contains(e.getKey()))
                    .mapToInt(Map.Entry::getValue)
                    .sum();
            assertEquals(initialBuckets + craftedBuckets, finalBuckets,
                    "bucket count must be conserved for " + label);
        }
    }
}
