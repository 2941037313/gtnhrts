package com.gtnhrts.world;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.world.BlastFurnaceScan.Issue;
import com.gtnhrts.world.BlastFurnaceScan.Part;
import com.gtnhrts.world.BlastFurnaceScan.Type;
import com.gtnhrts.world.MultiblockBinding.Port;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.world.MultiblockBinding.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class BlastFurnaceScanTest {
    private static final String MAP = "gt.recipe.blastfurnace";
    private static final BlockPos3 CTRL = new BlockPos3(15, 65, 15);
    private static final BlockPos3 IN = CTRL.offset(1, 0, 0), OUT = CTRL.offset(-1, 0, 0);
    private static final BlockPos3 ENERGY = CTRL.offset(0, 0, 2);
    private static final Port INPUT = new Port(ITEM_IN, 9), OUTPUT = new Port(ITEM_OUT, 17);
    private static final ItemKey DUST = ItemKey.of("test:dust"), INGOT = ItemKey.of("test:ingot");
    private final Map<BlockPos3, Part> parts = new HashMap<>();
    private StorageAccessConfig rules;

    @BeforeEach
    void build(@TempDir Path dir) {
        rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("machine.properties").toFile());
        rules.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        for (int x = -1; x <= 1; x++) for (int z = 0; z <= 2; z++) {
            boolean center = x == 0 && z == 1;
            parts.put(CTRL.offset(x, 0, z), new Part(Type.CASING));
            parts.put(CTRL.offset(x, 3, z), new Part(center ? Type.MUFFLER : Type.CASING));
            for (int y = 1; y <= 2; y++)
                parts.put(CTRL.offset(x, y, z), center ? new Part(Type.AIR) : Part.coil("Kanthal", 1, 2701));
        }
        parts.remove(CTRL);
        parts.put(ENERGY, Part.energy(512, 2));
        parts.put(IN, Part.port(INPUT));
        parts.put(OUT, Part.port(OUTPUT));
        parts.put(CTRL.offset(1, 0, 1), new Part(Type.MAINTENANCE));
    }

    private WorldStation scan(Boolean formed, int measured) {
        var scan = BlastFurnaceScan.read(CTRL::offset, p -> {
            assertTrue(parts.containsKey(p), "Read outside the furnace " + p);
            return parts.get(p);
        });
        List<String> tags = new ArrayList<>();
        scan.bind(CTRL, 1000, rules, tags);
        return scan.station(CTRL, MAP, "EBF", 1000, formed, measured, tags);
    }

    private RecipeStep recipe(int tier, int heat) {
        return new RecipeStep("hot", RecipeStep.Kind.GT_MACHINE, MAP, tier, -1, heat, false, false,
                100, List.of(IngredientSpec.consumed(DUST, 1)), null, false, INGOT, 1, List.of());
    }

    private boolean canPlan(WorldStation station, int tier, int heat) {
        return ProductionPlanner.plan(INGOT, 1, Map.of(DUST, 1), List.of(station),
                key -> key.equals(INGOT) ? List.of(recipe(tier, heat)) : List.of()).success;
    }

    @Test void confirmedCalculatedAndUnformedAreSeparate() {
        var candidate = scan(null, 0);
        assertNull(candidate.blast.formed());
        assertFalse(candidate.blast.measured());
        assertEquals("Kanthal", candidate.blast.coil());
        assertEquals(1, candidate.blast.coilTier());
        assertEquals(2701, candidate.blast.baseHeat());
        assertEquals(2801, candidate.heatCapacity);
        assertTrue(canPlan(candidate, 3, 2801));
        assertFalse(canPlan(candidate, 3, 2802));
        var synced = scan(true, 2801);
        assertTrue(synced.blast.measured());
        assertTrue(candidate.sameBlastHardware(synced));
        assertEquals(2750, scan(true, 2750).heatCapacity);
        assertEquals(2801, scan(null, 5200).heatCapacity);
        assertFalse(scan(null, 5200).blast.measured());
        var broken = scan(false, 5000);
        assertEquals(Issue.UNFORMED, broken.blast.issue());
        assertFalse(candidate.sameBlastHardware(broken));
        assertFalse(canPlan(broken, 1, 0));
        assertFalse(rules.isPublicStationPermitted(broken, CTRL));
    }

    @Test void unknownMixedAndMissingCoilsNeverBorrowHeat() {
        var coil = CTRL.offset(-1, 2, 1);
        parts.put(coil, Part.coil("Nichrome", 2, 3601));
        assertEquals(Issue.COIL_MIXED, scan(null, 0).blast.issue());
        parts.put(coil, Part.coil("", -1, 0));
        var unknown = scan(true, 0);
        assertEquals(Issue.COIL_UNKNOWN, unknown.blast.issue());
        assertEquals(0, unknown.heatCapacity);
        assertFalse(canPlan(unknown, 1, 1200));
        parts.put(coil, new Part(Type.AIR));
        assertEquals(Issue.COIL_MISSING, scan(null, 0).blast.issue());
        parts.put(coil, new Part(Type.UNLOADED));
        assertEquals(Issue.UNLOADED, scan(null, 0).blast.issue());
        parts.put(coil, new Part(Type.UNSYNCED));
        assertEquals(Issue.UNSYNCED, scan(null, 0).blast.issue());
        assertEquals(0, new MultiblockPower().blastFurnaceHeat(0, 1801));
        var power = new MultiblockPower();
        power.add(ENERGY, 128, 2);
        assertEquals(0, power.blastFurnaceHeat(0, 0));
    }

    @Test void incompleteControllerCannotBeFixedByWhitelistingOrBinding() {
        rules.setMachineMode(StorageAccessConfig.MachineMode.WHITELIST);
        rules.setMachineRule(CTRL, StorageAccessConfig.MachineRule.WHITELIST);
        assertTrue(rules.setBinding(CTRL, new MultiblockBinding(1000, Map.of(IN, INPUT, OUT, OUTPUT))));
        parts.put(CTRL.offset(1, 0, 1), new Part(Type.CASING));
        var broken = scan(true, 3000);
        assertEquals(Issue.MAINTENANCE, broken.blast.issue());
        assertFalse(canPlan(broken, 1, 0));
        assertFalse(rules.isPublicStationPermitted(broken, CTRL));
        parts.put(CTRL.offset(1, 0, 1), new Part(Type.MAINTENANCE));
        parts.put(CTRL.offset(0, 1, 1), new Part(Type.CASING));
        assertEquals(Issue.INTERIOR, scan(true, 0).blast.issue());
        parts.put(CTRL.offset(0, 1, 1), new Part(Type.AIR));
        parts.put(CTRL.offset(1, 3, 0), Part.port(OUTPUT));
        assertEquals(Issue.CASING, scan(true, 0).blast.issue());
    }

    @Test void voltageAndTemperatureCanFailIndependently() {
        parts.replaceAll((p, part) -> part.type() == Type.COIL ? Part.coil("Cupronickel", 0, 1801) : part);
        parts.put(ENERGY, Part.energy(32, 2));
        var lv = scan(true, 0);
        assertEquals(1701, lv.heatCapacity);
        assertFalse(canPlan(lv, 2, 1200));
        var why = StationDiagnostics.explain(recipe(3, 2200), List.of(lv), rules, CTRL);
        for (String value : List.of("LV", "HV", "Cupronickel", "1801 K", "1701 K", "2200 K"))
            assertTrue(why.contains(value), why);
        parts.put(ENERGY, new Part(Type.CASING));
        assertEquals(Issue.POWER, scan(null, 0).blast.issue());
        assertFalse(canPlan(scan(true, 2701), 1, 0));
    }

    @Test void highTierRecipesAreNotRoundedDownToUv() {
        assertEquals(8, RecipeStep.euToTier(524288));
        assertEquals(9, RecipeStep.euToTier(524289));
        assertEquals(14, RecipeStep.euToTier(2_147_483_640L));
        assertEquals(15, RecipeStep.euToTier(2_147_483_641L));
        parts.put(ENERGY, Part.energy(524288, 2));
        assertFalse(canPlan(scan(true, 0), 9, 1800));
        parts.put(ENERGY, Part.energy(2_147_483_640L, 2));
        assertEquals(14, scan(true, 0).tier);
        assertEquals(3901, scan(true, 0).heatCapacity);
    }

    @Test void mustBeRealPortsOnTheCorrectLayersAndWithinPermissions() {
        assertFalse(BlastFurnaceScan.portPosition(0, 3, 1, FLUID_OUT));
        assertFalse(BlastFurnaceScan.portPosition(1, 3, 1, ITEM_OUT));
        assertTrue(BlastFurnaceScan.portPosition(1, 3, 1, FLUID_OUT));
        assertFalse(BlastFurnaceScan.portPosition(0, 1, 1, ITEM_IN));
        assertFalse(BlastFurnaceScan.portPosition(0, 0, 0, ITEM_IN));
        var binding = new MultiblockBinding(1000, Map.of(IN, INPUT, OUT, OUTPUT));
        assertTrue(rules.setBinding(CTRL, binding));
        var good = scan(true, 0);
        assertTrue(rules.isPublicStationPermitted(good, CTRL));
        rules.setMachineRule(OUT, StorageAccessConfig.MachineRule.BLACKLIST);
        assertFalse(rules.isPublicStationPermitted(good, CTRL));
        assertTrue(StationDiagnostics.explain(recipe(2, 1800), List.of(good), rules, CTRL).contains(OUT.toString()));
        rules.setMachineRule(OUT, StorageAccessConfig.MachineRule.DEFAULT);
        parts.put(OUT, Part.port(new Port(ITEM_OUT, 18)));
        assertEquals(Issue.BINDING, scan(true, 0).blast.issue());
        assertTrue(rules.setBinding(CTRL, null));
        assertFalse(scan(true, 0).inspectionFailed());
        parts.put(IN, new Part(Type.REMOTE_BASE));
        assertEquals(Issue.INPUT, scan(null, 0).blast.issue());
        parts.put(CTRL.offset(0, 3, 1), new Part(Type.CASING));
        assertEquals(Issue.MUFFLER, scan(null, 0).blast.issue());
    }

    @Test void automaticPortsDetectReplacementAtTheSamePositionAndPartialBindingOnlyNarrowsOneKind() {
        var previous = scan(null, 0);
        parts.put(OUT, Part.port(new Port(ITEM_OUT, 18)));
        assertFalse(previous.sameBlastHardware(scan(true, 0)));
        var another = CTRL.offset(-1, 0, 1);
        parts.put(another, Part.port(INPUT));
        var fluid = CTRL.offset(1, 3, 2);
        parts.put(fluid, Part.port(new Port(FLUID_OUT, 20)));
        var partial = new MultiblockBinding(1000, Map.of(IN, INPUT), java.util.Set.of(ITEM_IN));
        assertTrue(rules.setBinding(CTRL, partial));
        var selected = scan(null, 0);
        assertEquals(List.of(IN), selected.inputBuses);
        assertEquals(List.of(OUT), selected.outputBuses);
        assertEquals(List.of(fluid), selected.outputHatches);
        assertTrue(rules.setBinding(CTRL, null));
        assertEquals(2, scan(null, 0).inputBuses.size());
    }

    @Test void refreshedControllerReplacesStaleCapabilityAndCanRecover() {
        var registry = StationRegistry.get();
        registry.clear();
        try {
            var first = scan(true, 0);
            registry.updateMachine(first, null, CTRL, CTRL, true);
            assertTrue(StationRegistry.requiresMachineCheck(first, 1000));
            assertSame(first, registry.updateMachine(scan(true, 0), null, CTRL, CTRL, true));
            parts.replaceAll((p, part) -> part.type() == Type.COIL ? Part.coil("Nichrome", 2, 3601) : part);
            var hotter = registry.updateMachine(scan(true, 0), null, CTRL, CTRL, true);
            assertNotEquals(first.planningProperties(), hotter.planningProperties());
            assertFalse(first.sameBlastHardware(hotter));
            assertTrue(canPlan(hotter, 3, 3600));
            registry.updateMachine(BlastFurnaceScan.unavailable(hotter, Issue.UNLOADED), null, CTRL, CTRL, true);
            assertTrue(registry.discoveredAt(CTRL).inspectionFailed());
            assertTrue(registry.getPlanningStations(null, CTRL).isEmpty());
            registry.updateMachine(scan(true, 0), null, CTRL, CTRL, true);
            assertEquals(3701, registry.discoveredAt(CTRL).heatCapacity);
            registry.updateMachine(null, null, CTRL, CTRL, true);
            assertNull(registry.discoveredAt(CTRL));
        } finally {
            registry.clear();
        }
    }
}
