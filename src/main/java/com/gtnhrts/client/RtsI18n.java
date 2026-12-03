package com.gtnhrts.client;

import com.gtnhrts.baritone.BaritoneEngine;
import net.minecraft.util.StatCollector;

import java.util.IllegalFormatException;
import java.util.Locale;

/**
 * Safe client/headless i18n helper backed by MC 1.7.10 {@link StatCollector}.
 *
 * <p>Resolves keys from {@code assets/gtnhrts/lang/*.lang} and official GTNH lang files
 * ({@code GregTech[gregtech]}, {@code Tinkers' Construct[tinker]}, {@code gtneioreplugin})
 * while gracefully falling back to English strings during headless JUnit 5 tests.</p>
 */
public final class RtsI18n {
    private RtsI18n() {}

    public static String tr(String key, String fallback) {
        if (key == null || key.isEmpty()) return fallback != null ? fallback : "";
        try {
            if (StatCollector.canTranslate(key)) {
                String v = StatCollector.translateToLocal(key);
                if (v != null && !v.isEmpty() && !v.equals(key)) {
                    return v;
                }
            }
        } catch (Throwable ignored) {}
        return fallback != null ? fallback : key;
    }

    public static String trf(String key, String fallbackFmt, Object... args) {
        String fmt = tr(key, fallbackFmt);
        if (args == null || args.length == 0) return fmt;
        try {
            return String.format(fmt, args);
        } catch (IllegalFormatException e) {
            try {
                return String.format(fallbackFmt, args);
            } catch (IllegalFormatException ignored) {
                return fmt;
            }
        }
    }

    /**
     * Resolves a canonical machine/recipe-map ID (e.g. {@code gt.recipe.arcfurnace}, {@code tconstruct:smeltery},
     * {@code vanilla:crafting_table}) to its GTNH official localized display name.
     */
    public static String machineName(String machineId) {
        if (machineId == null || machineId.isEmpty()) return tr("gtnhrts.station.machine", "Machine");
        // 1. Official GTNH / GregTech / Mod lang key directly (e.g. gt.recipe.arcfurnace -> 电弧炉)
        String direct = tr(machineId, null);
        if (direct != null && !direct.equals(machineId)) {
            return direct;
        }
        // 2. Our mod's canonical station/machine map
        String key = "gtnhrts.machine." + machineId;
        String mapped = tr(key, null);
        if (mapped != null && !mapped.equals(key)) {
            return mapped;
        }
        return machineId;
    }

    /** Resolves common GTNH dimension names to their official localized names when available. */
    public static String dimensionName(String dimName) {
        if (dimName == null || dimName.isEmpty()) return tr("gtnhrts.dim.overworld", "Overworld");
        String norm = dimName.trim().toLowerCase(Locale.ROOT).replace(" ", "_").replace("-", "_");
        String key = "gtnhrts.dim." + norm;
        String mapped = tr(key, null);
        if (mapped != null && !mapped.equals(key)) {
            return mapped;
        }
        return dimName;
    }

    /** Localizes Baritone engine state names for the HUD. */
    public static String baritoneState(BaritoneEngine.State state) {
        if (state == null) return tr("gtnhrts.baritone.state.idle", "Idle");
        switch (state) {
            case CALCULATING:
                return tr("gtnhrts.baritone.state.calculating", "Calculating");
            case PATHING:
                return tr("gtnhrts.baritone.state.following", "Following");
            case ARRIVED:
                return tr("gtnhrts.baritone.state.arrived", "Arrived");
            case FAILED:
                return tr("gtnhrts.baritone.state.failed", "Failed");
            case IDLE:
            default:
                return tr("gtnhrts.baritone.state.idle", "Idle");
        }
    }
}
