package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;

/**
 * Frozen built-in template data. Block ids are template-model logical contract ids (P085 binds them
 * to real registry/meta/machine identities); no MC/GT classes are referenced here.
 */
public final class BuiltinTemplates {
    public static final String GT_EBF = "gt.ebf";
    public static final String GT_VACUUM_FREEZER = "gt.vacuum_freezer";
    public static final String RAILCRAFT_COKE_OVEN = "railcraft.coke_oven";
    public static final String RAILCRAFT_BLAST_FURNACE = "railcraft.blast_furnace";
    public static final String RAILCRAFT_WATER_TANK = "railcraft.water_tank";
    public static final String TINKERS_SMELTERY = "tconstruct.smeltery";

    public static final String GT_EBF_CONTROLLER = "gregtech:ebf_controller";
    public static final String GT_FREEZER_CONTROLLER = "gregtech:vacuum_freezer_controller";
    public static final String GT_CASING = "gregtech:machine_casing";
    public static final String GT_COIL = "gregtech:heating_coil";
    public static final String GT_HATCH = "gregtech:hatch";
    public static final String RAILCRAFT_COKE_CONTROLLER = "railcraft:coke_oven_controller";
    public static final String RAILCRAFT_BLAST_CONTROLLER = "railcraft:blast_furnace_controller";
    public static final String RAILCRAFT_TANK_CONTROLLER = "railcraft:water_tank_controller";
    public static final String RAILCRAFT_BRICK = "railcraft:railcraft_brick";
    public static final String RAILCRAFT_HATCH = "railcraft:hatch";
    public static final String TINKERS_CONTROLLER = "tconstruct:smeltery_controller";
    public static final String TINKERS_FUEL_TANK = "tconstruct:seared_tank";
    public static final String TINKERS_DRAIN = "tconstruct:seared_drain";
    public static final String TINKERS_CASING = "tconstruct:seared_brick";
    public static final String TINKERS_HATCH = "tconstruct:seared_glass";

    public static final Set<String> GT_HATCH_ACCEPTED = Set.of(GT_CASING, GT_HATCH);
    public static final Set<String> RAILCRAFT_HATCH_ACCEPTED = Set.of(RAILCRAFT_BRICK, RAILCRAFT_HATCH);

    private static final Map<String, StructureTemplate> FIXED;
    static {
        TreeMap<String, StructureTemplate> m = new TreeMap<>();
        m.put(GT_EBF, ebf());
        m.put(GT_VACUUM_FREEZER, freezer());
        m.put(RAILCRAFT_COKE_OVEN, rail(RAILCRAFT_COKE_OVEN, "Railcraft Coke Oven", RAILCRAFT_COKE_CONTROLLER, 3));
        m.put(RAILCRAFT_BLAST_FURNACE, rail(RAILCRAFT_BLAST_FURNACE, "Railcraft Blast Furnace", RAILCRAFT_BLAST_CONTROLLER, 4));
        m.put(RAILCRAFT_WATER_TANK, rail(RAILCRAFT_WATER_TANK, "Railcraft Water Tank", RAILCRAFT_TANK_CONTROLLER, 3));
        FIXED = Collections.unmodifiableMap(m);
    }
    private BuiltinTemplates() { }
    public static Set<String> supportedMods() { return StructureTemplate.KNOWN_REQUIRED_MODS; }
    public static StructureTemplate variableSmeltery() {
        return StructureTemplate.variable(TINKERS_SMELTERY, StructureFamily.TINKERS, "Tinkers Smeltery");
    }
    public static List<StructureTemplate> fixedTemplates() { return List.copyOf(FIXED.values()); }
    public static List<StructureTemplate> templates() {
        TreeMap<String, StructureTemplate> all = new TreeMap<>(FIXED);
        all.put(TINKERS_SMELTERY, variableSmeltery());
        return List.copyOf(all.values());
    }
    public static Map<String, String> machineAliases() {
        LinkedHashMap<String, String> aliases = new LinkedHashMap<>();
        for (String id : List.of(GT_EBF, GT_VACUUM_FREEZER, RAILCRAFT_COKE_OVEN, RAILCRAFT_BLAST_FURNACE, RAILCRAFT_WATER_TANK, TINKERS_SMELTERY))
            aliases.put(id, id);
        return Collections.unmodifiableMap(aliases);
    }
    public static StructureRuleSet tinkersRuleSet() {
        return new StructureRuleSet("tconstruct.smeltery.variable", 3, 7, 2, 3,
                Set.of(TINKERS_CONTROLLER), Set.of(TINKERS_FUEL_TANK), Set.of(TINKERS_DRAIN),
                Set.of(TINKERS_CASING), Set.of(TINKERS_HATCH), false);
    }
    private static StructurePart part(StructureRole role, boolean required, String... accepted) {
        return new StructurePart(role, required, Set.of(accepted));
    }
    private static StructureTemplate fixed(String id, StructureFamily family, String display,
            TreeMap<GridPos, StructurePart> parts, GridPos controller, String... mods) {
        GridPos first = parts.firstKey();
        int minX = first.x(), minY = first.y(), minZ = first.z();
        int maxX = first.x(), maxY = first.y(), maxZ = first.z();
        for (GridPos p : parts.keySet()) {
            minX = Math.min(minX, p.x()); minY = Math.min(minY, p.y()); minZ = Math.min(minZ, p.z());
            maxX = Math.max(maxX, p.x()); maxY = Math.max(maxY, p.y()); maxZ = Math.max(maxZ, p.z());
        }
        GridPos boundsMin = new GridPos(minX, minY, minZ);
        GridPos boundsSize = new GridPos(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1);
        LinkedHashMap<GridPos, StructurePart> ordered = new LinkedHashMap<>(parts);
        StructureSpec spec = new StructureSpec(id, display, boundsSize, Collections.unmodifiableMap(ordered),
                Optional.of(controller), new Pivot(controller), false, Set.of(mods));
        StructurePose pose = new StructurePose(controller, new Pivot(controller), boundsMin, boundsSize,
                Face.SOUTH, Face.UP, true, false);
        return StructureTemplate.fixed(id, family, display, spec, pose);
    }
    private static StructureTemplate ebf() {
        TreeMap<GridPos, StructurePart> parts = new TreeMap<>(StructureTemplate.GRID_ORDER);
        for (int y = 0; y <= 3; y++) for (int z = 0; z <= 2; z++) for (int x = -1; x <= 1; x++) {
            if (x == 0 && z == 1 && (y == 0 || y == 3)) continue;
            GridPos p = new GridPos(x, y, z);
            StructurePart part;
            if (x == 0 && y == 0 && z == 0) part = part(StructureRole.CONTROLLER, true, GT_EBF_CONTROLLER);
            else if (x == 0 && z == 1 && (y == 1 || y == 2)) part = part(StructureRole.COIL, true, GT_COIL);
            else if (y == 1 && z == 0 && Math.abs(x) == 1) part = part(StructureRole.HATCH, true, GT_CASING, GT_HATCH);
            else if (y == 1 && z == 2 && Math.abs(x) == 1) part = part(StructureRole.HATCH, false, GT_CASING, GT_HATCH);
            else part = part(StructureRole.CASING, true, GT_CASING, GT_HATCH);
            parts.put(p, part);
        }
        return fixed(GT_EBF, StructureFamily.GT, "GregTech Electric Blast Furnace", parts, new GridPos(0, 0, 0), "gregtech");
    }
    private static StructureTemplate freezer() {
        TreeMap<GridPos, StructurePart> parts = new TreeMap<>(StructureTemplate.GRID_ORDER);
        for (int y = -1; y <= 1; y++) for (int z = 0; z <= 2; z++) for (int x = -1; x <= 1; x++) {
            if (x == 0 && y == 0 && z == 1) continue;
            GridPos p = new GridPos(x, y, z);
            StructurePart part;
            if (x == 0 && y == 0 && z == 0) part = part(StructureRole.CONTROLLER, true, GT_FREEZER_CONTROLLER);
            else if (y == 0 && z == 0 && Math.abs(x) == 1) part = part(StructureRole.HATCH, true, GT_CASING, GT_HATCH);
            else if (y == 0 && z == 2 && Math.abs(x) == 1) part = part(StructureRole.HATCH, false, GT_CASING, GT_HATCH);
            else part = part(StructureRole.CASING, true, GT_CASING, GT_HATCH);
            parts.put(p, part);
        }
        return fixed(GT_VACUUM_FREEZER, StructureFamily.GT, "GregTech Vacuum Freezer", parts, new GridPos(0, 0, 0), "gregtech");
    }
    private static StructureTemplate rail(String id, String display, String controller, int height) {
        TreeMap<GridPos, StructurePart> parts = new TreeMap<>(StructureTemplate.GRID_ORDER);
        for (int y = 0; y < height; y++) for (int z = -1; z <= 1; z++) for (int x = -1; x <= 1; x++) {
            GridPos p = new GridPos(x, y, z);
            StructurePart part;
            if (x == 0 && y == 1 && z == -1) part = part(StructureRole.CONTROLLER, true, controller);
            else if (y == 1 && z == -1 && Math.abs(x) == 1) part = part(StructureRole.HATCH, true, RAILCRAFT_BRICK, RAILCRAFT_HATCH);
            else if (y == 1 && z == 1 && Math.abs(x) == 1) part = part(StructureRole.HATCH, false, RAILCRAFT_BRICK, RAILCRAFT_HATCH);
            else part = part(StructureRole.CASING, true, RAILCRAFT_BRICK, RAILCRAFT_HATCH);
            parts.put(p, part);
        }
        return fixed(id, StructureFamily.RAILCRAFT, display, parts, new GridPos(0, 1, -1), "railcraft");
    }
}
