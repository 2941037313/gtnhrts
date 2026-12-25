package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogBuilder;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.CircuitRange;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.MaintenanceMode;
import com.gtnhrts.rts.autocore.machine.MachineCatalogLimits;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineSignature;
import com.gtnhrts.rts.autocore.machine.MachineTierTable;
import com.gtnhrts.rts.automation.recipe.gt.GtMachineGroupTable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Frozen machine inventory for P054. The group roster is derived from the published P051,
 * P052 and P053 recipe tables. Slot counts and voltage ceilings are catalog planning bounds,
 * never live readings; a probe reports actual values and a mismatch downgrades the evidence.
 */
public final class MachineCatalogTable {

    public static final String CATALOG_ID = "rts.automation.machine.catalog";
    public static final long CATALOG_REVISION = 1L;

    private static final String GT_SINGLE = "gt-single";
    private static final String GT_MULTI = "gt-multi";
    private static final String IC2 = "ic2";
    private static final String BLOCK = "block";
    private static final String TINKERS = "tinkers";
    private static final String RAILCRAFT = "railcraft";
    private static final String NASA = "nasa";
    private static final String GT_COAL = "gt-coal";

    private static final Set<String> P051_GROUPS = sortedSet(
            "crafting.table", "vanilla.furnace",
            "ic2.macerator", "ic2.compressor", "ic2.extractor", "ic2.ore_washer",
            "ic2.centrifuge", "ic2.metal_former", "ic2.block_cutter");
    private static final Set<String> P053_GROUPS = sortedSet(
            "tinkers.smeltery", "railcraft.coke_oven", "gt.cokeoven", "gt.industrialcokeoven",
            "nasa.workbench", "gt.industrialchisel", "gt.cauldron", "water.source");
    private static final Set<String> BLOCK_STATION_IDS = sortedSet(
            "crafting.table", "vanilla.furnace", "cauldron", "water.source", "nasa.workbench");
    private static final Set<String> KNOWN_MACHINE_BLOCK_IDS = sortedSet(
            "gregtech:gt.blockmachines", "ic2:blockMachine", "TConstruct:Smeltery",
            "railcraft:railcraft_coke_oven");

    private static final List<MachineCatalogEntry> ENTRIES;
    private static final Set<String> EXPECTED_GROUPS;

    static {
        List<MachineCatalogEntry> rows = new ArrayList<>();
        addBlockStations(rows);
        addIc2(rows);
        addGt(rows);
        addOtherRecipeGroups(rows);
        ENTRIES = List.copyOf(rows);
        TreeSet<String> expected = new TreeSet<>(P051_GROUPS);
        expected.addAll(P053_GROUPS);
        for (GtMachineGroupTable.Entry entry : GtMachineGroupTable.all()) {
            expected.add(entry.machineGroup());
        }
        EXPECTED_GROUPS = Collections.unmodifiableSet(new LinkedHashSet<>(expected));
    }

    private MachineCatalogTable() {
    }

    public static List<MachineCatalogEntry> entries() {
        return ENTRIES;
    }

    public static Set<String> expectedGroups() {
        return EXPECTED_GROUPS;
    }

    /** Build the immutable catalog at a revision, failing loudly if the frozen table is invalid. */
    public static MachineCatalog catalog(long revision) {
        MachineCatalogBuilder builder = new MachineCatalogBuilder(CATALOG_ID, revision,
                MachineCatalogLimits.standard());
        for (MachineCatalogEntry entry : ENTRIES) {
            builder.add(entry);
        }
        MachineCatalog catalog = builder.build();
        if (!builder.diagnostics().isEmpty()) {
            throw new IllegalStateException("frozen machine catalog failed validation: "
                    + builder.diagnostics().size() + " diagnostic(s)");
        }
        return catalog;
    }

    public static MachineCatalog catalog() {
        return catalog(CATALOG_REVISION);
    }

    public static boolean isBlockStation(MachineCatalogEntry entry) {
        return entry != null && BLOCK_STATION_IDS.contains(entry.machineId());
    }

    public static boolean isKnownMachineBlock(String blockId) {
        return blockId != null && KNOWN_MACHINE_BLOCK_IDS.contains(blockId);
    }

    private static void addBlockStations(List<MachineCatalogEntry> rows) {
        rows.add(entry(spec("crafting.table", "crafting.table", RecipeKind.CRAFTING, 0, 0,
                        false, false, BLOCK, 9, 1, 0, 0, 0, 0),
                MachinePowerKind.NONE, keys("minecraft:crafting_table"), signatures(
                        new MachineSignature("minecraft:crafting_table", null, null)),
                false, MaintenanceMode.NONE, null));
        rows.add(entry(spec("vanilla.furnace", "vanilla.furnace", RecipeKind.SMELTING, 0, 0,
                        false, false, BLOCK, 1, 1, 0, 0, 0, 0),
                MachinePowerKind.NONE, keys("minecraft:furnace", "minecraft:lit_furnace"),
                signatures(new MachineSignature("minecraft:furnace", null, null),
                        new MachineSignature("minecraft:lit_furnace", null, null)),
                false, MaintenanceMode.NONE, null));
        rows.add(entry(spec("cauldron", "cauldron", RecipeKind.MACHINE, 0, 0, false, false,
                        BLOCK, 1, 1, 0, 0, 0, 0),
                MachinePowerKind.NONE, keys("minecraft:cauldron"),
                signatures(new MachineSignature("minecraft:cauldron", null, null)),
                false, MaintenanceMode.NONE, null));
        rows.add(entry(spec("water.source", "water.source", RecipeKind.CUSTOM, 0, 0, false,
                        false, BLOCK, 0, 1, 1, 0, 1_000, 0),
                MachinePowerKind.NONE, Set.of(),
                signatures(new MachineSignature("minecraft:water", null, null),
                        new MachineSignature("minecraft:flowing_water", null, null)),
                false, MaintenanceMode.NONE, null));
        rows.add(entry(spec("nasa.workbench", "nasa.workbench", RecipeKind.CUSTOM, 0, 0, false,
                        false, NASA, 9, 1, 0, 0, 0, 0),
                MachinePowerKind.NONE, keys("galacticraftcore:nasa_workbench"),
                signatures(new MachineSignature("galacticraftcore:nasa_workbench", null, null)),
                false, MaintenanceMode.NONE, null));
    }

    private static void addIc2(List<MachineCatalogEntry> rows) {
        String[] ids = {"macerator", "compressor", "extractor", "ore_washer", "centrifuge",
            "metal_former", "block_cutter"};
        for (String id : ids) {
            String machineId = "ic2." + id;
            rows.add(entry(spec(machineId, machineId, RecipeKind.MACHINE, 1, 0, false, false,
                            IC2, 2, 2, 0, 0, 0, 0),
                    MachinePowerKind.ELECTRIC, Set.of(), signatures(typeSignature(machineId)),
                    false, MaintenanceMode.NONE, null));
        }
    }

    private static void addGt(List<MachineCatalogEntry> rows) {
        for (GtMachineGroupTable.Entry group : GtMachineGroupTable.all()) {
            if (group.machineIds().size() != 1) {
                throw new IllegalStateException("P052 GT group must expose one machineId: "
                        + group.machineGroup());
            }
            String machineId = group.machineIds().get(0);
            boolean multi = group.multiblock();
            int maxHeat = group.specialValueRule() == GtMachineGroupTable.SpecialValueRule.HEAT_K
                    ? 10_800 : 0;
            int itemIn = multi ? 16 : 4;
            int itemOut = multi ? 16 : 4;
            int fluidIn = multi ? 4 : 2;
            int fluidOut = multi ? 4 : 2;
            int fluidCap = multi ? 64_000 : 16_000;
            MachineSpec spec = spec(machineId, group.machineGroup(), group.kind(),
                    MachineTierTable.MAX_TIER, maxHeat, group.cleanroom(), true,
                    multi ? GT_MULTI : GT_SINGLE, itemIn, itemOut, fluidIn, fluidOut,
                    fluidCap, fluidCap);
            MachinePowerKind power = group.fuelMode() == GtMachineGroupTable.FuelMode.ELECTRIC
                    ? MachinePowerKind.ELECTRIC : MachinePowerKind.NONE;
            MaintenanceMode maintenance = group.requireMaintenance()
                    ? MaintenanceMode.REQUIRED : MaintenanceMode.NONE;
            rows.add(entry(spec, power, Set.of(), signatures(typeSignature(machineId)), multi,
                    maintenance, new CircuitRange(1, 24)));
        }
    }

    private static void addOtherRecipeGroups(List<MachineCatalogEntry> rows) {
        rows.add(entry(spec("tinkers.smeltery", "tinkers.smeltery", RecipeKind.SMELTERY,
                        0, 0, false, false, TINKERS, 1, 1, 2, 2, 16_000, 16_000),
                MachinePowerKind.NONE, Set.of(), signatures(typeSignature("tinkers.smeltery")),
                true, MaintenanceMode.NONE, null));
        rows.add(entry(spec("railcraft.coke_oven", "railcraft.coke_oven", RecipeKind.MACHINE,
                        0, 0, false, false, RAILCRAFT, 1, 1, 0, 1, 0, 8_000),
                MachinePowerKind.NONE, Set.of(), signatures(typeSignature("railcraft.coke_oven")),
                true, MaintenanceMode.NONE, null));
        rows.add(entry(spec("gt.cokeoven", "gt.cokeoven", RecipeKind.MACHINE, 0, 0,
                        false, false, GT_COAL, 1, 1, 0, 1, 0, 8_000),
                MachinePowerKind.NONE, Set.of(), signatures(typeSignature("gt.cokeoven")),
                true, MaintenanceMode.NONE, null));
        rows.add(entry(spec("gt.industrialcokeoven", "gt.industrialcokeoven", RecipeKind.MACHINE,
                        MachineTierTable.MAX_TIER, 0, false, true, GT_MULTI, 16, 16, 4, 4,
                        64_000, 64_000),
                MachinePowerKind.ELECTRIC, Set.of(), signatures(typeSignature("gt.industrialcokeoven")),
                true, MaintenanceMode.REQUIRED, new CircuitRange(1, 24)));
        rows.add(entry(spec("gt.industrialchisel", "gt.industrialchisel", RecipeKind.MACHINE,
                        MachineTierTable.MAX_TIER, 0, false, true, GT_SINGLE, 4, 4, 2, 2,
                        16_000, 16_000),
                MachinePowerKind.ELECTRIC, Set.of(), signatures(typeSignature("gt.industrialchisel")),
                false, MaintenanceMode.NONE, new CircuitRange(1, 24)));
        rows.add(entry(spec("gt.cauldron", "gt.cauldron", RecipeKind.MACHINE, 0, 0,
                        false, false, GT_SINGLE, 1, 1, 0, 0, 0, 0),
                MachinePowerKind.NONE, Set.of(), signatures(typeSignature("gt.cauldron")),
                false, MaintenanceMode.NONE, null));
    }

    private static MachineSpec spec(String machineId, String group, RecipeKind kind, int maxTier,
            int maxHeatK, boolean cleanroom, boolean circuit, String ignoredCategory, int itemIn,
            int itemOut, int fluidIn, int fluidOut, int fluidInCap, int fluidOutCap) {
        return new MachineSpec(machineId, group, Set.of(kind), maxTier, maxHeatK, cleanroom,
                circuit, itemIn, itemOut, fluidIn, fluidOut, fluidInCap, fluidOutCap);
    }

    private static MachineCatalogEntry entry(MachineSpec spec, MachinePowerKind power,
            Set<ItemKey> controllers, Set<MachineSignature> signatures, boolean requiresStructure,
            MaintenanceMode maintenanceMode, CircuitRange circuitRange) {
        return new MachineCatalogEntry(spec, power, controllers, signatures, requiresStructure,
                maintenanceMode, circuitRange);
    }

    private static Set<MachineSignature> signatures(MachineSignature... signatures) {
        LinkedHashSet<MachineSignature> set = new LinkedHashSet<>();
        Collections.addAll(set, signatures);
        return Collections.unmodifiableSet(set);
    }

    private static MachineSignature typeSignature(String machineId) {
        return new MachineSignature(null, null, "rts.machine.type." + machineId);
    }

    private static Set<ItemKey> keys(String... itemIds) {
        LinkedHashSet<ItemKey> keys = new LinkedHashSet<>();
        for (String id : itemIds) {
            keys.add(ItemKey.of(Objects.requireNonNull(id, "itemId"), 0, ""));
        }
        return Collections.unmodifiableSet(keys);
    }

    private static Set<String> sortedSet(String... values) {
        TreeSet<String> set = new TreeSet<>();
        Collections.addAll(set, values);
        return Collections.unmodifiableSet(new LinkedHashSet<>(set));
    }
}
