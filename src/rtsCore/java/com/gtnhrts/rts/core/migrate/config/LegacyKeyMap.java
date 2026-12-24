package com.gtnhrts.rts.core.migrate.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Authoritative old->new table derived read-only from legacy RtsConfig (68 fields) and
 * rts_building Config (39 fields). Keys use P008's four-segment rts.<owner>.<group>.<name> shape
 * for configurable values; secrets keep the C08/P130 names rts.ai.token/rts.ai.apiKey.
 */
public final class LegacyKeyMap {
    public enum Destination { CONFIG, SECRET, MODULE_ENABLED, PREFERENCE, UNSUPPORTED }
    public record Mapping(String oldKey, String target, Destination destination, String type,
            Object oldDefault, Object newDefault, Number min, Number max, Set<String> allowed,
            boolean restartRequired, boolean redactValue, String reason, boolean rtsBuilding) {}
    private static final Map<String, Mapping> BY_KEY = new LinkedHashMap<>();
    private static final Map<String, String> ALIASES = new LinkedHashMap<>();
    private static int rtsCount;
    private static int buildingCount;

    private static Mapping add(String category, String key, String target, Destination dest, String type,
            Object oldDefault, Object newDefault, Number min, Number max, Set<String> allowed,
            boolean restart, boolean redact, String reason, boolean building) {
        String old = category + "." + key;
        Mapping m = new Mapping(old, target, dest, type, oldDefault, newDefault, min, max, allowed, restart, redact, reason, building);
        if (BY_KEY.put(old, m) != null) throw new IllegalStateException("duplicate legacy key " + old);
        if (building) buildingCount++; else rtsCount++;
        return m;
    }
    private static Mapping cfg(String cat, String key, String target, String type, Object oldDef, Object newDef,
            Number min, Number max, Set<String> allowed, boolean restart, boolean building) {
        return add(cat, key, target, Destination.CONFIG, type, oldDef, newDef, min, max, allowed, restart, false, "", building);
    }
    private static Mapping unsupported(String cat, String key, String reason, boolean redact, boolean building) {
        return add(cat, key, null, Destination.UNSUPPORTED, "UNSUPPORTED", null, null, null, null, Set.of(), false, redact, reason, building);
    }

    static {
        // RtsConfig gameplay/scanner/execution tuning: 40 old fields not exposed as R2 v1 user config.
        for (String name : List.of("stationScanRadius", "storageScanRadius", "storageScanVerticalRadius", "useLpRequestTable",
                "defaultStorageFilterMode", "clickCooldownTicks", "machineWaitTimeoutTicks", "machineStallTimeoutTicks",
                "pathPrimaryTimeoutMs", "pathFailureTimeoutMs", "autoTakeoff", "automationCamera", "showAccessOverlay",
                "avoidBusyMachines", "recycleFluidCells", "preferFluidRemainders", "refillPartialCells", "returnFluidToTanks",
                "recoverStoredCells", "returnFluidAfterOrder", "useEmptyFluidTanks", "disposeFluidByproducts", "craftFluidCells",
                "useBulkFluidCarriers", "fluidCellReserve", "disposableFluidNames", "allowPathBreakBlocks", "allowPathPlaceBlocks",
                "allowSprint", "continueMiningWhenFull", "freeLook", "showHud", "puzzleHints", "renderPath", "toolMinDurability",
                "autoSaveManualTreePatternOnStart", "useAe2DirectPickBlock", "useStructureLibAutoBuild", "avoidAoEToolsForDemolition",
                "demolitionPostBreakCooldownTicks")) {
            unsupported("legacy", name, "tuning-not-exposed-in-r2-v1", false, false);
            alias("legacy." + name, name);
        }
        // AI: old defaults true/empty are never carried over as enabled or plaintext cfg.
        cfg("ai", "aiApiEnabled", "rts.ai.core.enabled", "BOOL", true, false, null, null, Set.of(), true, false);
        unsupported("ai", "aiApiBaseUrl", "provider-url-not-auto-migrated", true, false);
        add("ai", "aiApiKey", "rts.ai.apiKey", Destination.SECRET, "SECRET", "", "", null, null, Set.of(), false, true, "", false);
        cfg("ai", "aiModel", "rts.ai.core.model", "STRING", "gpt-4o-mini", "gpt-4o-mini", null, null, Set.of(), true, false);
        cfg("ai", "aiMaxToolRounds", "rts.ai.core.maxToolRounds", "INT", 6, 6, 1, 16, Set.of(), false, false);
        unsupported("ai", "aiSystemPromptExtra", "freeform-prompt-redacted", true, false);
        cfg("ai", "aiLocalServerEnabled", "rts.ai.core.enabled", "BOOL", true, false, null, null, Set.of(), true, false);
        cfg("ai", "aiLocalServerPort", "rts.ai.core.port", "INT", 25575, 25575, 1024, 65535, Set.of(), true, false);
        add("ai", "aiLocalServerToken", "rts.ai.token", Destination.SECRET, "SECRET", "", "", null, null, Set.of(), false, true, "", false);
        // UI/preferences: visual settings only; custom palette is intentionally unsupported.
        cfg("ui", "uiThemeId", "rts.ui.theme.mode", "STRING", "trm-dark", "dark", null, null, Set.of("trm-dark", "dark", "light", "system"), false, false);
        cfg("ui", "terminalFilter", "rts.ui.terminal.filter", "STRING", "ALL", "ALL", null, null, Set.of("ALL", "FLUID", "ITEM", "GAS", "ESSENTIA"), false, false);
        cfg("ui", "terminalSort", "rts.ui.terminal.sort", "STRING", "COUNT", "COUNT", null, null, Set.of("COUNT", "NAME", "MOD"), false, false);
        cfg("ui", "uiGlassBlurSigma", "rts.ui.glass.blurSigma", "DOUBLE", 0.75, 0.75, 0.0, 12.0, Set.of(), false, false);
        cfg("ui", "uiGlassTintStrength", "rts.ui.glass.tintStrength", "DOUBLE", 0.12, 0.12, 0.0, 1.0, Set.of(), false, false);
        cfg("ui", "uiGlassEdgeGlow", "rts.ui.glass.edgeGlow", "DOUBLE", 0.90, 0.90, 0.0, 1.5, Set.of(), false, false);
        cfg("ui", "uiGlassBloomStrength", "rts.ui.glass.bloomStrength", "DOUBLE", 0.36, 0.0, 0.0, 1.0, Set.of(), false, false);
        cfg("ui", "uiIosBlurLevel", "rts.ui.glass.iosBlurLevel", "INT", 4, 4, 0, 10, Set.of(), false, false);
        cfg("ui", "uiIosTransparency", "rts.ui.glass.transparency", "INT", 76, 76, 15, 94, Set.of(), false, false);
        cfg("ui", "uiIosFrostOnly", "rts.ui.glass.frostOnly", "BOOL", false, false, null, null, Set.of(), false, false);
        cfg("ui", "uiIslandStyle", "rts.ui.island.style", "INT", 6, 6, 0, 8, Set.of("0", "2", "6", "7", "8"), false, false);
        cfg("ui", "uiIslandRotate", "rts.ui.island.rotate", "BOOL", true, true, null, null, Set.of(), false, false);
        cfg("ui", "uiIslandShowFps", "rts.ui.island.showFps", "BOOL", true, true, null, null, Set.of(), false, false);
        cfg("ui", "uiIslandShowPing", "rts.ui.island.showPing", "BOOL", true, true, null, null, Set.of(), false, false);
        cfg("ui", "uiIslandShowClock", "rts.ui.island.showClock", "BOOL", true, true, null, null, Set.of(), false, false);
        cfg("ui", "uiShowNeiSidebars", "rts.ui.hud.neiSidebars", "BOOL", true, true, null, null, Set.of(), false, false);
        cfg("ui", "uiShowBuilderNeiSidebars", "rts.ui.hud.builderNeiSidebars", "BOOL", false, false, null, null, Set.of(), false, false);
        cfg("ui", "uiCommanderWidthPercent", "rts.ui.scale.commanderWidthPercent", "INT", 66, 66, 44, 86, Set.of(), false, false);
        unsupported("ui", "uiCustomPaletteJson", "custom-palette-unsupported", false, false);
        // rts_building: client animations/visuals/confirmation only; server tuning and progression stay reported.
        cfg("rendering", "enableUiAnimations", "rts.ui.animation.enabled", "BOOL", true, true, null, null, Set.of(), false, true);
        for (String k : List.of("useBlockGhostPreview")) cfg("rendering", k, "rts.architect.visual.blockGhostPreview", "BOOL", false, false, null, null, Set.of(), false, true);
        for (String k : List.of("usePlaceBlockGhostAnimation")) cfg("rendering", k, "rts.architect.visual.placeBlockGhostAnimation", "BOOL", true, true, null, null, Set.of(), false, true);
        for (String k : List.of("useDestroyBlockGhostAnimation")) cfg("rendering", k, "rts.architect.visual.destroyBlockGhostAnimation", "BOOL", true, true, null, null, Set.of(), false, true);
        for (String k : List.of("useWireframePreview")) cfg("rendering", k, "rts.architect.visual.wireframePreview", "BOOL", true, true, null, null, Set.of(), false, true);
        for (String k : List.of("usePlaceWireframeAnimation")) cfg("rendering", k, "rts.architect.visual.placeWireframeAnimation", "BOOL", false, false, null, null, Set.of(), false, true);
        for (String k : List.of("useDestroyWireframeAnimation")) cfg("rendering", k, "rts.architect.visual.destroyWireframeAnimation", "BOOL", false, false, null, null, Set.of(), false, true);
        for (String k : List.of("useRangeDestroySkeleton")) cfg("rendering", k, "rts.architect.visual.rangeDestroySkeleton", "BOOL", true, true, null, null, Set.of(), false, true);
        cfg("interface", "showInventoryRtsButton", "rts.architect.visual.inventoryRtsButton", "BOOL", true, true, null, null, Set.of(), false, true);
        cfg("controls", "requireKeyboardBatchConfirm", "rts.architect.confirm.keyboardBatchConfirm", "BOOL", true, true, null, null, Set.of(), false, true);
        for (String k : List.of("enableSurvivalProgression", "shareSurvivalProgressionWithTeams", "maxActionRadiusBlocks",
                "enableBlueprints", "maxBlueprintBlocks", "developerMode")) {
            unsupported("general", k, "architect-server-or-module-policy-not-auto-migrated", false, true);
        }
        for (String k : List.of("ultimineMaxBlocks", "areaMineMaxSize", "areaMineMaxVolume", "areaMineMaxWidth",
                "areaMineMaxHeight", "areaMineMaxDepth", "areaMineMaxHarvestTier", "areaDestroyMaxTargets",
                "ultimineBlocksPerTick", "dropScanRadius")) unsupported("mining", k, "architect-server-tuning-not-migrated", false, true);
        for (String k : List.of("ae2NetworkRefreshThrottle", "refinedStorageNetworkRefreshThrottle", "pageCacheMaxPlayers",
                "defaultStoragePageSize", "maxStoragePageSize")) unsupported("storage", k, "architect-server-tuning-not-migrated", false, true);
        for (String k : List.of("buildBatchBlocksPerTick", "buildBatchMaxQueuedJobs", "remoteBlockActionSoundsPerTick"))
            unsupported("placement", k, "architect-server-tuning-not-migrated", false, true);
        for (String k : List.of("maxUnitsPerTick", "maxUnitsPerSlice", "maxNanosPerTick")) unsupported("taskEngine", k, "architect-server-tuning-not-migrated", false, true);
        unsupported("interaction", "remotePovBlockReach", "architect-server-tuning-not-migrated", false, true);
        unsupported("fluid", "internalFluidCapacityBuckets", "architect-server-tuning-not-migrated", false, true);
        // Field-name aliases used by hand/Properties style legacy fragments.
        for (Mapping m : BY_KEY.values()) {
            String field = m.oldKey().substring(m.oldKey().indexOf('.') + 1);
            alias(field, m.oldKey());
        }
        alias("aiToken", "ai.aiLocalServerToken");
        alias("aiApiBaseUrl", "ai.aiApiBaseUrl");
        alias("uiGlassBloomStrength", "ui.uiGlassBloomStrength");
        alias("aiLocalServerPort", "ai.aiLocalServerPort");
        alias("rtsbuilding.common.general.enableBlueprints", "general.enableBlueprints");
        alias("rtsbuilding.client.rendering.enableUiAnimations", "rendering.enableUiAnimations");
    }
    private static void alias(String alias, String canonical) { ALIASES.putIfAbsent(alias, canonical); }

    /** Normalizes Forge B:/I:/S:/D:/F: prefixes, rtsbuilding.<domain>. prefixes and field aliases. */
    public static String normalizeKey(String raw) {
        if (raw == null) return "";
        String key = raw.trim();
        if (key.length() > 2 && key.charAt(1) == ':') key = key.substring(2).trim();
        String mapped = ALIASES.get(key);
        if (mapped != null) return mapped;
        if (key.startsWith("rtsbuilding.")) {
            String rest = key.substring("rtsbuilding.".length());
            int dot = rest.indexOf('.');
            if (dot > 0) {
                rest = rest.substring(dot + 1);
                mapped = ALIASES.get(rest);
                return mapped != null ? mapped : rest;
            }
        }
        if (key.startsWith("legacy.")) {
            String rest = key.substring("legacy.".length());
            mapped = ALIASES.get(rest);
            return mapped != null ? mapped : key;
        }
        int dot = key.lastIndexOf('.');
        if (dot > 0) {
            mapped = ALIASES.get(key.substring(dot + 1));
            if (mapped != null) return mapped;
        }
        return key;
    }
    public static Optional<Mapping> find(String rawKey) { return Optional.ofNullable(BY_KEY.get(normalizeKey(rawKey))); }
    public static List<Mapping> all() { return List.copyOf(BY_KEY.values()); }
    public static int rtsConfigCount() { return rtsCount; }
    public static int rtsBuildingCount() { return buildingCount; }
    public static int totalCount() { return BY_KEY.size(); }
    private LegacyKeyMap() {}
}
