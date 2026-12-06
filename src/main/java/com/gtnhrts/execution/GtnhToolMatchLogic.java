package com.gtnhrts.execution;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java (zero Minecraft runtime dependency) tool-matching, AoE-filtering, over-speed detection,
 * and top-down surgical demolition ordering logic.
 *
 * <p>Used at runtime by {@link GtnhToolMatcher} and {@link com.gtnhrts.projection.DemolitionManager},
 * and verified directly by headless JUnit tests.</p>
 */
public final class GtnhToolMatchLogic {
    public static final int SLOT_NONE = -1;
    public static final int SLOT_REJECTED_ONLY_AOE = -2;
    public static final int SLOT_UNBREAKABLE = -3;

    /** Threshold above which a block breaks in <= 3 ticks and MUST use strict single-packet targeted breaking. */
    public static final float INSTANT_BREAK_GUARD_THRESHOLD = 0.35F;

    /** Standard vanilla player mainInventory count (0..8 hotbar + 9..35 backpack), excluding Backhand offhand slot 36+. */
    public static final int STANDARD_MAIN_INVENTORY_SIZE = 36;

    private GtnhToolMatchLogic() {}

    /**
     * Clamps {@code player.inventory.mainInventory.length} to standard 0..35 swappable slots so GTNH Backhand's
     * offhand slot (index 36) is never matched and silently rejected by {@code swapMainInventoryToHotbar}.
     */
    public static int sanitizeMainInventoryScanLength(int rawLength) {
        return Math.max(0, Math.min(STANDARD_MAIN_INVENTORY_SIZE, rawLength));
    }

    /**
     * Returns true when multi-tick surgical mining must drive {@code playerController.clickBlock / onPlayerDamageBlock}
     * directly instead of relying on {@code keyBindAttack} + {@code entityRenderer.getMouseOver} (which MC 1.7.10 skips
     * whenever a GUI like 3D Builder is open, an external RTS camera entity is active, or the game window lacks focus).
     */
    public static boolean shouldUseDirectControllerBreaking(boolean hasOpenScreen,
                                                            boolean usingExternalCamera,
                                                            boolean windowFocused) {
        return hasOpenScreen || usingExternalCamera || !windowFocused;
    }

    /** Pure headless-testable block harvest requirement descriptor. */
    public static final class BlockRequirement {
        public final String requiredToolClass;
        public final int requiredHarvestLevel;
        public final String harvestLevelName;
        public final boolean unbreakable;
        public final boolean specialGtOrModTool;
        public final boolean requiresToolToDrop;

        public BlockRequirement(String requiredToolClass,
                                int requiredHarvestLevel,
                                String harvestLevelName,
                                boolean unbreakable,
                                boolean specialGtOrModTool,
                                boolean requiresToolToDrop) {
            this.requiredToolClass = requiredToolClass != null ? requiredToolClass.toLowerCase(Locale.ROOT) : "";
            this.requiredHarvestLevel = requiredHarvestLevel;
            this.harvestLevelName = harvestLevelName != null ? harvestLevelName : "";
            this.unbreakable = unbreakable;
            this.specialGtOrModTool = specialGtOrModTool;
            this.requiresToolToDrop = requiresToolToDrop;
        }

        public String describe() {
            if (unbreakable) return RtsI18n.zhEn("不可破坏方块", "Unbreakable block");
            String tool = requiredToolClass.isEmpty() ? RtsI18n.zhEn("任意工具/空手", "Any tool / bare hand") : requiredToolClass;
            if (requiredHarvestLevel >= 0) {
                String lvl = harvestLevelName.isEmpty()
                        ? (RtsI18n.zhEn("等级 ", "Tier ") + requiredHarvestLevel)
                        : (RtsI18n.zhEn("等级 ", "Tier ") + requiredHarvestLevel + " (" + harvestLevelName + ")");
                return tool + " [" + lvl + "]";
            }
            return tool;
        }
    }

    /** Pure headless-testable candidate tool descriptor for deterministic tool selection. */
    public static final class ToolCandidate {
        public final int slotIndex;
        public final Set<String> toolClasses;
        public final int harvestLevelForReq;
        public final boolean canHarvestBlock;
        public final boolean effective;
        public final float digSpeed;
        public final float relHardness;
        public final boolean aoeTool;
        public final boolean usable;

        public ToolCandidate(int slotIndex,
                             Set<String> toolClasses,
                             int harvestLevelForReq,
                             boolean canHarvestBlock,
                             boolean effective,
                             float digSpeed,
                             float relHardness,
                             boolean aoeTool,
                             boolean usable) {
            this.slotIndex = slotIndex;
            this.toolClasses = toolClasses != null ? toolClasses : Collections.emptySet();
            this.harvestLevelForReq = harvestLevelForReq;
            this.canHarvestBlock = canHarvestBlock;
            this.effective = effective;
            this.digSpeed = digSpeed;
            this.relHardness = relHardness;
            this.aoeTool = aoeTool;
            this.usable = usable;
        }
    }

    /** Selection outcome including exact slot, safety flags, and human-readable diagnostic reason. */
    public static final class MatchResult {
        public final int slot;
        public final BlockRequirement requirement;
        public final boolean matchedExactToolAndLevel;
        public final boolean instantBreakRisk;
        public final boolean onlyAoEAvailable;
        public final float estimatedRelHardness;
        public final String diagnostic;

        public MatchResult(int slot,
                           BlockRequirement requirement,
                           boolean matchedExactToolAndLevel,
                           boolean instantBreakRisk,
                           boolean onlyAoEAvailable,
                           float estimatedRelHardness,
                           String diagnostic) {
            this.slot = slot;
            this.requirement = requirement;
            this.matchedExactToolAndLevel = matchedExactToolAndLevel;
            this.instantBreakRisk = instantBreakRisk;
            this.onlyAoEAvailable = onlyAoEAvailable;
            this.estimatedRelHardness = estimatedRelHardness;
            this.diagnostic = diagnostic != null ? diagnostic : "";
        }
    }

    /**
     * Strictly matches required tool class &amp; harvest level, rejects AoE 3x3 tools when {@code avoidAoE == true},
     * and flags {@code instantBreakRisk} whenever {@code relHardness >= INSTANT_BREAK_GUARD_THRESHOLD}.
     */
    public static MatchResult selectBestTool(BlockRequirement req,
                                             List<ToolCandidate> candidates,
                                             boolean avoidAoE,
                                             float bareHandRelHardness) {
        if (req == null || req.unbreakable) {
            return new MatchResult(SLOT_UNBREAKABLE, req, false, false, false, 0.0F,
                    RtsI18n.zhEn("不可破坏方块", "Unbreakable block"));
        }
        ToolCandidate bestSafe = null;
        double bestSafeScore = -1e9;
        ToolCandidate bestAoE = null;
        double bestAoEScore = -1e9;

        if (candidates != null) {
            for (ToolCandidate c : candidates) {
                if (c == null || !c.usable) continue;
                boolean classMatch = req.requiredToolClass.isEmpty()
                        || c.toolClasses.contains(req.requiredToolClass)
                        || c.effective;
                boolean levelMatch = req.requiredHarvestLevel < 0
                        || (c.canHarvestBlock && c.harvestLevelForReq >= req.requiredHarvestLevel);

                if (req.specialGtOrModTool && !c.toolClasses.contains(req.requiredToolClass)) {
                    continue;
                }
                if (req.requiresToolToDrop && (!levelMatch || (!req.requiredToolClass.isEmpty() && !classMatch))) {
                    continue;
                }
                // On fragile blocks that drop by bare hand (!requiresToolToDrop && !specialGtOrModTool),
                // skip non-effective tools with digSpeed <= 1.05F so bare hand SLOT_NONE wins instead of wasting GT Wrench durability!
                if (!req.requiresToolToDrop && !req.specialGtOrModTool && !c.effective && c.digSpeed <= 1.05F) {
                    continue;
                }

                double score = 0.0;
                if (classMatch && !req.requiredToolClass.isEmpty()) score += 500.0;
                if (c.effective) score += 200.0;
                if (levelMatch) score += 100.0;
                score += Math.min(c.digSpeed, 40.0);
                if (c.slotIndex >= 0 && c.slotIndex < 9) score += 0.5;

                if (c.aoeTool) {
                    if (score > bestAoEScore) {
                        bestAoEScore = score;
                        bestAoE = c;
                    }
                } else {
                    if (score > bestSafeScore) {
                        bestSafeScore = score;
                        bestSafe = c;
                    }
                }
            }
        }

        if (bestSafe != null) {
            boolean instantRisk = isInstantBreakRisk(bestSafe.relHardness);
            String spd = String.format(Locale.ROOT, "%.1f", bestSafe.digSpeed);
            return new MatchResult(bestSafe.slotIndex, req, true, instantRisk, false, bestSafe.relHardness,
                    RtsI18n.zhEn(
                            "已匹配安全 1x1 工具 (槽位 " + bestSafe.slotIndex + ", speed=" + spd + ")",
                            "Matched safe 1x1 tool (slot " + bestSafe.slotIndex + ", speed=" + spd + ")"));
        }
        if (bestAoE != null) {
            if (avoidAoE) {
                return new MatchResult(SLOT_REJECTED_ONLY_AOE, req, false, true, true, bestAoE.relHardness,
                        RtsI18n.zhEn(
                                "仅持有 3x3 范围工具，已拦截防误拆周围方块（请准备 1x1 " + req.describe() + "）",
                                "Only 3x3 AoE tool carried; blocked to protect adjacent blocks (prepare 1x1 " + req.describe() + ")"));
            }
            return new MatchResult(bestAoE.slotIndex, req, true, isInstantBreakRisk(bestAoE.relHardness), false,
                    bestAoE.relHardness,
                    RtsI18n.zhEn("已选用范围工具 (槽位 " + bestAoE.slotIndex + ")",
                            "Selected AoE tool (slot " + bestAoE.slotIndex + ")"));
        }
        if (!req.requiresToolToDrop && !req.specialGtOrModTool) {
            return new MatchResult(SLOT_NONE, req, true, isInstantBreakRisk(bareHandRelHardness), false,
                    bareHandRelHardness, RtsI18n.zhEn("徒手安全拆除", "Safe bare-hand demolition"));
        }
        return new MatchResult(SLOT_NONE, req, false, false, false, bareHandRelHardness,
                RtsI18n.zhEn("缺少匹配工具: 需要 ", "Missing matching tool: requires ") + req.describe());
    }

    /** Extracts the head material ID from a Tinkers' Construct {@code #tic=<head>,<handle>...} registry key, or -1. */
    public static int parseTicHeadMaterialId(String registryId) {
        if (registryId == null) return -1;
        int idx = registryId.indexOf("#tic=");
        if (idx < 0) return -1;
        int start = idx + 5;
        int end = start;
        while (end < registryId.length()) {
            char ch = registryId.charAt(end);
            if (ch == ',' || ch == '#') break;
            end++;
        }
        if (end <= start) return -1;
        try {
            return Integer.parseInt(registryId.substring(start, end).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static boolean isInstantBreakRisk(float relHardness) {
        return relHardness >= INSTANT_BREAK_GUARD_THRESHOLD;
    }

    /**
     * Pure headless-testable special GT/mod tool-class override resolver.
     * Ensures GT5u cables always resolve to {@code "cutter"} before falling back to generic GT {@code "wrench"}.
     *
     * @return non-empty override tool class ({@code "cutter"}, {@code "wrench"}, {@code "crowbar"}) if a special
     *         mod tool is required, or {@code ""} for standard Forge/Waila tool matching.
     */
    public static String resolveSpecialToolClass(String rawToolClass,
                                                 boolean isGtTile,
                                                 boolean isGtCableTile,
                                                 String blockRegistryId) {
        String tc = rawToolClass != null ? rawToolClass.trim().toLowerCase(Locale.ROOT) : "";
        String reg = blockRegistryId != null ? blockRegistryId.toLowerCase(Locale.ROOT) : "";
        if ((isGtTile && isGtCableTile) || "cutter".equals(tc)) {
            return "cutter";
        }
        if ("crowbar".equals(tc) || reg.contains("railcraft:track")) {
            return "crowbar";
        }
        if ("wrench".equals(tc) || (isGtTile && tc.isEmpty())) {
            return "wrench";
        }
        if (reg.startsWith("ic2:") && (reg.contains("blockmachine") || reg.contains("blockelectric")
                || reg.contains("blockgenerator") || reg.contains("blockheatgenerator"))) {
            return "wrench";
        }
        return "";
    }

    /** Pure headless-testable AoE tool classifier. */
    public static boolean isAoEToolDescriptor(String registryId,
                                              String className,
                                              String displayName,
                                              int meta,
                                              String gtModeName,
                                              boolean gtMultiMode,
                                              int nbtDigAoe) {
        if (nbtDigAoe > 0) return true;
        String r = registryId != null ? registryId.toLowerCase(Locale.ROOT) : "";
        String c = className != null ? className.toLowerCase(Locale.ROOT) : "";
        String d = displayName != null ? displayName.toLowerCase(Locale.ROOT) : "";
        String m = gtModeName != null ? gtModeName.toLowerCase(Locale.ROOT) : "";

        if (c.contains("aoeharvesttool") || c.endsWith(".hammer") || c.endsWith(".excavator")
                || c.endsWith(".lumberaxe") || c.endsWith(".scythe")) {
            return true;
        }
        if (r.startsWith("tconstruct:") && (r.contains("hammer") || r.contains("excavator")
                || r.contains("lumberaxe") || r.contains("scythe"))) {
            return true;
        }
        if (r.contains("gregtech:gt.metatool")) {
            if (m.contains("3x3") || m.contains("5x5") || m.contains("aoe") || m.contains("area")) {
                return true;
            }
            if ((meta == 102 || meta == 104) && !m.contains("1x1") && (gtMultiMode || m.isEmpty())) {
                return true;
            }
        }
        if (r.contains("mininglaser") || r.contains("primalcrusher") || r.contains("infinity_pickaxe")) {
            return true;
        }
        if (d.contains("3x3") || d.contains("5x5")) {
            return true;
        }
        return false;
    }

    /** Pure headless-testable top-down + nearest demolition target selector (highest Y first, then nearest to player). */
    public static int selectNextDemolitionPositionIndex(List<BlockPos3> positions, BlockPos3 playerFeet) {
        if (positions == null || positions.isEmpty()) return -1;
        int bestIdx = -1;
        int bestY = Integer.MIN_VALUE;
        double bestDistSq = Double.MAX_VALUE;
        for (int i = 0; i < positions.size(); i++) {
            BlockPos3 p = positions.get(i);
            if (p == null) continue;
            double dSq = (playerFeet != null) ? p.distSq(playerFeet) : 0.0;
            if (bestIdx < 0 || p.y > bestY || (p.y == bestY && dSq < bestDistSq)) {
                bestIdx = i;
                bestY = p.y;
                bestDistSq = dSq;
            }
        }
        return bestIdx;
    }
}
