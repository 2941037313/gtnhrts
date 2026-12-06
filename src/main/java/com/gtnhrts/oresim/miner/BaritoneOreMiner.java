package com.gtnhrts.oresim.miner;

import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.baritone.control.InputOverrideHandler.AimHit;
import com.gtnhrts.baritone.control.InputOverrideHandler.Input;
import com.gtnhrts.baritone.world.ToolSet1710;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.oresim.GtnhOreSimulator;
import com.gtnhrts.oresim.GtnhOreSimulator.VeinSearchResult;
import com.gtnhrts.oresim.MinedOreTracker;
import com.gtnhrts.oresim.OreSimManager;
import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.ores.OreInfo;
import gregtech.common.ores.OreManager;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Seed-guided Baritone ore miner for GTNH 2.9.0, modeled after {@code oHfok/oresim}'s {@code OreMineProcess}.
 *
 * <p>Combines exact GTNH OreSim predicted ore coordinates with live visible exposed-ore detection,
 * tunneling directly to predicted buried ore veins via {@link BaritoneEngine} ({@code allowBreak = true}),
 * harvesting exposed matching GT ores with the best hotbar tool, picking up dropped items, and
 * automatically chaining to the next nearest matching vein when the current one is exhausted.
 */
public final class BaritoneOreMiner {
    public enum State {
        IDLE,
        APPROACHING_VEIN,
        MINING_BLOCK,
        PATHING_TO_ORE,
        COLLECTING_DROPS
    }

    /**
     * Tight cardinal/vertical mining goal for buried ores so {@code BaritoneEngine} ({@code allowBreak = true})
     * never declares {@code ARRIVED} 2 blocks away behind an unbroken solid stone wall.
     */
    public static final class GoalMineOre implements Goal {
        public final int x;
        public final int y;
        public final int z;

        public GoalMineOre(BlockPos3 pos) {
            this(pos.x, pos.y, pos.z);
        }

        public GoalMineOre(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean isInGoal(int px, int py, int pz) {
            return MinerScoringPolicy.isInTightMineGoal(this.x, this.y, this.z, px, py, pz);
        }

        @Override
        public double heuristic(int px, int py, int pz) {
            return Goals.blockHeuristic(this.x - px, this.y - py, this.z - pz);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalMineOre)) return false;
            GoalMineOre that = (GoalMineOre) o;
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            return (31 * (31 * x + y) + z) ^ 0x6B43A917;
        }

        @Override
        public String toString() {
            return "GoalMineOre(" + x + "," + y + "," + z + ")";
        }
    }

    /**
     * Pure-Java (Minecraft/GregTech-import-free) scoring, pocket-locality, goal, and drop-filter policy
     * eliminating buried-ore wall deadlocks and cross-vein zig-zagging.
     */
    public static final class MinerScoringPolicy {
        public static final double POST_BREAK_DROP_RADIUS = 2.5D;
        public static final double POCKET_LOCALITY_RADIUS = 3.5D;
        public static final double EXPOSED_ORE_MAX_BONUS = 1.25D;
        public static final double Y_SLICE_PENALTY_PER_BLOCK = 1.35D;
        public static final double COMPOSITE_POCKET_SCORE_WINDOW = 3.0D;

        private MinerScoringPolicy() {}

        /**
         * Tight mining goal check: requires either cardinal adjacency ({@code |dx| + |dz| == 1 && dy in [-1, 1]})
         * or direct vertical adjacency ({@code dx == 0 && dz == 0 && (dy == -2 || dy == 1)}), guaranteeing at least
         * one face of the buried ore block is directly exposed to the player's 2-block cleared body space.
         */
        public static boolean isInTightMineGoal(int oreX, int oreY, int oreZ, int px, int py, int pz) {
            int dx = px - oreX;
            int dy = py - oreY;
            int dz = pz - oreZ;
            int card = Math.abs(dx) + Math.abs(dz);
            return (card == 1 && dy >= -1 && dy <= 1)
                    || (dx == 0 && dz == 0 && (dy == -2 || dy == 1));
        }

        public static Goal createTightMineGoal(BlockPos3 orePos) {
            return new GoalMineOre(orePos);
        }

        /**
         * Scores a candidate ore block (lower is better): combines Euclidean distance from {@code playerFeet},
         * Y-slice elevation penalty outside the comfortable {@code [feet.y, feet.y + 1]} tunnel band,
         * cluster-locality bonus near {@code lastMinedPos}, and a capped exposed-ore bonus so distant cave ores
         * never pull the miner away from an active {@code < 3m} pocket.
         */
        public static double scoreOreCandidate(BlockPos3 orePos,
                                               BlockPos3 playerFeet,
                                               BlockPos3 lastMinedPos,
                                               boolean exposedToAir) {
            double distFeet = Math.sqrt(orePos.distSq(playerFeet));
            int sliceOutside;
            if (orePos.y < playerFeet.y) {
                sliceOutside = playerFeet.y - orePos.y;
            } else if (orePos.y > playerFeet.y + 1) {
                sliceOutside = orePos.y - (playerFeet.y + 1);
            } else {
                sliceOutside = 0;
            }
            double yPenalty = sliceOutside * Y_SLICE_PENALTY_PER_BLOCK
                    + Math.abs(orePos.y - playerFeet.y) * 0.15D;

            double localityBonus = 0.0D;
            if (lastMinedPos != null) {
                double distLast = Math.sqrt(orePos.distSq(lastMinedPos));
                if (distLast < POCKET_LOCALITY_RADIUS) {
                    localityBonus = (POCKET_LOCALITY_RADIUS - distLast) * 1.25D;
                    if (orePos.y == lastMinedPos.y && distLast <= 3.0D) {
                        localityBonus += 0.35D;
                    }
                }
            }

            double exposedBonus = exposedToAir ? EXPOSED_ORE_MAX_BONUS : 0.0D;
            return distFeet + yPenalty - localityBonus - exposedBonus;
        }

        /**
         * Filters ranked targets for {@code GoalComposite} to stay within {@link #COMPOSITE_POCKET_SCORE_WINDOW}
         * of the best candidate so A* finishes the active local pocket before jumping to distant cave targets.
         */
        public static List<BlockPos3> selectActivePocketTargets(List<BlockPos3> sortedPositions,
                                                                List<Double> sortedScores,
                                                                int maxTargets) {
            if (sortedPositions == null || sortedPositions.isEmpty()) {
                return Collections.emptyList();
            }
            int limit = Math.max(1, Math.min(maxTargets, sortedPositions.size()));
            double bestScore = (sortedScores != null && !sortedScores.isEmpty()) ? sortedScores.get(0) : 0.0D;
            double cutoff = bestScore + COMPOSITE_POCKET_SCORE_WINDOW;
            List<BlockPos3> out = new ArrayList<>(limit);
            for (int i = 0; i < sortedPositions.size() && out.size() < limit; i++) {
                double sc = (sortedScores != null && i < sortedScores.size()) ? sortedScores.get(i) : bestScore;
                if (i == 0 || sc <= cutoff) {
                    out.add(sortedPositions.get(i));
                }
            }
            return out;
        }

        /**
         * Returns true for cheap tunnel waste blocks ({@code cobblestone}, {@code stone}, {@code dirt},
         * {@code gravel}, {@code netherrack}) so post-break drop pickup never backtracks down the tunnel
         * chasing excavated filler while still picking up crushed ores, dusts, and gems (including Redstone/Glowstone).
         */
        public static boolean isIgnoredFillerDrop(String itemIdentifier) {
            if (itemIdentifier == null || itemIdentifier.isEmpty()) return false;
            String s = itemIdentifier.trim().toLowerCase(Locale.ROOT);
            int colon = s.lastIndexOf(':');
            if (colon >= 0 && colon + 1 < s.length()) {
                s = s.substring(colon + 1);
            }
            if (s.startsWith("tile.")) {
                s = s.substring(5);
            }
            if (s.endsWith(".name")) {
                s = s.substring(0, s.length() - 5);
            }
            return s.equals("cobblestone")
                    || s.equals("stonebrick")
                    || s.equals("stone")
                    || s.equals("dirt")
                    || s.equals("gravel")
                    || s.equals("netherrack")
                    || s.equals("hellrock");
        }
    }

    /**
     * Pure-Java (Minecraft-import-free) surface-to-vein shaft descent &amp; water/ocean avoidance policy.
     *
     * <p>Solves:
     * <ol>
     *   <li>Surface wandering when vein Y is 30-60m below surface: steps down in 8-block staircase stages.</li>
     *   <li>Veins beneath rivers/lakes/oceans: selects the nearest dry 3x3 shore column and descends to at least
     *       5 blocks below the lowest nearby water block before tunneling horizontally under the seabed.</li>
     * </ol>
     */
    public static final class ShaftEntryPolicy {
        public static final int DESCENT_STAGE_DROP = 8;
        public static final int SEABED_SAFETY_MARGIN = 5;

        public interface TerrainProbe {
            /** Returns true if column {@code (x, z)} is loaded in the client world. */
            boolean isColumnLoaded(int x, int z);
            /** Returns true if column {@code (x, z)} has any water or lava at or above {@code minCheckY}. */
            boolean columnHasSurfaceLiquid(int x, int z, int minCheckY);
            /** Returns standable dry surface feet Y at {@code (x, z)}, or {@code -1} if submerged/invalid. */
            int findDrySurfaceFeetY(int x, int z);
            /** Returns the lowest liquid block Y within {@code [minY..255]} at {@code (x, z)}, or {@code -1} if dry. */
            int findLowestLiquidY(int x, int z, int minY);
        }

        private ShaftEntryPolicy() {}

        /**
         * Finds the nearest dry 3x3 land column around {@code (veinX, veinZ)} (biased toward {@code playerFeet})
         * so the miner never swims into a lake/river/ocean to start digging downward.
         */
        public static BlockPos3 findDryShaftEntry(int veinX, int veinZ, int minCheckY,
                                                  BlockPos3 playerFeet, TerrainProbe probe) {
            if (probe == null || playerFeet == null) return null;
            BlockPos3 best = null;
            double bestScore = Double.MAX_VALUE;
            for (int r = 0; r <= 44; r += 2) {
                for (int dx = -r; dx <= r; dx += 2) {
                    for (int dz = -r; dz <= r; dz += 2) {
                        if (r > 0 && Math.abs(dx) != r && Math.abs(dz) != r) continue;
                        int cx = veinX + dx;
                        int cz = veinZ + dz;
                        if (!isDry3x3Patch(cx, cz, minCheckY, probe)) continue;
                        int surfY = probe.findDrySurfaceFeetY(cx, cz);
                        if (surfY < 6) continue;
                        double distVein = Math.hypot(cx - veinX, cz - veinZ);
                        double distPlayer = Math.hypot(cx - playerFeet.x, cz - playerFeet.z);
                        double score = distVein * 1.35D + distPlayer * 0.65D;
                        if (score < bestScore) {
                            bestScore = score;
                            best = new BlockPos3(cx, surfY, cz);
                        }
                    }
                }
                if (best != null && r >= 4) {
                    break;
                }
            }
            return best;
        }

        private static boolean isDry3x3Patch(int cx, int cz, int minCheckY, TerrainProbe probe) {
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    int x = cx + ox;
                    int z = cz + oz;
                    if (!probe.isColumnLoaded(x, z)) return false;
                    if (probe.columnHasSurfaceLiquid(x, z, minCheckY)) return false;
                }
            }
            return true;
        }

        /**
         * Computes safe horizontal approach Y for entering a vein, clamping at least {@link #SEABED_SAFETY_MARGIN}
         * blocks below any water/lava body above the vein so tunneling never punctures a riverbed/seabed.
         */
        public static int computeSafeApproachY(int desiredVeinY, int lowestOverlyingLiquidY) {
            int clamped = Math.max(6, Math.min(240, desiredVeinY));
            if (lowestOverlyingLiquidY > 0) {
                clamped = Math.min(clamped, Math.max(6, lowestOverlyingLiquidY - SEABED_SAFETY_MARGIN));
            }
            return clamped;
        }

        /**
         * Computes the next intermediate vertical descent Y (at most {@link #DESCENT_STAGE_DROP} blocks below
         * {@code currentFeetY}) so A* solves each rock staircase stage in milliseconds instead of timing out.
         */
        public static int computeNextDescentStepY(int currentFeetY, int targetApproachY) {
            if (currentFeetY <= targetApproachY + DESCENT_STAGE_DROP) {
                return targetApproachY;
            }
            return Math.max(targetApproachY, currentFeetY - DESCENT_STAGE_DROP);
        }
    }

    /**
     * Direction-agnostic vertical shaft descent goal: satisfied as soon as {@code py <= targetY} within
     * {@code maxDrift} of {@code (anchorX, anchorZ)}, allowing A* to carve rock staircases in whichever
     * dry cardinal direction avoids overlying ponds, caves, or gravel!
     */
    public static final class GoalDescendShaft implements Goal {
        public final int targetY;
        public final int anchorX;
        public final int anchorZ;
        public final int maxDrift;

        public GoalDescendShaft(int targetY, int anchorX, int anchorZ, int maxDrift) {
            this.targetY = targetY;
            this.anchorX = anchorX;
            this.anchorZ = anchorZ;
            this.maxDrift = Math.max(8, maxDrift);
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return y <= targetY
                    && Math.abs(x - anchorX) <= maxDrift
                    && Math.abs(z - anchorZ) <= maxDrift;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            int dy = Math.max(0, y - targetY);
            int dx = Math.max(0, Math.abs(x - anchorX) - maxDrift);
            int dz = Math.max(0, Math.abs(z - anchorZ) - maxDrift);
            return dy * 4.8D + (dx + dz) * 3.5D;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalDescendShaft)) return false;
            GoalDescendShaft that = (GoalDescendShaft) o;
            return targetY == that.targetY && anchorX == that.anchorX
                    && anchorZ == that.anchorZ && maxDrift == that.maxDrift;
        }

        @Override
        public int hashCode() {
            return (31 * (31 * (31 * targetY + anchorX) + anchorZ) + maxDrift) ^ 0x51C39E11;
        }

        @Override
        public String toString() {
            return "GoalDescendShaft(y<=" + targetY + ",anchor=" + anchorX + "," + anchorZ + ")";
        }
    }

    /**
     * Direction-agnostic vertical shaft ascent goal: satisfied as soon as {@code py >= targetY} within
     * {@code maxDrift} of {@code (anchorX, anchorZ)}, allowing A* to carve upward rock staircases when
     * transitioning from a deep vein (e.g. Y=12) up to a shallower vein (e.g. Y=50).
     */
    public static final class GoalAscendShaft implements Goal {
        public final int targetY;
        public final int anchorX;
        public final int anchorZ;
        public final int maxDrift;

        public GoalAscendShaft(int targetY, int anchorX, int anchorZ, int maxDrift) {
            this.targetY = targetY;
            this.anchorX = anchorX;
            this.anchorZ = anchorZ;
            this.maxDrift = Math.max(8, maxDrift);
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return y >= targetY
                    && Math.abs(x - anchorX) <= maxDrift
                    && Math.abs(z - anchorZ) <= maxDrift;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            int dy = Math.max(0, targetY - y);
            int dx = Math.max(0, Math.abs(x - anchorX) - maxDrift);
            int dz = Math.max(0, Math.abs(z - anchorZ) - maxDrift);
            return dy * 5.2D + (dx + dz) * 3.5D;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalAscendShaft)) return false;
            GoalAscendShaft that = (GoalAscendShaft) o;
            return targetY == that.targetY && anchorX == that.anchorX
                    && anchorZ == that.anchorZ && maxDrift == that.maxDrift;
        }

        @Override
        public int hashCode() {
            return (31 * (31 * (31 * targetY + anchorX) + anchorZ) + maxDrift) ^ 0x29A71B3D;
        }

        @Override
        public String toString() {
            return "GoalAscendShaft(y>=" + targetY + ",anchor=" + anchorX + "," + anchorZ + ")";
        }
    }
    private static final int MAX_COMPOSITE_TARGETS = 16;
    private static final int MAX_MINING_TICKS_PER_BLOCK = 240;
    private static final int MAX_DROP_COLLECT_TICKS = 45;
    private static final int REPATH_INTERVAL_TICKS = 40;

    private final OreSimManager manager;

    private volatile State state = State.IDLE;
    private VeinRoll activeVein;
    private String searchQuery = "";
    private final Set<Integer> wantedMaterialIds = new HashSet<>();
    private final Set<Long> exhaustedVeinCenters = new HashSet<>();

    private BlockPos3 miningTarget;
    private BlockPos3 lastMinedPos;
    private BlockPos3 dropOriginPos;
    private BlockPos3 activePrimaryTarget;
    private BlockPos3 cachedDryShaftEntry;
    private long cachedDryShaftVeinKey = Long.MIN_VALUE;
    private BlockPos3 lastStallFeet;
    private int stallTicks;
    private int consecutivePathFailsOnTarget;
    private int miningTicks;
    private BlockPos3 dropTarget;
    private int dropCollectTicks;
    private int repathCooldown;
    private int minedCount;
    private String statusText = "";

    public BaritoneOreMiner(OreSimManager manager) {
        this.manager = manager;
    }

    public boolean isActive() {
        return state != State.IDLE;
    }

    public boolean isActivelyBreakingBlock() {
        return state == State.MINING_BLOCK && miningTarget != null;
    }

    public State getState() {
        return state;
    }

    public VeinRoll getActiveVein() {
        return activeVein;
    }

    public BlockPos3 getMiningTarget() {
        return miningTarget;
    }

    public int getMinedCount() {
        return minedCount;
    }

    public String getStatusText() {
        return (statusText == null || statusText.isEmpty()) ? RtsI18n.tr("gtnhrts.baritone.state.idle", "Idle") : statusText;
    }

    /** Starts seed-guided mining on a specific predicted GTNH ore vein. */
    public boolean startMiningVein(VeinRoll vein, String fallbackQuery) {
        if (vein == null || vein.vein == null) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;

        TaskManager.get().stopAll(false);
        this.activeVein = vein;
        this.searchQuery = fallbackQuery != null ? fallbackQuery : vein.vein.internalName;
        this.wantedMaterialIds.clear();
        populateWantedMaterials(vein.vein);
        this.exhaustedVeinCenters.clear();
        this.miningTarget = null;
        this.lastMinedPos = null;
        this.dropOriginPos = null;
        this.activePrimaryTarget = null;
        this.cachedDryShaftEntry = null;
        this.cachedDryShaftVeinKey = Long.MIN_VALUE;
        this.lastStallFeet = null;
        this.stallTicks = 0;
        this.consecutivePathFailsOnTarget = 0;
        this.miningTicks = 0;
        this.dropTarget = null;
        this.dropCollectTicks = 0;
        this.repathCooldown = 0;
        this.minedCount = 0;
        this.state = State.APPROACHING_VEIN;
        this.statusText = RtsI18n.trf("gtnhrts.miner.heading", "Heading to %s @(%d,%d,%d)",
                vein.vein.displayName, vein.centerBlockX(), vein.centerBlockY(), vein.centerBlockZ());

        TaskManager.sendChat(EnumChatFormatting.AQUA + RtsI18n.tr("chat.gtnhrts.oresim_prefix", "[OreSim-Baritone] ") + statusText);
        return true;
    }

    public void stop(boolean notify) {
        if (state == State.IDLE) return;
        state = State.IDLE;
        activeVein = null;
        miningTarget = null;
        lastMinedPos = null;
        dropOriginPos = null;
        dropTarget = null;
        miningTicks = 0;
        dropCollectTicks = 0;
        BaritoneEngine.get().cancel();
        statusText = RtsI18n.trf("gtnhrts.miner.stopped", "Stopped (mined %d)", minedCount);
        if (notify) {
            TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.trf("chat.gtnhrts.miner.stopped",
                    "[OreSim-Baritone] Mining stopped. Total mined: %d", minedCount));
        }
    }

    private void populateWantedMaterials(VeinDef v) {
        if (v.primaryId >= 0) wantedMaterialIds.add(v.primaryId);
        if (v.secondaryId >= 0) wantedMaterialIds.add(v.secondaryId);
        if (v.betweenId >= 0) wantedMaterialIds.add(v.betweenId);
        if (v.sporadicId >= 0) wantedMaterialIds.add(v.sporadicId);
    }

    public void tick(Minecraft mc) {
        if (state == State.IDLE) return;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            stop(false);
            return;
        }
        EntityPlayerSP player = mc.thePlayer;
        World world = mc.theWorld;
        int dimId = world.provider != null ? world.provider.dimensionId : 0;

        if (isInventoryFull(player)) {
            statusText = RtsI18n.trf("gtnhrts.miner.inv_full", "Inventory full (mined %d)", minedCount);
            TaskManager.sendChat(EnumChatFormatting.GOLD + RtsI18n.trf("chat.gtnhrts.miner.inv_full",
                    "[OreSim-Baritone] Inventory full! Stopping after %d ore(s).", minedCount));
            stop(false);
            return;
        }

        if (activeVein == null) {
            if (!advanceToNextVein(mc)) {
                TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.trf("chat.gtnhrts.miner.no_more_veins",
                        "[OreSim-Baritone] No more matching veins nearby. Total mined: %d", minedCount));
                stop(false);
            }
            return;
        }

        if (repathCooldown > 0) repathCooldown--;

        // 0. Item 8: Instant Lava Plugging & Anti-Lava-Burn Guard — ALWAYS runs before mining or stepping!
        if (LavaSafetyPlugger.tryInstantPlugNearbyLava(mc, BaritoneEngine.get().input())) {
            statusText = RtsI18n.tr("gtnhrts.miner.plugging_lava", "Plugging exposed lava...");
            return;
        }

        // Ensure a usable pickaxe/drill from main inventory (slots 9..35) is brought into hotbar if hotbar lacks one
        ensureMiningPickaxeInHotbar(mc, world);

        // 1. If actively mining a block in reach, keep holding left click until broken
        if (state == State.MINING_BLOCK && miningTarget != null) {
            tickMineCurrentBlock(mc, world, dimId);
            return;
        }

        // 2. If collecting nearby ore drops right after breaking
        if (state == State.COLLECTING_DROPS) {
            tickCollectDrops(mc, world);
            return;
        }

        // 3. Opportunistically mine ANY reachable exposed wanted GT ore immediately!
        BlockPos3 reachableOre = findReachableWantedOre(mc, world);
        if (reachableOre != null) {
            BaritoneEngine.get().cancel();
            miningTarget = reachableOre;
            miningTicks = 0;
            state = State.MINING_BLOCK;
            statusText = RtsI18n.trf("gtnhrts.miner.mining_block", "Mining %s ore @%s (mined %d)",
                    activeVein.vein.displayName, reachableOre, minedCount);
            tickMineCurrentBlock(mc, world, dimId);
            return;
        }

        // 4. Otherwise check if Baritone needs a goal (or finished/failed)
        BaritoneEngine engine = BaritoneEngine.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);

        // Anti-stall watchdog: only count ticks when NOT actively swinging/breaking rock in Baritone!
        boolean baritoneBreaking = engine.input().isForced(InputOverrideHandler.Input.CLICK_LEFT);
        if (!baritoneBreaking && feet.equals(lastStallFeet)) {
            stallTicks++;
            if (stallTicks >= 110) {
                stallTicks = 0;
                if (activePrimaryTarget != null) {
                    manager.getTracker().markResolved(dimId,
                            activePrimaryTarget.x, activePrimaryTarget.y, activePrimaryTarget.z);
                    activePrimaryTarget = null;
                }
                engine.cancel();
                repathCooldown = 0;
            }
        } else {
            lastStallFeet = feet;
            stallTicks = 0;
        }

        if (engine.getState() == BaritoneEngine.State.FAILED && activePrimaryTarget != null) {
            consecutivePathFailsOnTarget++;
            if (consecutivePathFailsOnTarget >= 2) {
                manager.getTracker().markResolved(dimId,
                        activePrimaryTarget.x, activePrimaryTarget.y, activePrimaryTarget.z);
                activePrimaryTarget = null;
                consecutivePathFailsOnTarget = 0;
                repathCooldown = 0;
            }
        }

        if (engine.isBusy() && repathCooldown > 0) {
            // Still actively tunneling/walking toward goal
            return;
        }

        // Check distance & safe descent to active vein (handling deep Y shafts & surface water/rivers/oceans!)
        int tx = activeVein.centerBlockX();
        int tz = activeVein.centerBlockZ();
        int rawVeinY = Math.max(6, Math.min(240, activeVein.centerBlockY()));
        int lowestWaterY = findLowestWaterAboveVein(world, tx, tz, rawVeinY, feet);
        int safeApproachY = ShaftEntryPolicy.computeSafeApproachY(rawVeinY, lowestWaterY);
        int distToVein = distanceToVeinBounds(feet, activeVein);
        boolean needsVerticalShaft = (feet.y - safeApproachY) > ShaftEntryPolicy.DESCENT_STAGE_DROP;
        boolean needsUpwardShaft = (safeApproachY - feet.y) > ShaftEntryPolicy.DESCENT_STAGE_DROP;

        if (distToVein > 22 || needsVerticalShaft || needsUpwardShaft || player.isInWater()) {
            state = State.APPROACHING_VEIN;
            long veinKey = GtnhOreSimMath.packChunkPos(activeVein.oreseedX, activeVein.oreseedZ);
            if (cachedDryShaftVeinKey != veinKey || cachedDryShaftEntry == null) {
                cachedDryShaftVeinKey = veinKey;
                cachedDryShaftEntry = resolveDryShaftEntry(world, tx, tz, safeApproachY, feet);
            }

            // Step A: Only while still on/near surface (or in water), walk to the dry 3x3 shore entry first!
            if (cachedDryShaftEntry != null && (player.isInWater()
                    || (feet.y >= cachedDryShaftEntry.y - 2
                            && feet.y > safeApproachY + 10
                            && horizontalBlockDist(feet.x, feet.z, cachedDryShaftEntry.x, cachedDryShaftEntry.z) > 6))) {
                statusText = RtsI18n.zhEnf("前往矿脉 %s (%dm, Y=%d)", "Traveling to %s (%dm, Y=%d)",
                        activeVein.vein.displayName, distToVein, safeApproachY);
                if (!engine.isBusy()) {
                    // Surface walk to dry shore entry without digging underwater
                    engine.setGoalAndPath(Goals.near(
                            cachedDryShaftEntry.x, cachedDryShaftEntry.y, cachedDryShaftEntry.z, 2),
                            !player.isInWater(), false);
                    repathCooldown = REPATH_INTERVAL_TICKS;
                }
                return;
            }

            // Step B: Stepwise 8-block staircase descent in any dry direction down to safeApproachY!
            if (needsVerticalShaft) {
                int stepY = ShaftEntryPolicy.computeNextDescentStepY(feet.y, safeApproachY);
                int guideX = cachedDryShaftEntry != null ? cachedDryShaftEntry.x : feet.x;
                int guideZ = cachedDryShaftEntry != null ? cachedDryShaftEntry.z : feet.z;
                statusText = RtsI18n.zhEnf("下井掘进 %s (Y=%d -> %d)", "Descending to %s (Y=%d -> %d)",
                        activeVein.vein.displayName, feet.y, safeApproachY);
                if (!engine.isBusy()) {
                    engine.setGoalAndPath(new GoalDescendShaft(stepY, guideX, guideZ, 30), true, false);
                    repathCooldown = 30;
                }
                return;
            }

            // Step B2: Stepwise 8-block upward staircase ascent when player starts deeper than safeApproachY!
            if (needsUpwardShaft) {
                int stepUpY = Math.min(safeApproachY, feet.y + ShaftEntryPolicy.DESCENT_STAGE_DROP);
                statusText = RtsI18n.zhEnf("上行掘进 %s (Y=%d -> %d)", "Ascending to %s (Y=%d -> %d)",
                        activeVein.vein.displayName, feet.y, safeApproachY);
                if (!engine.isBusy()) {
                    engine.setGoalAndPath(new GoalAscendShaft(stepUpY, feet.x, feet.z, 30), true, true);
                    repathCooldown = 30;
                }
                return;
            }

            // Step C: At target depth -> tunnel horizontally (strictly below any seabed!) into the vein
            statusText = RtsI18n.trf("gtnhrts.miner.traveling", "Traveling to %s (%dm, Y=%d)",
                    activeVein.vein.displayName, distToVein, safeApproachY);
            if (!engine.isBusy()) {
                int stepHorizX = feet.x + clampStep(tx - feet.x, 16);
                int stepHorizZ = feet.z + clampStep(tz - feet.z, 16);
                engine.setGoalAndPath(Goals.near(stepHorizX, safeApproachY, stepHorizZ, 4), true, false);
                repathCooldown = REPATH_INTERVAL_TICKS;
            }
            return;
        }

        // 5. Inside/near the vein: gather exposed wanted ores + OreSim predicted blocks via MinerScoringPolicy!
        List<BlockPos3> targets = collectNearestOreTargets(world, dimId, feet);
        if (targets.isEmpty()) {
            // Vein exhausted! Advance to next nearest vein of the same type
            exhaustedVeinCenters.add(GtnhOreSimMath.packChunkPos(activeVein.oreseedX, activeVein.oreseedZ));
            if (!advanceToNextVein(mc)) {
                TaskManager.sendChat(EnumChatFormatting.GREEN + RtsI18n.trf("chat.gtnhrts.miner.vein_complete",
                        "[OreSim-Baritone] Vein complete! Total mined: %d", minedCount));
                stop(false);
            }
            return;
        }

        // Build GoalComposite using tight cardinal/vertical mining goals so Baritone never stops behind a stone wall
        List<Goal> goals = new ArrayList<>(Math.min(MAX_COMPOSITE_TARGETS, targets.size()));
        for (int i = 0; i < Math.min(MAX_COMPOSITE_TARGETS, targets.size()); i++) {
            BlockPos3 p = targets.get(i);
            if (feet.x == p.x && feet.z == p.z && feet.y == p.y + 1 && !isSafeSolidSupport(world, p.x, p.y - 1, p.z)) {
                goals.add(new Goals.GoalAdjacentBlock(p));
            } else {
                goals.add(MinerScoringPolicy.createTightMineGoal(p));
            }
        }

        state = State.PATHING_TO_ORE;
        BlockPos3 best = targets.get(0);
        if (!best.equals(activePrimaryTarget)) {
            activePrimaryTarget = best;
            consecutivePathFailsOnTarget = 0;
        }
        int d = (int) Math.round(Math.sqrt(best.distSq(feet)));
        statusText = RtsI18n.trf("gtnhrts.miner.tunneling", "Tunneling to %s (%dm, mined %d)",
                activeVein.vein.displayName, d, minedCount);
        engine.setGoalAndPath(Goals.composite(goals), true, false);
        repathCooldown = REPATH_INTERVAL_TICKS;
    }

    private void tickMineCurrentBlock(Minecraft mc, World world, int dimId) {
        BlockPos3 pos = miningTarget;
        Block b = world.getBlock(pos.x, pos.y, pos.z);
        if (b == null || b == Blocks.air || b.getMaterial().isLiquid()) {
            // Successfully mined!
            manager.getTracker().markResolved(dimId, pos.x, pos.y, pos.z);
            minedCount++;
            lastMinedPos = pos;
            miningTarget = null;
            miningTicks = 0;
            BaritoneEngine.get().input().clearAllKeys();
            BaritoneEngine.get().input().clearLookTarget();
            BaritoneEngine.get().input().tick(mc, false);

            // Switch briefly to drop collection centered strictly on the just-mined ore (2.5m), ignoring tunnel cobble!
            EntityItem nearDrop = findNearestValuableDropAround(world, pos, MinerScoringPolicy.POST_BREAK_DROP_RADIUS);
            if (nearDrop != null) {
                dropOriginPos = pos;
                dropTarget = new BlockPos3(
                        (int) Math.floor(nearDrop.posX),
                        (int) Math.floor(nearDrop.posY + 0.125D),
                        (int) Math.floor(nearDrop.posZ));
                dropCollectTicks = 0;
                state = State.COLLECTING_DROPS;
                Goal dropGoal = Goals.near(dropTarget.x, dropTarget.y, dropTarget.z, 1);
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                if (!dropGoal.isInGoal(feet.x, feet.y, feet.z)) {
                    BaritoneEngine.get().setGoalAndPath(dropGoal, false, false);
                }
            } else {
                dropOriginPos = null;
                state = State.PATHING_TO_ORE;
                repathCooldown = 0;
            }
            return;
        }

        miningTicks++;
        if (miningTicks > MAX_MINING_TICKS_PER_BLOCK || hasAdjacentLava(world, pos)) {
            manager.getTracker().markResolved(dimId, pos.x, pos.y, pos.z);
            miningTarget = null;
            miningTicks = 0;
            BaritoneEngine.get().input().stopAll(mc);
            state = State.PATHING_TO_ORE;
            repathCooldown = 0;
            return;
        }

        AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, pos);
        if (aim == null) {
            // Lost line of sight / reach -> path tightly to expose a cardinal face
            miningTarget = null;
            miningTicks = 0;
            BaritoneEngine.get().input().clearAllKeys();
            BaritoneEngine.get().setGoalAndPath(MinerScoringPolicy.createTightMineGoal(pos), true, false);
            state = State.PATHING_TO_ORE;
            repathCooldown = 15;
            return;
        }

        int bestSlot = ToolSet1710.getBestHotbarSlot(mc.thePlayer, world, pos.x, pos.y, pos.z);
        if (mc.thePlayer.inventory.currentItem != bestSlot) {
            mc.thePlayer.inventory.currentItem = bestSlot;
            if (mc.playerController != null) {
                mc.playerController.updateController();
            }
        }
        InputOverrideHandler input = BaritoneEngine.get().input();
        input.clearAllKeys();
        input.setLookTarget(aim.rotation, false);
        input.setInput(Input.CLICK_LEFT, true);
        input.tick(mc, true);
    }

    private void tickCollectDrops(Minecraft mc, World world) {
        dropCollectTicks++;
        BlockPos3 center = dropOriginPos != null ? dropOriginPos : InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        EntityItem item = findNearestValuableDropAround(world, center, MinerScoringPolicy.POST_BREAK_DROP_RADIUS);
        if (item == null || dropCollectTicks > MAX_DROP_COLLECT_TICKS) {
            dropTarget = null;
            dropOriginPos = null;
            dropCollectTicks = 0;
            BaritoneEngine.get().cancel();
            state = State.PATHING_TO_ORE;
            repathCooldown = 0;
            return;
        }
        statusText = RtsI18n.trf("gtnhrts.miner.collecting_drop", "Collecting ore drop (mined %d)", minedCount);
        if (!BaritoneEngine.get().isBusy()) {
            BlockPos3 p = new BlockPos3(
                    (int) Math.floor(item.posX),
                    (int) Math.floor(item.posY + 0.125D),
                    (int) Math.floor(item.posZ));
            Goal dropGoal = Goals.near(p.x, p.y, p.z, 1);
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            if (!dropGoal.isInGoal(feet.x, feet.y, feet.z)) {
                BaritoneEngine.get().setGoalAndPath(dropGoal, false, false);
            }
        }
    }

    private static EntityItem findNearestValuableDropAround(World world, BlockPos3 center, double radius) {
        if (world == null || center == null) return null;
        double cx = center.x + 0.5D;
        double cy = center.y + 0.5D;
        double cz = center.z + 0.5D;
        double maxDistSq = radius * radius;
        AxisAlignedBB box = AxisAlignedBB.getBoundingBox(
                cx - radius, cy - radius, cz - radius,
                cx + radius, cy + radius, cz + radius);
        @SuppressWarnings("unchecked")
        List<EntityItem> items = world.getEntitiesWithinAABB(EntityItem.class, box);
        EntityItem best = null;
        double bestDist = Double.MAX_VALUE;
        for (EntityItem ei : items) {
            if (ei == null || ei.isDead) continue;
            ItemStack st = ei.getEntityItem();
            if (st == null || st.stackSize <= 0 || isCheapFillerDropStack(st)) continue;
            double dx = ei.posX - cx;
            double dy = ei.posY - cy;
            double dz = ei.posZ - cz;
            double d = dx * dx + dy * dy + dz * dz;
            if (d <= maxDistSq && d < bestDist) {
                bestDist = d;
                best = ei;
            }
        }
        return best;
    }

    private static boolean isCheapFillerDropStack(ItemStack st) {
        if (st == null || st.getItem() == null) return true;
        Item it = st.getItem();
        if (it instanceof ItemBlock) {
            Block blk = ((ItemBlock) it).field_150939_a;
            if (blk == Blocks.cobblestone
                    || blk == Blocks.stone
                    || blk == Blocks.dirt
                    || blk == Blocks.gravel
                    || blk == Blocks.netherrack) {
                return true;
            }
        }
        try {
            Object reg = Item.itemRegistry.getNameForObject(it);
            if (reg != null && MinerScoringPolicy.isIgnoredFillerDrop(reg.toString())) {
                return true;
            }
        } catch (Throwable ignored) {}
        String unloc = it.getUnlocalizedName(st);
        return unloc != null && MinerScoringPolicy.isIgnoredFillerDrop(unloc);
    }

    /** Finds the closest reachable wanted GT ore (preferring active pocket around {@code lastMinedPos}, avoiding caves/lava underfoot). */
    private BlockPos3 findReachableWantedOre(Minecraft mc, World world) {
        EntityPlayerSP player = mc.thePlayer;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        BlockPos3 underFeet = feet.down();
        double bestScore = Double.MAX_VALUE;
        BlockPos3 best = null;

        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -3; dy <= 4; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int x = feet.x + dx;
                    int y = feet.y + dy;
                    int z = feet.z + dz;
                    if (y < 2 || y > 254) continue;
                    if (x == underFeet.x && y == underFeet.y && z == underFeet.z
                            && !isSafeSolidSupport(world, x, y - 1, z)) {
                        continue; // Never mine under feet above a cave or liquid!
                    }
                    if (!isWantedOreAt(world, x, y, z)) continue;

                    BlockPos3 candidate = new BlockPos3(x, y, z);
                    if (hasAdjacentLava(world, candidate)) continue;
                    if (InputOverrideHandler.findReachableBlockHit(mc, candidate) == null) continue;

                    double sc = MinerScoringPolicy.scoreOreCandidate(candidate, feet, lastMinedPos, true);
                    if (sc < bestScore) {
                        bestScore = sc;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    private static boolean isSafeSolidSupport(World world, int x, int y, int z) {
        if (world == null || y < 1 || y > 254 || !world.blockExists(x, y, z)) return false;
        Block b = world.getBlock(x, y, z);
        if (b == null || b == Blocks.air) return false;
        Material m = b.getMaterial();
        return m != null && m.blocksMovement() && !m.isLiquid() && m != Material.fire;
    }

    private static boolean hasExposedPassableFace(World world, int x, int y, int z) {
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : dirs) {
            int nx = x + d[0], ny = y + d[1], nz = z + d[2];
            if (ny < 0 || ny > 255 || !world.blockExists(nx, ny, nz)) continue;
            Block nb = world.getBlock(nx, ny, nz);
            if (nb == null || nb == Blocks.air) return true;
            Material m = nb.getMaterial();
            if (m != null && !m.blocksMovement() && m != Material.lava) {
                return true;
            }
        }
        return false;
    }

    /**
     * Collects candidate targets scored by {@link MinerScoringPolicy} (cluster locality near {@code lastMinedPos},
     * Y-slice elevation penalty, and capped exposed-ore bonus) and selects the active pocket window.
     */
    private List<BlockPos3> collectNearestOreTargets(World world, int dimId, BlockPos3 feet) {
        final class WeightedTarget {
            final BlockPos3 pos;
            final double score;

            WeightedTarget(BlockPos3 pos, double score) {
                this.pos = pos;
                this.score = score;
            }
        }

        List<WeightedTarget> candidates = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        MinedOreTracker tracker = manager.getTracker();

        // A. Nearby real wanted GT ores within 10m (genuine air-exposed faces get capped EXPOSED_ORE_MAX_BONUS)
        for (int dx = -10; dx <= 10; dx++) {
            for (int dy = -6; dy <= 6; dy++) {
                for (int dz = -10; dz <= 10; dz++) {
                    int x = feet.x + dx;
                    int y = feet.y + dy;
                    int z = feet.z + dz;
                    if (y < 2 || y > 254 || !world.blockExists(x, y, z)) continue;
                    if (!isWantedOreAt(world, x, y, z)) continue;
                    long packed = GtnhOreSimMath.packBlockPos(x, y, z);
                    if (tracker.isResolved(dimId, packed)) continue;
                    BlockPos3 pos = new BlockPos3(x, y, z);
                    if (hasAdjacentLava(world, pos)) continue;
                    seen.add(packed);
                    boolean exposed = hasExposedPassableFace(world, x, y, z);
                    candidates.add(new WeightedTarget(
                            pos, MinerScoringPolicy.scoreOreCandidate(pos, feet, lastMinedPos, exposed)));
                }
            }
        }

        // B. OreSim predicted blocks from the active vein across its overlapping 5x5 chunk footprint
        int minCx = (activeVein.veinWestX - 2) >> 4;
        int maxCx = (activeVein.veinEastX + 2) >> 4;
        int minCz = (activeVein.veinNorthZ - 2) >> 4;
        int maxCz = (activeVein.veinSouthZ + 2) >> 4;
        List<PredictedOre> sim = new ArrayList<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                sim.clear();
                GtnhOreSimMath.simulateVeinInChunk(activeVein, cx, cz, sim);
                for (int i = 0, n = sim.size(); i < n; i++) {
                    PredictedOre po = sim.get(i);
                    long packed = po.packPos();
                    if (seen.contains(packed) || tracker.isResolved(dimId, packed)) continue;
                    boolean exposed = false;
                    BlockPos3 pos = new BlockPos3(po.x, po.y, po.z);
                    if (world.blockExists(po.x, po.y, po.z)) {
                        Block b = world.getBlock(po.x, po.y, po.z);
                        if (b == null || b == Blocks.air || b.getMaterial().isLiquid() || b == Blocks.bedrock) {
                            tracker.markResolved(dimId, po.x, po.y, po.z);
                            continue;
                        }
                        // Critical fix: in loaded chunks, 40-70% of OreSim candidate coordinates generated plain
                        // stone/dirt/gravel/granite instead of ore. Mark non-ore blocks resolved immediately so
                        // GoalMineOre NEVER arrives adjacent to plain stone and freezes in an infinite loop!
                        if (!isPotentialOreBlock(b)) {
                            tracker.markResolved(dimId, po.x, po.y, po.z);
                            continue;
                        }
                        if (!isWantedOreAt(world, po.x, po.y, po.z)) {
                            // Allow brief S35 TileEntity sync on distant newly-loaded GT ores, but always prune within 12m
                            if (pos.distSq(feet) <= 144.0D || hasSyncedNonMatchingGtMaterial(world, po.x, po.y, po.z)) {
                                tracker.markResolved(dimId, po.x, po.y, po.z);
                                continue;
                            }
                        }
                        exposed = hasExposedPassableFace(world, po.x, po.y, po.z);
                    }
                    if (hasAdjacentLava(world, pos)) {
                        tracker.markResolved(dimId, po.x, po.y, po.z);
                        continue;
                    }
                    seen.add(packed);
                    candidates.add(new WeightedTarget(
                            pos, MinerScoringPolicy.scoreOreCandidate(pos, feet, lastMinedPos, exposed)));
                }
            }
        }

        candidates.sort(Comparator.comparingDouble(w -> w.score));
        List<BlockPos3> sortedPos = new ArrayList<>(candidates.size());
        List<Double> sortedScores = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            WeightedTarget wt = candidates.get(i);
            sortedPos.add(wt.pos);
            sortedScores.add(wt.score);
        }
        return MinerScoringPolicy.selectActivePocketTargets(sortedPos, sortedScores, MAX_COMPOSITE_TARGETS);
    }

    private boolean advanceToNextVein(Minecraft mc) {
        if (!manager.hasSeed() || mc.theWorld == null || mc.thePlayer == null) return false;
        int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String dimName = GtnhOreSimulator.getDimensionName(mc.theWorld);
        List<VeinSearchResult> results = GtnhOreSimulator.findNearestVeins(
                manager.getActiveSeed(), dimId, dimName,
                mc.thePlayer.posX, mc.thePlayer.posZ,
                64, searchQuery, 24, mc.theWorld);

        for (VeinSearchResult r : results) {
            long key = GtnhOreSimMath.packChunkPos(r.roll.oreseedX, r.roll.oreseedZ);
            if (exhaustedVeinCenters.contains(key)) continue;
            activeVein = r.roll;
            lastMinedPos = null;
            dropOriginPos = null;
            wantedMaterialIds.clear();
            populateWantedMaterials(r.roll.vein);
            state = State.APPROACHING_VEIN;
            repathCooldown = 0;
            statusText = RtsI18n.trf("gtnhrts.miner.next_vein", "Advancing to next %s (%dm)",
                    r.roll.vein.displayName, (int) r.distanceBlocks);
            TaskManager.sendChat(EnumChatFormatting.AQUA + RtsI18n.tr("chat.gtnhrts.oresim_prefix", "[OreSim-Baritone] ") + statusText);
            return true;
        }
        return false;
    }

    private boolean isWantedOreAt(World world, int x, int y, int z) {
        Block b = world.getBlock(x, y, z);
        if (!isPotentialOreBlock(b)) {
            return false;
        }
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
            if (info != null && info.material != null) {
                return wantedMaterialIds.contains(info.material.getId());
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private boolean hasSyncedNonMatchingGtMaterial(World world, int x, int y, int z) {
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
            if (info != null && info.material != null) {
                return !wantedMaterialIds.contains(info.material.getId());
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isPotentialOreBlock(Block b) {
        if (b == null || b == Blocks.air || b == Blocks.stone || b == Blocks.dirt
                || b == Blocks.gravel || b == Blocks.sand || b == Blocks.cobblestone
                || b == Blocks.grass || b == Blocks.netherrack || b == Blocks.end_stone) {
            return false;
        }
        String cls = b.getClass().getName();
        if (cls.contains("BlockOres") || cls.contains("BWOre") || cls.contains("BlockOre")) {
            return true;
        }
        String unloc = b.getUnlocalizedName();
        if (unloc == null) return false;
        String lower = unloc.toLowerCase(Locale.ROOT);
        return lower.contains("ore") || lower.contains("mineral");
    }

    private static void ensureMiningPickaxeInHotbar(Minecraft mc, World world) {
        if (mc == null || mc.thePlayer == null || world == null) return;
        if (mc.thePlayer.openContainer != null && mc.thePlayer.openContainer.windowId != 0) return;
        for (int i = 0; i < 9; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && !ToolSet1710.isBrokenOrNearBreaking(st)
                    && ToolSet1710.canStackHarvestBlock(Blocks.stone, 0, st)) {
                return;
            }
        }
        for (int i = 9; i < 36; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && !ToolSet1710.isBrokenOrNearBreaking(st)
                    && ToolSet1710.canStackHarvestBlock(Blocks.stone, 0, st)) {
                int dstHotbar = 8;
                for (int h = 8; h >= 0; h--) {
                    if (mc.thePlayer.inventory.mainInventory[h] == null) {
                        dstHotbar = h;
                        break;
                    }
                }
                com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, dstHotbar);
                return;
            }
        }
    }

    private static int clampStep(int delta, int maxStep) {
        return Math.max(-maxStep, Math.min(maxStep, delta));
    }

    private static int horizontalBlockDist(int x1, int z1, int x2, int z2) {
        return (int) Math.round(Math.hypot(x1 - x2, z1 - z2));
    }

    private static int findLowestWaterAboveVein(World world, int tx, int tz, int veinY, BlockPos3 feet) {
        if (world == null) return -1;
        int lowest = -1;
        int[][] samples = {
                {tx, tz}, {tx + 8, tz}, {tx - 8, tz}, {tx, tz + 8}, {tx, tz - 8},
                {feet.x, feet.z}
        };
        for (int[] s : samples) {
            int sx = s[0], sz = s[1];
            if (!world.blockExists(sx, veinY, sz)) continue;
            for (int y = Math.max(veinY, 32); y <= 140; y++) {
                Block b = world.getBlock(sx, y, sz);
                if (b != null && b.getMaterial() != null && b.getMaterial().isLiquid()) {
                    if (lowest < 0 || y < lowest) {
                        lowest = y;
                    }
                    break;
                }
            }
        }
        return lowest;
    }

    private static BlockPos3 resolveDryShaftEntry(World world, int veinX, int veinZ, int minCheckY, BlockPos3 feet) {
        if (world == null || feet == null) return null;
        return ShaftEntryPolicy.findDryShaftEntry(veinX, veinZ, minCheckY, feet, new ShaftEntryPolicy.TerrainProbe() {
            @Override
            public boolean isColumnLoaded(int x, int z) {
                return world.blockExists(x, 64, z);
            }

            @Override
            public boolean columnHasSurfaceLiquid(int x, int z, int minY) {
                for (int y = 250; y >= Math.max(30, minY); y--) {
                    Block b = world.getBlock(x, y, z);
                    if (b == null || b == Blocks.air) continue;
                    Material m = b.getMaterial();
                    if (m != null && m.isLiquid()) return true;
                    if (m != null && m.blocksMovement() && m != Material.leaves && m != Material.wood) {
                        // Hit solid ground surface without hitting surface water/lava!
                        return false;
                    }
                }
                return false;
            }

            @Override
            public int findDrySurfaceFeetY(int x, int z) {
                for (int y = 240; y >= 32; y--) {
                    Block below = world.getBlock(x, y - 1, z);
                    if (below == null || below == Blocks.air) continue;
                    Material m = below.getMaterial();
                    if (m == null || m.isLiquid()) return -1;
                    if (m == Material.leaves || m == Material.plants || m == Material.vine) continue;
                    if (m.blocksMovement()
                            && InputOverrideHandler.isStandableTile(world, x, y, z)) {
                        return y;
                    }
                }
                return -1;
            }

            @Override
            public int findLowestLiquidY(int x, int z, int minY) {
                for (int y = Math.max(6, minY); y <= 140; y++) {
                    Block b = world.getBlock(x, y, z);
                    if (b != null && b.getMaterial() != null && b.getMaterial().isLiquid()) {
                        return y;
                    }
                }
                return -1;
            }
        });
    }

    private static boolean hasAdjacentLava(World world, BlockPos3 pos) {
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : dirs) {
            int x = pos.x + d[0], y = pos.y + d[1], z = pos.z + d[2];
            if (y < 0 || y > 255 || !world.blockExists(x, y, z)) continue;
            Block b = world.getBlock(x, y, z);
            if (b == Blocks.lava || b == Blocks.flowing_lava) return true;
        }
        return false;
    }

    private static int distanceToVeinBounds(BlockPos3 p, VeinRoll v) {
        int dx = p.x < v.veinWestX ? (v.veinWestX - p.x) : (p.x > v.veinEastX ? (p.x - v.veinEastX) : 0);
        int dy = p.y < (v.veinMinY - 1) ? ((v.veinMinY - 1) - p.y) : (p.y > (v.veinMinY + 7) ? (p.y - (v.veinMinY + 7)) : 0);
        int dz = p.z < v.veinNorthZ ? (v.veinNorthZ - p.z) : (p.z > v.veinSouthZ ? (p.z - v.veinSouthZ) : 0);
        return (int) Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
    }

    private static boolean isInventoryFull(EntityPlayerSP player) {
        for (int i = 0; i < 36; i++) {
            if (player.inventory.mainInventory[i] == null) return false;
        }
        return true;
    }
}
