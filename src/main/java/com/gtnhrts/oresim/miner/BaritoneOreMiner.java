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
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Blocks;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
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

    private static final int MAX_COMPOSITE_TARGETS = 16;
    private static final int MAX_MINING_TICKS_PER_BLOCK = 240;
    private static final int MAX_DROP_COLLECT_TICKS = 80;
    private static final int REPATH_INTERVAL_TICKS = 40;

    private final OreSimManager manager;

    private volatile State state = State.IDLE;
    private VeinRoll activeVein;
    private String searchQuery = "";
    private final Set<Integer> wantedMaterialIds = new HashSet<>();
    private final Set<Long> exhaustedVeinCenters = new HashSet<>();

    private BlockPos3 miningTarget;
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
            statusText = RtsI18n.tr("gtnhrts.miner.plugging_lava", "秒填岩浆防烫伤中...");
            return;
        }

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
        if (engine.isBusy() && repathCooldown > 0) {
            // Still actively tunneling/walking toward goal
            return;
        }

        // Check distance to active vein bounding box
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        int distToVein = distanceToVeinBounds(feet, activeVein);
        if (distToVein > 22) {
            state = State.APPROACHING_VEIN;
            int tx = activeVein.centerBlockX();
            int ty = Math.max(6, Math.min(240, activeVein.centerBlockY()));
            int tz = activeVein.centerBlockZ();
            statusText = RtsI18n.trf("gtnhrts.miner.traveling", "Traveling to %s (%dm, Y=%d)",
                    activeVein.vein.displayName, distToVein, ty);
            if (!engine.isBusy()) {
                engine.setGoalAndPath(Goals.near(tx, ty, tz, 4), true, false);
                repathCooldown = REPATH_INTERVAL_TICKS;
            }
            return;
        }

        // 5. Inside/near the vein: gather exposed wanted ores (0.25x priority) + OreSim predicted blocks!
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

        // Build GoalComposite targeting stand-in-reach positions around the nearest 16 predicted/exposed ore blocks
        List<Goal> goals = new ArrayList<>(Math.min(MAX_COMPOSITE_TARGETS, targets.size()));
        for (int i = 0; i < Math.min(MAX_COMPOSITE_TARGETS, targets.size()); i++) {
            BlockPos3 p = targets.get(i);
            goals.add(Goals.near(p.x, p.y, p.z, 2));
        }

        state = State.PATHING_TO_ORE;
        BlockPos3 best = targets.get(0);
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
            miningTarget = null;
            miningTicks = 0;
            mc.thePlayer.inventory.currentItem = mc.thePlayer.inventory.currentItem;
            BaritoneEngine.get().input().clearAllKeys();
            BaritoneEngine.get().input().clearLookTarget();
            BaritoneEngine.get().input().tick(mc, false);

            // Switch briefly to drop collection if an item entity spawned nearby
            EntityItem nearDrop = findNearestDrop(mc, world, 6.0);
            if (nearDrop != null) {
                dropTarget = new BlockPos3(
                        (int) Math.floor(nearDrop.posX),
                        (int) Math.floor(nearDrop.posY),
                        (int) Math.floor(nearDrop.posZ));
                dropCollectTicks = 0;
                state = State.COLLECTING_DROPS;
                BaritoneEngine.get().setGoalAndPath(Goals.near(dropTarget.x, dropTarget.y, dropTarget.z, 1), false, false);
            } else {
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
            // Lost line of sight / reach -> path closer to it
            miningTarget = null;
            miningTicks = 0;
            BaritoneEngine.get().input().clearAllKeys();
            BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 2), true, false);
            state = State.PATHING_TO_ORE;
            repathCooldown = 15;
            return;
        }

        int bestSlot = ToolSet1710.getBestHotbarSlot(mc.thePlayer, world, pos.x, pos.y, pos.z);
        mc.thePlayer.inventory.currentItem = bestSlot;
        InputOverrideHandler input = BaritoneEngine.get().input();
        input.clearAllKeys();
        input.setLookTarget(aim.rotation, false);
        input.setInput(Input.CLICK_LEFT, true);
        input.tick(mc, true);
    }

    private void tickCollectDrops(Minecraft mc, World world) {
        dropCollectTicks++;
        EntityItem item = findNearestDrop(mc, world, 6.0);
        if (item == null || dropCollectTicks > MAX_DROP_COLLECT_TICKS) {
            dropTarget = null;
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
                    (int) Math.floor(item.posY),
                    (int) Math.floor(item.posZ));
            BaritoneEngine.get().setGoalAndPath(Goals.near(p.x, p.y, p.z, 1), false, false);
        }
    }

    private EntityItem findNearestDrop(Minecraft mc, World world, double radius) {
        EntityPlayerSP p = mc.thePlayer;
        AxisAlignedBB box = AxisAlignedBB.getBoundingBox(
                p.posX - radius, p.posY - 3.0, p.posZ - radius,
                p.posX + radius, p.posY + 3.0, p.posZ + radius);
        @SuppressWarnings("unchecked")
        List<EntityItem> items = world.getEntitiesWithinAABB(EntityItem.class, box);
        EntityItem best = null;
        double bestDist = Double.MAX_VALUE;
        for (EntityItem ei : items) {
            if (ei == null || ei.isDead) continue;
            double d = ei.getDistanceSqToEntity(p);
            if (d < bestDist) {
                bestDist = d;
                best = ei;
            }
        }
        return best;
    }

    /** Finds the closest exposed wanted GT ore within player reach (skipping underfoot & lava-adjacent blocks). */
    private BlockPos3 findReachableWantedOre(Minecraft mc, World world) {
        EntityPlayerSP player = mc.thePlayer;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        BlockPos3 underFeet = feet.down();
        double bestDistSq = Double.MAX_VALUE;
        BlockPos3 best = null;

        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -3; dy <= 4; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int x = feet.x + dx;
                    int y = feet.y + dy;
                    int z = feet.z + dz;
                    if (y < 2 || y > 254) continue;
                    if (x == underFeet.x && y == underFeet.y && z == underFeet.z) continue; // Don't mine under feet!
                    if (!isWantedOreAt(world, x, y, z)) continue;

                    BlockPos3 candidate = new BlockPos3(x, y, z);
                    if (hasAdjacentLava(world, candidate)) continue;
                    if (InputOverrideHandler.findReachableBlockHit(mc, candidate) == null) continue;

                    double dSq = candidate.distSq(feet);
                    if (dSq < bestDistSq) {
                        bestDistSq = dSq;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    /**
     * Collects candidate targets sorted by weighted distance (exposed real GT ores prioritized 4x
     * over buried OreSim predicted ores, mirroring {@code oHfok/oresim}'s 0.25x priority weighting).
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

        // A. Nearby real exposed wanted GT ores within 12m (0.25x distance priority!)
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
                    candidates.add(new WeightedTarget(pos, Math.sqrt(pos.distSq(feet)) * 0.25));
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
                    if (world.blockExists(po.x, po.y, po.z)) {
                        Block b = world.getBlock(po.x, po.y, po.z);
                        if (b == null || b == Blocks.air || b.getMaterial().isLiquid() || b == Blocks.bedrock) {
                            tracker.markResolved(dimId, po.x, po.y, po.z);
                            continue;
                        }
                    }
                    BlockPos3 pos = new BlockPos3(po.x, po.y, po.z);
                    if (hasAdjacentLava(world, pos)) continue;
                    seen.add(packed);
                    candidates.add(new WeightedTarget(pos, Math.sqrt(pos.distSq(feet))));
                }
            }
        }

        candidates.sort(Comparator.comparingDouble(w -> w.score));
        List<BlockPos3> out = new ArrayList<>(Math.min(MAX_COMPOSITE_TARGETS, candidates.size()));
        for (int i = 0; i < Math.min(MAX_COMPOSITE_TARGETS, candidates.size()); i++) {
            out.add(candidates.get(i).pos);
        }
        return out;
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
        if (b == null || b == Blocks.air || b == Blocks.stone || b == Blocks.dirt || b == Blocks.gravel) {
            return false;
        }
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
            if (info != null && info.material != null) {
                return wantedMaterialIds.contains(info.material.getId());
            }
        } catch (Throwable ignored) {}
        return false;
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
