package com.gtnhrts.world;

import com.gtnhrts.client.RtsI18n;

import java.lang.reflect.Method;
import java.util.Locale;

/** Optional Ender IO 1.7.10 machines. Slot numbers are tile inventory indices, never window IDs. */
public enum EnderIoMachine {
    ALLOY("alloy_smelter", "alloy", "AlloySmelter", "Alloy", "AlloySmelter", 3, 3, 1, 20),
    SAG("sag_mill", "crusher", "Crusher", "Crusher", "SagMill", 1, 2, 4, 20),
    SLICE("slice_and_splice", "slicensplice", "SliceAndSplice", "SliceAndSplice", "SliceAndSplice", 6, 8, 1, 80);

    public final String id, tileClass, containerClass, managerClass, block;
    public final int inputs, firstOutput, outputs, basePower;
    private final String handler, overlay;
    private static final String POWER = "enderio:rf_per_tick=";

    EnderIoMachine(String key, String pkg, String type, String manager, String name,
                   int inputs, int firstOutput, int outputs, int basePower) {
        id = "enderio:" + key;
        String prefix = "crazypants.enderio.machine." + pkg + ".";
        tileClass = prefix + "Tile" + type;
        containerClass = prefix + "Container" + type;
        managerClass = prefix + manager + "RecipeManager";
        block = "EnderIO:block" + name;
        handler = "crazypants.enderio.nei." + name.toLowerCase(Locale.ROOT) + "recipehandler";
        overlay = "enderio" + name.toLowerCase(Locale.ROOT);
        this.inputs = inputs;
        this.firstOutput = firstOutput;
        this.outputs = outputs;
        this.basePower = basePower;
    }

    public static EnderIoMachine forId(String id) {
        for (var machine : values()) if (machine.id.equals(id)) return machine;
        return null;
    }

    public static EnderIoMachine forNei(String lowerClassName, String lowerOverlay) {
        for (var machine : values())
            if (machine.handler.equals(lowerClassName) || machine.overlay.equals(lowerOverlay)) return machine;
        return null;
    }

    public static EnderIoMachine forTile(Object tile) {
        if (tile == null || !tile.getClass().getName().startsWith("crazypants.enderio.")) return null;
        for (var machine : values()) if (machine.tileClass.equals(tile.getClass().getName())) return machine;
        return null;
    }

    public static WorldStation inspect(BlockPos3 pos, Object tile) {
        var machine = forTile(tile);
        if (machine == null) return null;
        Object rate = invoke(tile, ACCESS.get(tile.getClass()).power);
        int power = rate instanceof Number n && n.intValue() > 0 ? n.intValue() : machine.basePower;
        return machine.station(pos, power, !"FURNACE".equals(machine.mode(tile)));
    }

    public WorldStation station(BlockPos3 pos, int power, boolean alloyEnabled) {
        var station = new WorldStation(pos, StationType.ENDER_IO, id, RtsI18n.machineName(id), 0, -1, -1)
                .withExtraTag(POWER + Math.max(1, power));
        return this == ALLOY && !alloyEnabled ? station.withExtraTag("enderio:furnace_only") : station;
    }

    public int power(WorldStation station) {
        if (station != null && station.type == StationType.ENDER_IO && id.equals(station.machineId)) {
            for (var tag : station.extraMachineIds) if (tag != null && tag.startsWith(POWER)) {
                try { return Math.max(1, Integer.parseInt(tag.substring(POWER.length()))); }
                catch (NumberFormatException ignored) { break; }
            }
        }
        return basePower;
    }

    public String mode(Object tile) {
        if (this != ALLOY || forTile(tile) != ALLOY) return "";
        Object mode = invoke(tile, ACCESS.get(tile.getClass()).mode);
        return mode instanceof Enum<?> value ? value.name() : "";
    }

    public static boolean active(Object tile) {
        return forTile(tile) != null && Boolean.TRUE.equals(invoke(tile, ACCESS.get(tile.getClass()).active));
    }

    private record Access(Method active, Method power, Method mode) {}
    private static final ClassValue<Access> ACCESS = new ClassValue<>() {
        @Override protected Access computeValue(Class<?> type) {
            return new Access(method(type, "isActive"), method(type, "getPowerUsePerTick"), method(type, "getMode"));
        }
    };

    private static Method method(Class<?> type, String name) {
        try { return type.getMethod(name); }
        catch (ReflectiveOperationException | LinkageError ignored) { return null; }
    }

    private static Object invoke(Object obj, Method method) {
        if (method == null) return null;
        try { return method.invoke(obj); }
        catch (ReflectiveOperationException | LinkageError ignored) { return null; }
    }
}
