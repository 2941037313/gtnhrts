package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineReading;
import com.gtnhrts.rts.automation.recipe.gt.GtMachineGroupTable;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.Set;

/**
 * Conservative read-only reflective probe for an already-loaded world tile. No MC class is
 * linked at compile time and no state-changing method is called. Only a confirmed live tier
 * plus machine identity is exposed; fields that are not safely readable stay unknown.
 *
 * <p>The GT/IC2 reflection targets are best-effort and not client-verified for P054. In
 * particular structure, maintenance, power, heat and slot counts remain unknown unless the
 * small read-only probes below actually succeed, so real stations usually stay UNVERIFIED.</p>
 */
public final class McMachineProbe implements MachineProbe {

    private static final Class<?>[] NO_PARAMS = new Class<?>[0];
    private static final Class<?>[] THREE_INTS = {int.class, int.class, int.class};
    private static final Class<?>[] TWO_INTS = {int.class, int.class};

    private final Object world;

    public McMachineProbe(Object world) {
        if (world == null) {
            throw new IllegalArgumentException("world must not be null");
        }
        this.world = world;
    }

    @Override
    public ProbeResult probe(BlockPos pos) {
        if (pos == null) {
            throw new IllegalArgumentException("pos must not be null");
        }
        try {
            Object provider = call(world, "getChunkProvider", NO_PARAMS);
            if (provider == null) {
                return ProbeResult.failed(pos, "chunk_provider_unavailable");
            }
            Object loaded = call(provider, "chunkExists", TWO_INTS, pos.x() >> 4, pos.z() >> 4);
            if (!(loaded instanceof Boolean)) {
                return ProbeResult.failed(pos, "chunk_state_unavailable");
            }
            if (!((Boolean) loaded).booleanValue()) {
                return ProbeResult.failed(pos, "not_loaded");
            }
            Object tile = call(world, "getTileEntity", THREE_INTS, pos.x(), pos.y(), pos.z());
            if (tile == null) {
                return ProbeResult.failed(pos, "no_tile");
            }
            String className = tile.getClass().getName();
            if (className.startsWith("gregtech.")) {
                return readGregTech(tile, pos);
            }
            if (className.startsWith("ic2.")) {
                return readIc2(tile, pos);
            }
            return ProbeResult.failed(pos, "unsupported_tile");
        } catch (Throwable failure) {
            return ProbeResult.failed(pos, "probe_exception");
        }
    }

    private ProbeResult readGregTech(Object tile, BlockPos pos) {
        try {
            Object meta = call(tile, "getMetaTileEntity", NO_PARAMS);
            if (meta == null) {
                return ProbeResult.failed(pos, "gt_meta_unavailable");
            }
            String machineId = gtMachineId(meta);
            if (machineId == null) {
                return ProbeResult.failed(pos, "unregistered_machine");
            }
            MachineCatalogEntry entry = MachineCatalogTable.catalog().byId(machineId).orElse(null);
            if (entry == null) {
                return ProbeResult.failed(pos, "unregistered_machine");
            }
            Integer tier = readInt(meta, "mTier");
            if (tier == null) {
                tier = optionalIntCall(meta, "getTier");
            }
            if (tier == null) {
                return ProbeResult.failed(pos, "tier_unavailable");
            }
            MachineReading.Builder reading = MachineReading.builder().tier(tier);
            if (!entry.requiresStructure()) {
                reading.structure(TriState.YES);
                reading.maintenance(entry.maintenanceMode()
                        == MachineCatalogEntry.MaintenanceMode.NONE ? TriState.NO : TriState.UNKNOWN);
            } else {
                reading.structure(TriState.UNKNOWN);
                reading.maintenance(TriState.UNKNOWN);
            }
            reading.powered(entry.powerKind() == MachinePowerKind.NONE
                    ? TriState.YES : TriState.UNKNOWN);
            Boolean active = optionalBoolCall(tile, "isActive");
            if (active == null) {
                active = optionalBoolCall(meta, "isActive");
            }
            reading.active(active == null ? TriState.UNKNOWN
                    : (active.booleanValue() ? TriState.YES : TriState.NO));
            if (entry.spec().cleanroomCapable()) {
                try {
                    Object cleanroom = call(meta, "getCleanroom", NO_PARAMS);
                    reading.cleanroom(cleanroom == null ? TriState.NO : TriState.YES);
                } catch (Throwable unreadable) {
                    reading.cleanroom(TriState.UNKNOWN);
                }
            } else {
                reading.cleanroom(TriState.NO);
            }
            if (entry.spec().circuitCapable()) {
                readCircuits(meta, reading);
            }
            Integer itemIn = readInt(meta, "mInputSlotCount");
            if (itemIn != null) {
                reading.itemInSlots(itemIn);
            }
            Object outputs = readField(meta, "mOutputItems");
            if (outputs != null && outputs.getClass().isArray()) {
                reading.itemOutSlots(Array.getLength(outputs));
            }
            // Heat, fluid counts, maintenance hatch state and live power capacity are not
            // inferred from unrelated fields; they stay null/UNKNOWN unless read below.
            if (entry.powerKind() == MachinePowerKind.ELECTRIC) {
                readPower(meta, reading);
            }
            return ProbeResult.of(pos, machineId, reading.build());
        } catch (Throwable failure) {
            return ProbeResult.failed(pos, "gt_probe_failed");
        }
    }

    private void readPower(Object meta, MachineReading.Builder reading) {
        // Only expose a tri-state when both an enable/working signal is readable as boolean and
        // a positive input-voltage capacity can be confirmed. A zero EU buffer is not used.
        try {
            Object allowed = call(meta, "isAllowedToWork", NO_PARAMS);
            if (!(allowed instanceof Boolean)) {
                return;
            }
            if (!((Boolean) allowed).booleanValue()) {
                // A readable false is reported, but unknown capacity still prevents CONFIRMED.
                reading.powered(TriState.NO);
                return;
            }
            Object capacity = readField(meta, "mMaxEUInput");
            if (!(capacity instanceof Number)) {
                capacity = call(meta, "getMaxInputVoltage", NO_PARAMS);
            }
            if (capacity instanceof Number && ((Number) capacity).longValue() > 0L) {
                reading.powered(TriState.YES);
            }
        } catch (Throwable ignored) {
            // Conservative: absent/unsafe power evidence leaves the tri-state unknown.
        }
    }

    private void readCircuits(Object meta, MachineReading.Builder reading) {
        try {
            Object rawSlot = call(meta, "getCircuitSlot", NO_PARAMS);
            if (!(rawSlot instanceof Number)) {
                return;
            }
            int slot = ((Number) rawSlot).intValue();
            if (slot < 0) {
                reading.circuits(Set.of());
                return;
            }
            Object inventory = readField(meta, "mInventory");
            if (inventory == null || !inventory.getClass().isArray() || slot >= Array.getLength(inventory)) {
                return;
            }
            Object stack = Array.get(inventory, slot);
            if (stack == null) {
                reading.circuits(Set.of());
                return;
            }
            Integer config = optionalIntCall(stack, "getItemDamage");
            if (config != null) {
                reading.circuits(Set.of(config));
            }
        } catch (Throwable ignored) {
            // Unknown circuit slot is left null.
        }
    }

    private static String gtMachineId(Object meta) {
        Object map;
        try {
            map = call(meta, "getRecipeMap", NO_PARAMS);
        } catch (Throwable failure) {
            return null;
        }
        if (map == null) {
            return null;
        }
        Object rawName = readField(map, "unlocalizedName");
        if (!(rawName instanceof String)) {
            return null;
        }
        String name = (String) rawName;
        String key = name.startsWith("gt.recipe.") ? name.substring("gt.recipe.".length()) : name;
        Optional<GtMachineGroupTable.Entry> found = GtMachineGroupTable.find(key);
        if (found.isEmpty() || found.get().machineIds().isEmpty()) {
            return null;
        }
        return found.get().machineIds().get(0);
    }

    private ProbeResult readIc2(Object tile, BlockPos pos) {
        String simple = tile.getClass().getSimpleName();
        String id;
        switch (simple) {
            case "TileEntityMacerator":
                id = "ic2.macerator";
                break;
            case "TileEntityCompressor":
                id = "ic2.compressor";
                break;
            case "TileEntityExtractor":
                id = "ic2.extractor";
                break;
            case "TileEntityOreWasher":
                id = "ic2.ore_washer";
                break;
            case "TileEntityCentrifuge":
                id = "ic2.centrifuge";
                break;
            case "TileEntityMetalFormer":
                id = "ic2.metal_former";
                break;
            case "TileEntityBlockCutter":
                id = "ic2.block_cutter";
                break;
            default:
                return ProbeResult.failed(pos, "unsupported_ic2_tile");
        }
        Integer tier = readInt(tile, "tier");
        if (tier == null) {
            tier = optionalIntCall(tile, "getTier");
        }
        if (tier == null) {
            return ProbeResult.failed(pos, "tier_unavailable");
        }
        Boolean active = optionalBoolCall(tile, "isActive");
        MachineReading.Builder reading = MachineReading.builder().tier(tier)
                .powered(TriState.UNKNOWN)
                .active(active == null ? TriState.UNKNOWN
                        : (active.booleanValue() ? TriState.YES : TriState.NO));
        if (MachineCatalogTable.catalog().byId(id).isPresent()) {
            return ProbeResult.of(pos, id, reading.build());
        }
        return ProbeResult.failed(pos, "unregistered_machine");
    }

    private static Object call(Object target, String name, Class<?>[] parameterTypes,
            Object... arguments) throws Throwable {
        Method method = findMethod(target.getClass(), name, parameterTypes);
        if (method == null) {
            throw new NoSuchMethodException(name);
        }
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            throw cause == null ? failure : cause;
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>[] parameterTypes)
            throws Throwable {
        try {
            Method method = type.getMethod(name, parameterTypes);
            try {
                method.setAccessible(true);
            } catch (Throwable ignored) {
                // Public methods do not require a setAccessible override.
            }
            return method;
        } catch (NoSuchMethodException ignored) {
            // Fall through to declared methods on the hierarchy.
        }
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, parameterTypes);
                try {
                    method.setAccessible(true);
                } catch (Throwable denied) {
                    return null;
                }
                return method;
            } catch (NoSuchMethodException ignored) {
                // Continue walking up the hierarchy.
            }
        }
        return null;
    }

    private static Object readField(Object target, String name) {
        for (Class<?> current = target.getClass(); current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                try {
                    field.setAccessible(true);
                } catch (Throwable denied) {
                    return null;
                }
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // Continue walking up the hierarchy.
            } catch (Throwable failure) {
                return null;
            }
        }
        return null;
    }

    private static Integer readInt(Object target, String name) {
        try {
            Object value = readField(target, name);
            return value instanceof Number ? Integer.valueOf(((Number) value).intValue()) : null;
        } catch (Throwable failure) {
            return null;
        }
    }

    private static Integer optionalIntCall(Object target, String name) {
        try {
            Object value = call(target, name, NO_PARAMS);
            return value instanceof Number ? Integer.valueOf(((Number) value).intValue()) : null;
        } catch (Throwable failure) {
            return null;
        }
    }

    private static Boolean optionalBoolCall(Object target, String name) {
        try {
            Object value = call(target, name, NO_PARAMS);
            return value instanceof Boolean ? (Boolean) value : null;
        } catch (Throwable failure) {
            return null;
        }
    }
}
