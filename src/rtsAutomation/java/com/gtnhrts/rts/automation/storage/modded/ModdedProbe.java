package com.gtnhrts.rts.automation.storage.modded;

import java.util.*;
import java.util.function.Predicate;

/** Optional-mod probe using modLoaded + Class.forName(name,false,loader); caches capability once and never initializes classes. */
public final class ModdedProbe {
    private static final Map<ModdedKind, String> PROBE_CLASSES = Map.of(
            ModdedKind.DRAWER, "com.jaquadro.minecraft.storageDrawers.block.TileDrawer",
            ModdedKind.GT_TANK, "gregtech.common.tileentities.storage.GT_MetaTileEntity_Tank",
            ModdedKind.GT_MACHINE, "gregtech.common.tileentities.base.MetaTileEntityBase",
            ModdedKind.BACKPACK, "net.mcbackpack.Backpack");
    private final ClassLoader loader; private final Predicate<String> modLoaded; private final Map<ModdedKind, String> probeClasses;
    private final Map<ModdedKind, ModdedCapability> cache = new EnumMap<>(ModdedKind.class);
    public ModdedProbe(ClassLoader loader, Predicate<String> modLoaded) {
        this(loader, modLoaded, PROBE_CLASSES);
    }
    /** Explicit class-name table for adapters/tests; names are probe hints only and are never loaded with initialization. */
    public ModdedProbe(ClassLoader loader, Predicate<String> modLoaded, Map<ModdedKind, String> probeClasses) {
        this.loader = Objects.requireNonNull(loader, "loader"); this.modLoaded = Objects.requireNonNull(modLoaded, "modLoaded");
        this.probeClasses = Map.copyOf(Objects.requireNonNull(probeClasses, "probeClasses"));
    }
    public synchronized ModdedCapability probe(ModdedKind kind) {
        Objects.requireNonNull(kind, "kind"); return cache.computeIfAbsent(kind, this::detect);
    }
    public boolean classPresent(String className) {
        if (className == null || !className.matches("[A-Za-z_$][A-Za-z0-9_$.]{0,255}")) return false;
        try { Class.forName(className, false, loader); return true; } catch (Throwable unavailable) { return false; }
    }
    private ModdedCapability detect(ModdedKind kind) {
        String mod = kind.modId(); if (mod == null) return new ModdedCapability(kind, ModdedCapability.Availability.AVAILABLE, "available");
        try {
            if (!modLoaded.test(mod)) return new ModdedCapability(kind, ModdedCapability.Availability.MISSING_MOD, "missingMod:" + mod);
        } catch (Throwable denied) {
            return new ModdedCapability(kind, ModdedCapability.Availability.INCOMPATIBLE, "incompatible:" + kind.providerId());
        }
        String className = probeClasses.get(kind);
        if (className == null) return new ModdedCapability(kind, ModdedCapability.Availability.MISSING_MOD, "missingMod:" + mod);
        try { Class.forName(className, false, loader); return new ModdedCapability(kind, ModdedCapability.Availability.AVAILABLE, "available"); }
        catch (ClassNotFoundException absent) { return new ModdedCapability(kind, ModdedCapability.Availability.MISSING_MOD, "missingMod:" + mod); }
        catch (Throwable denied) { return new ModdedCapability(kind, ModdedCapability.Availability.INCOMPATIBLE, "incompatible:" + kind.providerId()); }
    }
}
