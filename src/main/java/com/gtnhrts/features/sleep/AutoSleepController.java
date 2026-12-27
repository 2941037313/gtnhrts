package com.gtnhrts.features.sleep;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.ChestIndexAction;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.BlockBed;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 夜间自动找床睡眠控制器（Issue #75）。
 * 仅在允许睡眠且具有天空光照的维度（如主世界）入夜或雷暴、且玩家处于空闲非手操状态时，
 * 自动寻找附近可达的床，合法寻路靠近并右键入睡。
 */
public final class AutoSleepController {
    private static final AutoSleepController INSTANCE = new AutoSleepController();

    private static final int SEARCH_RADIUS_XZ = 32;
    private static final int SEARCH_RADIUS_Y = 8;
    private static final int SCAN_INTERVAL_TICKS = 40;
    private static final int WALK_TIMEOUT_TICKS = 300;
    private static final int MAX_STAND_RETRIES = 2;
    private static final int SLEEP_WAIT_TICKS = 30;
    private static final long BED_RETRY_COOLDOWN_MS = 20_000L;
    private static final long NO_BED_COOLDOWN_MS = 15_000L;

    public static final class Policy {
        private Policy() {}

        /** MC 1.7.10 主世界晴天可入睡窗口约为 [12541, 23458]，雷暴或非白天亦可入睡。 */
        public static boolean isSleepWindow(long worldTime, boolean isDaytime, boolean thundering) {
            long tod = Math.floorMod(worldTime, 24000L);
            return thundering || !isDaytime || (tod >= 12541L && tod <= 23458L);
        }

        public static boolean canStartAutoSleep(boolean enabled,
                                                boolean canRespawnHere,
                                                boolean hasNoSky,
                                                boolean playerSleeping,
                                                boolean playerDead,
                                                boolean playerRiding,
                                                boolean guiOpen,
                                                boolean manualMovePressed,
                                                boolean otherAutomationActive,
                                                long worldTime,
                                                boolean isDaytime,
                                                boolean thundering) {
            if (!enabled || !canRespawnHere || hasNoSky || playerSleeping || playerDead || playerRiding) {
                return false;
            }
            if (guiOpen || manualMovePressed || otherAutomationActive) {
                return false;
            }
            return isSleepWindow(worldTime, isDaytime, thundering);
        }

        /** 1.7.10 服务端从床头方块的整数坐标计算距离，水平 3 格、竖直 2 格，各留 0.2 格余量。 */
        public static boolean isWithinSleepClickRange(double playerX, double playerY, double playerZ, BlockPos3 bed) {
            if (bed == null) return false;
            return Math.abs(playerX - bed.x) <= 2.8D
                    && Math.abs(playerZ - bed.z) <= 2.8D
                    && Math.abs(playerY - bed.y) <= 1.8D;
        }

        static boolean canRetryStand(NavigationEngine.State state, Set<BlockPos3> blocked, BlockPos3 feet) {
            return (state == NavigationEngine.State.ARRIVED || state == NavigationEngine.State.IDLE)
                    && blocked.size() < MAX_STAND_RETRIES && !blocked.contains(feet);
        }

        static Set<BlockPos3> sleepStands(BlockPos3 bed, List<BlockPos3> visible, Set<BlockPos3> blocked,
                                         java.util.function.ToDoubleFunction<BlockPos3> surfaceY) {
            Set<BlockPos3> result = new HashSet<>();
            for (BlockPos3 pos : visible) {
                if (!blocked.contains(pos) && isWithinSleepClickRange(
                        pos.x + 0.5, surfaceY.applyAsDouble(pos), pos.z + 0.5, bed)) result.add(pos);
            }
            return result;
        }

        public static boolean isAdjacentBedHalf(BlockPos3 a, BlockPos3 b) {
            if (a == null || b == null || a.y != b.y) return false;
            return Math.abs(a.x - b.x) + Math.abs(a.z - b.z) == 1;
        }

        /** 从候选床列表中剔除冷却项并挑选同层优先的最近床位。 */
        public static BlockPos3 selectNearestBed(BlockPos3 playerFeet,
                                                 List<BlockPos3> candidates,
                                                 Set<BlockPos3> cooldownBeds) {
            if (playerFeet == null || candidates == null || candidates.isEmpty()) return null;
            List<BlockPos3> eligible = new ArrayList<>(candidates.size());
            for (BlockPos3 pos : candidates) {
                if (pos != null && (cooldownBeds == null || !cooldownBeds.contains(pos))) {
                    eligible.add(pos);
                }
            }
            if (eligible.isEmpty()) return null;
            int idx = ChestIndexAction.Routing.pickNearestIndex(eligible, playerFeet);
            return idx >= 0 ? eligible.get(idx) : null;
        }
    }

    private enum Phase {
        IDLE,
        WALKING,
        CLICKING,
        WAITING_SLEEP
    }

    private Phase phase = Phase.IDLE;
    private BlockPos3 targetBed;
    private int phaseTicks;
    private int scanCooldownTicks;
    private long noBedUntilMs;
    private boolean lastEnabled;
    private World lastWorld;
    private int lastDimension = Integer.MIN_VALUE;
    private final Map<BlockPos3, Long> bedCooldownUntilMs = new HashMap<>();
    private final Set<BlockPos3> blockedStands = new HashSet<>();

    private AutoSleepController() {}

    public static AutoSleepController get() {
        return INSTANCE;
    }

    public boolean isActive() {
        return phase != Phase.IDLE;
    }

    public String getStatusText() {
        if (targetBed == null) {
            return RtsI18n.zhEn("寻找附近的床", "Searching for a nearby bed");
        }
        return switch (phase) {
            case WALKING -> RtsI18n.zhEn("前往床边准备睡觉 ", "Walking to bed ") + targetBed;
            case CLICKING -> RtsI18n.zhEn("尝试入睡 ", "Interacting with bed ") + targetBed;
            case WAITING_SLEEP -> RtsI18n.zhEn("等待入睡 ", "Waiting to sleep ") + targetBed;
            case IDLE -> "";
        };
    }

    public void cancel(Minecraft mc) {
        if (phase != Phase.IDLE) {
            NavigationEngine.get().cancel();
            if (mc != null) NavigationEngine.get().input().stopAll(mc);
        }
        phase = Phase.IDLE;
        targetBed = null;
        phaseTicks = 0;
    }

    public void tick(Minecraft mc, boolean otherAutomationActive) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || mc.theWorld.provider == null) {
            resetSession();
            return;
        }
        if (mc.theWorld != lastWorld || mc.thePlayer.dimension != lastDimension) {
            resetSession();
            lastWorld = mc.theWorld;
            lastDimension = mc.thePlayer.dimension;
        }
        boolean enabled = RtsConfig.autoSleepAtNight;
        if (enabled != lastEnabled) {
            lastEnabled = enabled;
            bedCooldownUntilMs.clear();
            noBedUntilMs = 0L;
            scanCooldownTicks = 0;
            if (!enabled) {
                cancel(mc);
                return;
            }
        }
        if (!enabled) return;

        World world = mc.theWorld;
        EntityPlayer player = mc.thePlayer;
        boolean canRespawn = world.provider.canRespawnHere();
        boolean hasNoSky = world.provider.hasNoSky;
        boolean sleepWindow = Policy.isSleepWindow(world.getWorldTime(), world.isDaytime(), world.isThundering());

        if (!sleepWindow) {
            if (!bedCooldownUntilMs.isEmpty() || noBedUntilMs != 0L) {
                bedCooldownUntilMs.clear();
                noBedUntilMs = 0L;
            }
            if (isActive()) cancel(mc);
            return;
        }

        if (player.isPlayerSleeping()) {
            if (isActive()) {
                GtnhRtsMod.LOG.info("[AutoSleep] Player entered bed @{}", targetBed);
                cancel(mc);
            }
            return;
        }

        boolean guiOpen = mc.currentScreen != null || HeadlessContainerHelper.isServerContainerOpen(mc);
        boolean manualMove = isManualMovePressed(mc);

        if (isActive()) {
            if (!canRespawn || hasNoSky || player.isDead || player.isRiding() || guiOpen || manualMove || otherAutomationActive) {
                cancel(mc);
                return;
            }
            tickActive(mc);
            return;
        }

        if (!Policy.canStartAutoSleep(enabled, canRespawn, hasNoSky, false, player.isDead, player.isRiding(),
                guiOpen, manualMove, otherAutomationActive, world.getWorldTime(), world.isDaytime(), world.isThundering())) {
            return;
        }
        if (scanCooldownTicks > 0) {
            scanCooldownTicks--;
            return;
        }
        long now = System.currentTimeMillis();
        if (now < noBedUntilMs) return;
        scanCooldownTicks = SCAN_INTERVAL_TICKS;

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        BlockPos3 chosen = findBestNearbyBed(world, player, feet, now);
        if (chosen == null) {
            noBedUntilMs = now + NO_BED_COOLDOWN_MS;
            return;
        }
        targetBed = chosen;
        blockedStands.clear();
        phase = Phase.WALKING;
        phaseTicks = 0;
        NavigationEngine.get().setGoalAndPath(
                Goals.near(chosen, 2),
                RtsConfig.allowPathBreakBlocks,
                RtsConfig.allowPathPlaceBlocks,
                true);
        GtnhRtsMod.LOG.info("[AutoSleep] Heading to bed @{}", chosen);
    }

    private void tickActive(Minecraft mc) {
        World world = mc.theWorld;
        EntityPlayer player = mc.thePlayer;
        if (targetBed == null || !isBedBlock(world, targetBed.x, targetBed.y, targetBed.z, player)) {
            markBedCooldown(targetBed);
            cancel(mc);
            return;
        }
        phaseTicks++;
        switch (phase) {
            case WALKING, CLICKING -> {
                NavigationEngine nav = NavigationEngine.get();
                if (phaseTicks > WALK_TIMEOUT_TICKS) {
                    GtnhRtsMod.LOG.info("[AutoSleep] Timed out approaching bed @{}", targetBed);
                    markBedCooldown(targetBed);
                    cancel(mc);
                    return;
                }
                // 站位的射线只用于规划。停步后再按实际眼位和脚下高度复核一次，避免隔墙点击。
                InputOverrideHandler.AimHit aim = Policy.isWithinSleepClickRange(
                        player.posX, playerFeetY(player), player.posZ, targetBed)
                        ? InputOverrideHandler.findReachableBlockHit(mc, targetBed) : null;
                if (aim == null) {
                    if (nav.isBusy()) return;
                    if (!retryVisibleStand(mc, nav)) {
                        GtnhRtsMod.LOG.info("[AutoSleep] No reachable stand for bed @{} ({})", targetBed, nav.getState());
                        markBedCooldown(targetBed);
                        cancel(mc);
                    }
                    return;
                }
                if (phase == Phase.WALKING) {
                    nav.cancel();
                    nav.input().stopAll(mc);
                    phase = Phase.CLICKING;
                    return;
                }
                InputOverrideHandler.rightClickBlockWithSneak(mc, player.getHeldItem(), aim, false);
                phase = Phase.WAITING_SLEEP;
                phaseTicks = 0;
            }
            case WAITING_SLEEP -> {
                if (player.isPlayerSleeping()) {
                    GtnhRtsMod.LOG.info("[AutoSleep] Player sleeping @{}", targetBed);
                    cancel(mc);
                    return;
                }
                if (phaseTicks >= SLEEP_WAIT_TICKS) {
                    GtnhRtsMod.LOG.info("[AutoSleep] Did not enter sleep @{} (monsters nearby or occupied), cooling down", targetBed);
                    markBedCooldown(targetBed);
                    cancel(mc);
                }
            }
            case IDLE -> {}
        }
    }

    /** 到达附近仍可能被储罐等挡住。换位和停步复核共用本次找床的 300 tick 预算。 */
    private boolean retryVisibleStand(Minecraft mc, NavigationEngine nav) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!Policy.canRetryStand(nav.getState(), blockedStands, feet)) return false;
        blockedStands.add(feet);
        var visible = InputOverrideHandler.findLineOfSightStandCandidates(mc, targetBed, true);
        var stands = Policy.sleepStands(targetBed, visible, blockedStands,
                pos -> InputOverrideHandler.resolveStandSurfaceY(mc.theWorld, pos.x, pos.y, pos.z));
        if (stands.isEmpty()) return false;
        phase = Phase.WALKING;
        nav.setGoalAndPath(new Goals.VisibleStand(targetBed, stands),
                RtsConfig.allowPathBreakBlocks, RtsConfig.allowPathPlaceBlocks, true);
        return true;
    }

    private BlockPos3 findBestNearbyBed(World world, EntityPlayer player, BlockPos3 feet, long nowMs) {
        bedCooldownUntilMs.entrySet().removeIf(e -> e.getValue() <= nowMs);
        List<BlockPos3> heads = new ArrayList<>();
        List<BlockPos3> foots = new ArrayList<>();
        int minY = Math.max(1, feet.y - SEARCH_RADIUS_Y);
        int maxY = Math.min(254, feet.y + SEARCH_RADIUS_Y);
        int minCx = (feet.x - SEARCH_RADIUS_XZ) >> 4;
        int maxCx = (feet.x + SEARCH_RADIUS_XZ) >> 4;
        int minCz = (feet.z - SEARCH_RADIUS_XZ) >> 4;
        int maxCz = (feet.z + SEARCH_RADIUS_XZ) >> 4;

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                int baseX = cx << 4;
                int baseZ = cz << 4;
                if (StationRegistry.loadedStorageChunk(world, baseX, feet.y, baseZ) == null) continue;
                int startX = Math.max(baseX, feet.x - SEARCH_RADIUS_XZ);
                int endX = Math.min(baseX + 15, feet.x + SEARCH_RADIUS_XZ);
                int startZ = Math.max(baseZ, feet.z - SEARCH_RADIUS_XZ);
                int endZ = Math.min(baseZ + 15, feet.z + SEARCH_RADIUS_XZ);
                for (int y = minY; y <= maxY; y++) {
                    for (int x = startX; x <= endX; x++) {
                        for (int z = startZ; z <= endZ; z++) {
                            Block block = world.getBlock(x, y, z);
                            if (!isBedBlock(block, world, x, y, z, player)) continue;
                            BlockPos3 pos = new BlockPos3(x, y, z);
                            if (block instanceof BlockBed && !BlockBed.isBlockHeadOfBed(world.getBlockMetadata(x, y, z))) {
                                foots.add(pos);
                            } else {
                                heads.add(pos);
                            }
                        }
                    }
                }
            }
        }
        List<BlockPos3> deduped = new ArrayList<>(heads);
        for (BlockPos3 foot : foots) {
            boolean pairedWithHead = false;
            for (BlockPos3 head : heads) {
                if (Policy.isAdjacentBedHalf(foot, head)) {
                    pairedWithHead = true;
                    break;
                }
            }
            if (!pairedWithHead) deduped.add(foot);
        }
        Set<BlockPos3> cooled = new HashSet<>(bedCooldownUntilMs.keySet());
        return Policy.selectNearestBed(feet, deduped, cooled);
    }

    /** MC 1.7.10 客户端 player.posY 为眼高，床距高度判断必须按脚底 boundingBox.minY 计算。 */
    private static double playerFeetY(EntityPlayer player) {
        return player.boundingBox != null ? player.boundingBox.minY : player.posY;
    }

    private static boolean isBedBlock(World world, int x, int y, int z, EntityPlayer player) {
        if (StationRegistry.loadedStorageChunk(world, x, y, z) == null) return false;
        return isBedBlock(world.getBlock(x, y, z), world, x, y, z, player);
    }

    private static boolean isBedBlock(Block block, World world, int x, int y, int z, EntityPlayer player) {
        if (block == null) return false;
        if (block instanceof BlockBed) return true;
        try {
            return block.isBed(world, x, y, z, player);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean isManualMovePressed(Minecraft mc) {
        if (mc == null || mc.gameSettings == null) return false;
        return isPhysicalKeyDown(mc.gameSettings.keyBindForward)
                || isPhysicalKeyDown(mc.gameSettings.keyBindBack)
                || isPhysicalKeyDown(mc.gameSettings.keyBindLeft)
                || isPhysicalKeyDown(mc.gameSettings.keyBindRight)
                || isPhysicalKeyDown(mc.gameSettings.keyBindJump)
                || isPhysicalKeyDown(mc.gameSettings.keyBindSneak);
    }

    private static boolean isPhysicalKeyDown(net.minecraft.client.settings.KeyBinding key) {
        if (key == null) return false;
        int code = key.getKeyCode();
        if (code <= 0 || code >= org.lwjgl.input.Keyboard.KEYBOARD_SIZE) return false;
        try {
            return org.lwjgl.input.Keyboard.isCreated() && org.lwjgl.input.Keyboard.isKeyDown(code);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void markBedCooldown(BlockPos3 pos) {
        if (pos != null) {
            bedCooldownUntilMs.put(pos, System.currentTimeMillis() + BED_RETRY_COOLDOWN_MS);
        }
    }

    private void resetSession() {
        phase = Phase.IDLE;
        targetBed = null;
        phaseTicks = 0;
        scanCooldownTicks = 0;
        noBedUntilMs = 0L;
        bedCooldownUntilMs.clear();
        lastWorld = null;
        lastDimension = Integer.MIN_VALUE;
    }
}
