package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.recipe.RecipeKind;
import java.util.*;

/** Frozen machine-group and condition policy table; P054 must register matching MachineSpec ids. */
public final class GtMachineGroupTable {
    public enum SpecialValueRule { NONE, HEAT_K }
    public enum FuelMode { ELECTRIC, NON_ELECTRIC }
    public record Entry(String mapKey, String machineGroup, RecipeKind kind, List<String> machineIds,
            boolean multiblock, int minTier, SpecialValueRule specialValueRule, boolean cleanroom,
            boolean requireMaintenance, FuelMode fuelMode, GtSpecialSlotRule specialSlot,
            int toolUses) {
        public Entry {
            if (mapKey == null || mapKey.isBlank()) throw new IllegalArgumentException("mapKey required");
            if (machineGroup == null || machineGroup.isBlank()) throw new IllegalArgumentException("machineGroup required");
            Objects.requireNonNull(kind, "kind");
            machineIds = copyIds(machineIds);
            if (minTier < 0 || toolUses < 0) throw new IllegalArgumentException("negative minTier/toolUses");
            Objects.requireNonNull(specialValueRule, "specialValueRule");
            Objects.requireNonNull(fuelMode, "fuelMode");
            Objects.requireNonNull(specialSlot, "specialSlot");
        }
        private static List<String> copyIds(List<String> source) {
            Objects.requireNonNull(source, "machineIds");
            if (source.isEmpty()) throw new IllegalArgumentException("machineIds must not be empty");
            List<String> copy = new ArrayList<>();
            for (String id : source) {
                if (id == null || id.isBlank()) throw new IllegalArgumentException("invalid machineId");
                copy.add(id);
            }
            return List.copyOf(copy);
        }
    }

    private static final Map<String, Entry> FROZEN;
    static {
        LinkedHashMap<String, Entry> map = new LinkedHashMap<>();
        for (String plain : List.of("macerator", "compressor", "extractor", "ore_washer",
                "centrifuge", "assembler", "recycler", "electrolyzer", "distillery")) {
            add(map, plain, false, 0, SpecialValueRule.NONE, false, false, GtSpecialSlotRule.NONE, 0);
        }
        add(map, "circuitassembler", false, 0, SpecialValueRule.NONE, true, false,
                GtSpecialSlotRule.NONE, 0);
        add(map, "blastfurnace", true, 0, SpecialValueRule.HEAT_K, false, true,
                GtSpecialSlotRule.NONE, 0);
        add(map, "chemical_reactor", true, 0, SpecialValueRule.NONE, false, true,
                GtSpecialSlotRule.NONE, 0);
        add(map, "rockbreaker", true, 0, SpecialValueRule.NONE, false, true,
                GtSpecialSlotRule.NONE, 0);
        add(map, "multiblockrockbreaker", true, 0, SpecialValueRule.NONE, false, true,
                GtSpecialSlotRule.NONE, 0);
        add(map, "treefarm", true, 0, SpecialValueRule.NONE, false, true,
                GtSpecialSlotRule.NONE, 0);
        add(map, "cal", false, 0, SpecialValueRule.NONE, false, false,
                GtSpecialSlotRule.CONTROLLER_SLOT, 0);
        add(map, "bacteriavat", true, 0, SpecialValueRule.NONE, false, true,
                GtSpecialSlotRule.CONTROLLER_SLOT, 0);
        add(map, "formingpress", false, 0, SpecialValueRule.NONE, false, false,
                GtSpecialSlotRule.CATALYST_ALTERNATIVES, 0);
        add(map, "wiremill", false, 0, SpecialValueRule.NONE, false, false,
                GtSpecialSlotRule.CATALYST_ALTERNATIVES, 0);
        add(map, "forgehammer", false, 0, SpecialValueRule.NONE, false, false,
                GtSpecialSlotRule.TOOL_USE, 1);
        map.put("assemblyline", new Entry("assemblyline", "gt.assemblyline", RecipeKind.MACHINE,
                List.of("gt.assemblyline"), true, 0, SpecialValueRule.NONE, false, true,
                FuelMode.ELECTRIC, GtSpecialSlotRule.NONE, 0));
        FROZEN = Collections.unmodifiableMap(map);
    }

    private GtMachineGroupTable() { }

    private static void add(Map<String, Entry> map, String key, boolean multiblock, int minTier,
            SpecialValueRule valueRule, boolean cleanroom, boolean maintenance,
            GtSpecialSlotRule specialSlot, int toolUses) {
        String group = "gt." + key;
        map.put(key, new Entry(key, group, RecipeKind.MACHINE, List.of(group), multiblock, minTier,
                valueRule, cleanroom, maintenance, FuelMode.ELECTRIC, specialSlot, toolUses));
    }

    public static Optional<Entry> find(String mapKey) {
        return mapKey == null ? Optional.empty() : Optional.ofNullable(FROZEN.get(mapKey));
    }
    public static Map<String, Entry> frozen() { return FROZEN; }
    public static List<Entry> all() { return List.copyOf(FROZEN.values()); }
    public static String defaultMachineGroup(String mapKey) { return "gt." + mapKey; }
    public static List<String> defaultMachineIds(String mapKey) { return List.of("gt." + mapKey); }
}
