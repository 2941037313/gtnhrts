package com.gtnhrts.production.recipe;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static com.gtnhrts.production.recipe.IngredientSpec.nonConsumedCatalyst;
import static org.junit.jupiter.api.Assertions.*;

class CarriedSolidifierTest {
    private static final String SOLIDIFIER = "gt.recipe.fluidsolidifier";
    private static final String MELTER = "gt.recipe.fluidextractor";
    private static final ItemKey TIN = ItemKey.fluid("molten.tin");
    private static final ItemKey STEEL = ItemKey.fluid("molten.steel");
    private static final ItemKey INGOT = ItemKey.of("test:tin_ingot");
    private static final ItemKey MOLD = ItemKey.of("test:rotor_mold");
    private static final ItemKey ROD_MOLD = ItemKey.of("test:rod_mold");
    private static final ItemKey ROTOR = ItemKey.of("test:tin_rotor");
    private static final ItemKey SECOND_ROTOR = ItemKey.of("test:second_tin_rotor");
    private static final ItemKey ROTOR_PAIR = ItemKey.of("test:paired_rotors");
    private static final ItemKey ROD = ItemKey.of("test:tin_rod");
    private static final ItemKey MOTOR = ItemKey.of("test:motor");
    private static final ItemKey CELL = ItemKey.of("gregtech:gt.metaitem.01#fluid=molten.tin", 32405);
    private static final ItemKey UFC = ItemKey.of("IC2:itemFluidCell");
    private static final ItemKey FILLED_UFC = ItemKey.of("IC2:itemFluidCell#fluid=molten.tin");
    private static final List<WorldStation> MACHINES = List.of(
            WorldStation.gtMachine(new BlockPos3(1, 64, 0), SOLIDIFIER, "Solidifier", 1, 1, -1),
            WorldStation.gtMachine(new BlockPos3(2, 64, 0), MELTER, "Extractor", 1, 2, -1));

    private static Map<ItemKey, Integer> stock(int... carried) {
        var stock = new LinkedHashMap<ItemKey, Integer>();
        stock.put(INGOT, 64);
        stock.put(MOLD, 1);
        stock.put(ROD_MOLD, 1);
        for (int amount : carried) {
            ItemKey.mergeStock(stock, TIN.withCarriedGtCell(amount), amount);
            ItemKey.mergeStock(stock, CELL, 1);
        }
        return stock;
    }

    private static List<ItemKey.CarriedCell> large(int... volumes) {
        return java.util.Arrays.stream(volumes).mapToObj(n -> new ItemKey.CarriedCell(n, 1, true)).toList();
    }

    private static Map<ItemKey, Integer> mixed(int ordinary) {
        var result = stock(1200);
        ItemKey.mergeStock(result, TIN.withCarriedCell(ordinary, 1, false), ordinary);
        ItemKey.mergeStock(result, FILLED_UFC, 1);
        return result;
    }

    private static ProductionPlan plan(ItemKey target, int count, Map<ItemKey, Integer> stock, int rotorTicks) {
        var result = planOn(target, count, stock, rotorTicks, MACHINES);
        assertTrue(result.success, result.summary);
        return result;
    }

    private static ProductionPlan planOn(ItemKey target, int count, Map<ItemKey, Integer> stock, int rotorTicks,
                                         List<WorldStation> machines) {
        var recipes = Map.of(
                TIN, new RecipeStep("melt", RecipeStep.Kind.GT_MACHINE, MELTER, 1, -1, 20,
                        List.of(consumed(INGOT, 1)), List.of(), false, TIN, 144, List.of()),
                ROTOR, new RecipeStep("rotor", RecipeStep.Kind.GT_MACHINE, SOLIDIFIER, 1, -1, rotorTicks,
                        List.of(nonConsumedCatalyst(MOLD), consumed(TIN, 612)), List.of(), false, ROTOR, 1, List.of()),
                SECOND_ROTOR, new RecipeStep("rotor2", RecipeStep.Kind.GT_MACHINE, SOLIDIFIER, 1, -1, rotorTicks,
                        List.of(nonConsumedCatalyst(MOLD), consumed(TIN, 612)), List.of(), false, SECOND_ROTOR, 1, List.of()),
                ROTOR_PAIR, new RecipeStep("pair", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                        List.of(consumed(ROTOR, 1), consumed(SECOND_ROTOR, 1)), List.of(), false, ROTOR_PAIR, 1, List.of()),
                ROD, new RecipeStep("rod", RecipeStep.Kind.GT_MACHINE, SOLIDIFIER, 1, -1, 80,
                        List.of(nonConsumedCatalyst(ROD_MOLD), consumed(TIN, 72)), List.of(), false, ROD, 1, List.of()),
                MOTOR, new RecipeStep("motor", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                        List.of(consumed(ROTOR, 1), consumed(ROD, 2)), List.of(), false, MOTOR, 1, List.of()));
        return ProductionPlanner.plan(target, count, true, stock, machines,
                key -> recipes.containsKey(key) ? List.of(recipes.get(key)) : List.of(), Map.of(), UFC, null);
    }

    @Test
    void fullSteelCellSuppliesRotorWithoutMeltingFiveMoreIngots() {
        var inventory = stock(8000);
        var plan = plan(ROTOR, 1, inventory, 80);
        assertEquals(1, plan.stages.size());
        assertEquals(Map.of(TIN, 612), plan.stages.get(0).consumedInputs);
        assertEquals(612, plan.baseResourcesUsed.get(TIN));
        assertFalse(plan.baseResourcesUsed.containsKey(INGOT));
        var liquid = plan.rootTree.children.stream().filter(node -> TIN.equals(node.item)).findFirst().orElseThrow();
        assertEquals(612, liquid.fromStockCount);
        assertNull(liquid.recipe);
        assertEquals(8000, inventory.get(TIN));
        ProductionQueue.reservePlan(inventory, plan);
        assertEquals(7388, inventory.get(TIN));
        assertEquals(large(7388), ItemKey.observedCells(inventory, key -> true).get(TIN));
    }

    @Test
    void oneCellFundsSeveralBranchesAndReservesOnlyRealConsumption() {
        var inventory = stock(8000);
        var plan = plan(MOTOR, 1, inventory, 80);
        assertEquals(612 + 2 * 72, plan.baseResourcesUsed.get(TIN));
        assertFalse(plan.stages.stream().anyMatch(s -> MELTER.equals(s.recipe.machineId)));
        var two = plan(ROTOR, 2, inventory, 80);
        assertEquals(1224, two.baseResourcesUsed.get(TIN));
        assertEquals(1, two.stages.size());
    }

    @Test
    void smallestSufficientCellIsDebitedWithoutChangingOtherFluidsOrBorrowingWarehouseStock() {
        var inventory = stock(8000, 700);
        ItemKey.mergeStock(inventory, STEEL.withCarriedGtCell(4000), 4000);
        ItemKey.mergeStock(inventory, TIN, 50_000);
        ProductionQueue.reservePlan(inventory, plan(ROTOR, 1, inventory, 80));
        assertEquals(58_088, inventory.get(TIN));
        assertEquals(Map.of(TIN, large(88, 8000), STEEL, large(4000)),
                ItemKey.observedCells(inventory, key -> true));
        ProductionQueue.reservePlan(inventory, plan(ROTOR, 1, inventory, 80));
        assertEquals(large(88, 7388), ItemKey.observedCells(inventory, key -> true).get(TIN));
    }

    @Test
    void queueReservesEachBranchFromTheCellThatCanActuallySupplyIt() {
        var inventory = stock(8000, 700);
        var plan = plan(MOTOR, 1, inventory, 80);
        ProductionQueue.reservePlan(inventory, plan);
        assertEquals(7944, inventory.get(TIN));
        var first = plan.stages.get(0).recipe.primaryOutput;
        assertEquals(ROTOR.equals(first) ? large(88, 7856) : large(556, 7388),
                ItemKey.observedCells(inventory, key -> true).get(TIN));
    }

    @Test
    void exactUniversalCellIsUsedFirstAndTheLargeCellRemainsAvailableForTheNextOrder() {
        var inventory = mixed(612);
        var first = plan(ROTOR, 1, inventory, 80);
        assertEquals(Map.of(TIN, 612), first.baseResourcesUsed);
        ProductionQueue.reservePlan(inventory, first);
        assertEquals(1200, inventory.get(TIN));
        assertEquals(large(1200), ItemKey.observedCells(inventory, key -> true).get(TIN));
        var second = plan(ROTOR, 1, inventory, 80);
        assertEquals(1, second.stages.size());
        assertEquals(Map.of(TIN, 612), second.baseResourcesUsed);
        ProductionQueue.reservePlan(inventory, second);
        assertEquals(large(588), ItemKey.observedCells(inventory, key -> true).get(TIN));
    }

    @Test
    void equalVolumesPreferTheOrdinaryCellRegardlessOfInventoryOrder() {
        for (boolean largeFirst : List.of(false, true)) {
            var inventory = stock();
            var large = TIN.withCarriedGtCell(612);
            var ordinary = TIN.withCarriedCell(612, 1, false);
            ItemKey.mergeStock(inventory, largeFirst ? large : ordinary, 612);
            ItemKey.mergeStock(inventory, largeFirst ? ordinary : large, 612);
            inventory.put(CELL, 1);
            inventory.put(FILLED_UFC, 1);
            ProductionQueue.reservePlan(inventory, plan(ROTOR, 1, inventory, 80));
            assertEquals(612, inventory.get(TIN));
            assertEquals(large(612), ItemKey.observedCells(inventory, key -> true).get(TIN));
        }
    }

    @Test
    void twoBranchesInOneOrderSpendTheExactCellThenTheLargeCell() {
        var inventory = mixed(612);
        var result = plan(ROTOR_PAIR, 1, inventory, 80);
        assertEquals(Map.of(TIN, 1224), result.baseResourcesUsed);
        assertFalse(result.stages.stream().anyMatch(s -> MELTER.equals(s.recipe.machineId)));
        ProductionQueue.reservePlan(inventory, result);
        assertEquals(588, inventory.get(TIN));
        assertEquals(large(588), ItemKey.observedCells(inventory, key -> true).get(TIN));
    }

    @Test
    void incompleteUniversalCellDoesNotDisplaceASufficientLargeCell() {
        var inventory = mixed(500);
        var first = plan(ROTOR, 1, inventory, 80);
        assertEquals(1, first.stages.size());
        ProductionQueue.reservePlan(inventory, first);
        assertEquals(1088, inventory.get(TIN));
        assertEquals(List.of(new ItemKey.CarriedCell(500, 1, false), new ItemKey.CarriedCell(588, 1, true)),
                ItemKey.observedCells(inventory, key -> true).get(TIN));
        assertFalse(TIN.withCarriedCell(1000, 1, false).canMeterFromCell(612));
    }

    @Test
    void latencyPrefersTheSwitchWithoutRejectingACast() {
        assertTrue(SolidifierCycle.preferSwitch(8, 0));
        assertTrue(SolidifierCycle.preferSwitch(8, 250));
        assertTrue(SolidifierCycle.preferSwitch(20, -1));
        assertTrue(SolidifierCycle.preferSwitch(20, 1_000));
        assertFalse(SolidifierCycle.preferSwitch(20, 60));
    }

    @Test
    void aFullAluminiumCellCanSupplyARotorWithoutMeltingExtraIngots() {
        var inventory = stock(32_000);
        var solidifier = WorldStation.gtMachine(new BlockPos3(1, 64, 0), SOLIDIFIER, "HV", 3, 1, -1);
        var result = planOn(ROTOR, 1, inventory, 160, List.of(solidifier, MACHINES.get(1)));
        assertTrue(result.success, result.summary);
        assertEquals(Map.of(TIN, 612), result.baseResourcesUsed);
        ProductionQueue.reservePlan(inventory, result);
        assertEquals(31_388, inventory.get(TIN));
    }

    @Test
    void unmeteredSourcesAndFastMachinesKeepTheDedicatedMelt() {
        var split = stock(400, 400);
        ItemKey.mergeStock(split, TIN, 7200);
        var other = stock();
        ItemKey.mergeStock(other, TIN, 8000);
        ItemKey.mergeStock(other, STEEL.withCarriedGtCell(8000), 8000);
        for (var plan : List.of(plan(ROTOR, 1, split, 80), plan(ROTOR, 1, other, 80),
                plan(ROTOR, 1, stock(16_001), 80), plan(ROTOR, 1, stock(8000), 7))) {
            assertEquals(MELTER, plan.stages.get(0).recipe.machineId);
            assertEquals(720, plan.stages.get(0).expectedOutputCount);
            assertEquals(5, plan.baseResourcesUsed.get(INGOT));
        }
    }

    @Test
    void proxiedSolidifierCannotWatchTheMoldEvenWithAnAutomaticSetup() {
        var direct = MACHINES.get(0);
        var recipe = plan(ROTOR, 1, stock(8000), 80).stages.get(0).recipe;
        assertTrue(SolidifierCycle.canMeter(direct, recipe));
        for (var role : ProductionLine.PortRole.values()) {
            var port = ProductionLine.PortBinding.generic(direct.pos.up(), role);
            var line = ProductionLine.singleMachineProxy("test", "Test", direct.pos,
                    role == ProductionLine.PortRole.INPUT_PORT ? List.of(port) : List.of(),
                    role == ProductionLine.PortRole.OUTPUT_PORT ? List.of(port) : List.of(), null);
            var proxy = direct.withMachineLine(line);
            assertEquals(direct.setup, proxy.setup);
            assertEquals(direct.displayName, proxy.displayName);
            assertEquals(direct.extraMachineIds, proxy.extraMachineIds);
            assertTrue(proxy.supportsMachine(SOLIDIFIER, 1));
            assertNotEquals(direct.planningProperties(), proxy.planningProperties());
            assertFalse(SolidifierCycle.canMeter(proxy, recipe));
            assertFalse(SolidifierCycle.canMeter(proxy.withCleanroom(true), recipe));
        }
        var noPorts = ProductionLine.singleMachineProxy("fixed", "Fixed", direct.pos, List.of(), List.of(), null);
        assertTrue(SolidifierCycle.canMeter(direct.withMachineLine(noPorts), recipe));
    }

    @Test
    void stockAndDiagnosticTreeChooseDirectMachineInsteadOfFasterOrProxiedPeers() {
        var direct = MACHINES.get(0);
        var fast = WorldStation.gtMachine(new BlockPos3(3, 64, 0), SOLIDIFIER, "Too fast", 5, 3, -1);
        var other = WorldStation.gtMachine(new BlockPos3(4, 64, 0), SOLIDIFIER, "Output box", 2, 4, -1);
        var proxy = other.withMachineLine(ProductionLine.singleMachineProxy("box", "Box", other.pos, List.of(),
                List.of(ProductionLine.PortBinding.generic(other.pos.up(), ProductionLine.PortRole.OUTPUT_PORT)), null));
        var machines = List.of(fast, proxy, direct, MACHINES.get(1));
        var inventory = stock(8000);
        var result = planOn(ROTOR, 1, inventory, 80, machines);
        assertTrue(result.success, result.summary);
        assertEquals(1, result.stages.size());
        var stage = result.stages.get(0);
        assertEquals(direct.pos, stage.station.pos);
        assertFalse(SolidifierCycle.canSubstitute(stage, proxy));
        assertFalse(SolidifierCycle.canSubstitute(stage, fast));
        assertTrue(SolidifierCycle.canSubstitute(stage, other));

        inventory.remove(MOLD);
        var diagnostic = planOn(ROTOR, 1, inventory, 80, machines);
        assertFalse(diagnostic.success);
        assertEquals(direct.pos, diagnostic.rootTree.station.pos);

        var ordinary = planOn(ROTOR, 1, stock(), 80, machines);
        assertTrue(ordinary.success, ordinary.summary);
        assertEquals(fast.pos, ordinary.rootTree.station.pos);
    }

    @Test
    void sameTotalsWithDifferentCellContentsInvalidatePlanningButNotRecipeIdentity() {
        var held = stock(8000);
        var stored = stock(400);
        ItemKey.mergeStock(stored, TIN, 7600);
        assertEquals(held, stored);
        assertNotEquals(QueuePlanCache.stockKey(held), QueuePlanCache.stockKey(stored));
        var watches = new PlanStock(List.of(plan(ROTOR, 1, held, 80)), UFC);
        assertTrue(watches.crossedThreshold(held, stored));
        assertFalse(watches.same(held, stored));
        assertEquals(TIN.canonicalKey(), TIN.withCarriedGtCell(8000).canonicalKey());
    }
}
