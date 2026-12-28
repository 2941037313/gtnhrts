package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.seedcracker.WorldFeatureScanner;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.world.MinecraftWorldView;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.features.mining.SurfaceOilSearch.*;

/** 已发现油池直达和无种子外出找油。扫描只读客户端已收到的区块，移动交给统一寻路器。 */
public final class SurfaceOilNavigation {
    private enum Mode { IDLE, SCAN, EXPLORE, VISIT }
    private final MiningManager manager;
    private Mode mode = Mode.IDLE;
    private World world;
    private EntityPlayer player;
    private WorldFeatureScanner scanner;
    private final Set<Long> scanned = new HashSet<>();
    private final ArrayDeque<Long> pending = new ArrayDeque<>();
    private final Set<BlockPos3> known = new HashSet<>();
    private List<BlockPos3> turns = List.of();
    private int radius, turn, failures, waiting, age;
    private long center, checkedRevision;
    private BlockPos3 target;
    private Goal route;
    private String status = "";

    SurfaceOilNavigation(MiningManager manager) { this.manager = manager; }

    public boolean active() { return mode != Mode.IDLE; }
    public boolean moving() { return mode == Mode.EXPLORE || mode == Mode.VISIT; }
    public String status() {
        return !active() || mode == Mode.VISIT ? status
                : status + " · " + scanned.size() + zhEn(" 个区块", " chunks");
    }

    public List<BlockPos3> pools() {
        return manager.dimensionId() == 0 ? manager.getSeedCracker().getScanner().surfaceOil() : List.of();
    }

    public String scan() { return start(Mode.SCAN, null); }
    public String explore() { return start(Mode.EXPLORE, null); }
    public String visit(BlockPos3 pool) {
        if (pool == null || !pools().contains(pool)) return zhEn("请刷新油池列表", "Refresh the pool list");
        return start(Mode.VISIT, pool);
    }

    private String start(Mode next, BlockPos3 point) {
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || mc.theWorld.provider == null
                || mc.theWorld.provider.dimensionId != 0 || manager.dimensionId() != 0)
            return zhEn("请在主世界使用地表找油", "Surface oil search is available in the Overworld");
        if (active()) return zhEn("请先停止当前找油任务", "Stop the current oil search first");
        var features = manager.getSeedCracker().getScanner();
        if (features.oilBlock() == null) return zhEn("未识别地表石油方块", "Surface oil block unavailable");
        if (next != Mode.SCAN && TaskManager.get().terminalBusy())
            return zhEn("请先结束当前任务或导航", "Finish the current task or route first");
        mode = next;
        world = mc.theWorld;
        player = mc.thePlayer;
        scanner = features;
        target = point;
        turn = failures = age = waiting = 0;
        checkedRevision = -1;
        center = Long.MIN_VALUE;
        radius = Math.max(2, Math.min(6, mc.gameSettings.renderDistanceChunks - 1));
        if (next == Mode.EXPLORE) {
            known.addAll(pools());
            turns = turns(InputOverrideHandler.getPlayerFeet(mc.thePlayer), radius);
        }
        status = point == null ? zhEn("扫描附近的地表石油", "Scanning nearby terrain")
                : zhEn("前往油池岸边 ", "Heading to shore ") + point;
        return status;
    }

    private void releaseRoute() {
        if (route != null && NavigationEngine.get().ownsGoal(route)) NavigationEngine.get().cancel();
        route = null;
    }

    void reset() {
        releaseRoute();
        mode = Mode.IDLE;
        world = null;
        player = null;
        scanner = null;
        scanned.clear();
        pending.clear();
        known.clear();
        turns = List.of();
        target = null;
        status = "";
    }

    public String stop() {
        reset();
        return status = zhEn("已停止寻找地表石油", "Surface oil search stopped");
    }

    private void finish(String message, boolean ok) {
        reset();
        status = message;
        MuoniumIslandBridge.publishNotice(zhEn("地表石油", "Surface oil"), message, ok ? "ok" : "warn");
    }

    private void begin(Goal goal) {
        route = goal;
        NavigationEngine.get().setGoalAndPath(goal, false, false, true, goal.requiresGround());
    }

    private static long chunkKey(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }

    /** 中心变化只需扫描新进入视野的区块。区块尚未到客户端时不标为已扫。 */
    private void scanAround(BlockPos3 feet) {
        int cx = feet.x >> 4, cz = feet.z >> 4;
        long here = chunkKey(cx, cz);
        if (here != center || pending.isEmpty() && age % 20 == 0) {
            center = here;
            pending.clear();
            for (int r = 0; r <= radius; r++) {
                for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    long key = chunkKey(cx + dx, cz + dz);
                    if (!scanned.contains(key)) pending.addLast(key);
                }
            }
        }
        for (int i = 0; i < 10 && !pending.isEmpty(); i++) {
            long key = pending.removeFirst();
            if (scanner.scanSurfaceOil(world, (int) (key >> 32), (int) key)) scanned.add(key);
        }
    }

    void tick(Minecraft mc) {
        if (!active()) return;
        if (mc == null || world != mc.theWorld || player != mc.thePlayer || player.isDead || player.getHealth() <= 0
                || world.provider == null || world.provider.dimensionId != 0) {
            reset();
            return;
        }
        var engine = NavigationEngine.get();
        if (moving() && (engine.isBusy() && !engine.ownsGoal(route)
                || route != null && !engine.ownsGoal(route) && engine.getState() == NavigationEngine.State.IDLE)) {
            stop();
            return;
        }
        age++;
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (mode != Mode.VISIT) scanAround(feet);
        if (mode == Mode.SCAN) {
            if (pending.isEmpty()) finish(zhEn("扫描完成，已记录 ", "Scan complete · ") + pools().size()
                    + zhEn(" 处油池", " pools recorded"), true);
            return;
        }
        if (mode == Mode.EXPLORE && target == null) {
            if (turn == 0 && !pending.isEmpty()) return;
            if (checkedRevision != scanner.surveyRevision()) {
                checkedRevision = scanner.surveyRevision();
                target = pools().stream().filter(p -> !known.contains(p))
                        .min(Comparator.comparingLong(p -> distanceSq(p, feet))).orElse(null);
                if (target != null) {
                    known.add(target);
                    status = zhEn("发现油池，前往岸边 ", "Pool found · Heading to shore ") + target;
                    releaseRoute();
                }
            }
            if (target == null) {
                exploreNext(feet, engine);
                return;
            }
        }
        approach(feet, engine);
    }

    private void exploreNext(BlockPos3 feet, NavigationEngine engine) {
        if (route != null) {
            if (engine.ownsGoal(route) && distanceSq(feet, turns.get(turn - 1)) > 10 * 10) return;
            if (engine.getState() == NavigationEngine.State.FAILED) {
                if (++failures >= 3) {
                    finish(zhEn("连续三段路线不可达，请换个地方再找", "Three routes blocked. Try another starting point."), false);
                    return;
                }
            } else failures = 0;
        }
        if (turn >= turns.size()) {
            if (pending.isEmpty()) finish(zhEn("附近未找到可到达的新油池", "No new reachable oil pools nearby"), false);
            return;
        }
        var next = turns.get(turn++);
        status = zhEn("向外找油 · 第 ", "Searching outward · ") + turn + "/" + turns.size() + zhEn(" 段", "");
        begin(new Approach(next.x, next.z, 6));
    }

    private void unavailable(String why) {
        if (mode == Mode.VISIT) {
            finish(why + " " + target, false);
            return;
        }
        releaseRoute();
        target = null;
        waiting = 0;
        checkedRevision = -1;
        // 回到被发现油池打断的这一段，不能跳过未扫描的整条边。
        if (turn > 0) turn--;
        status = why + zhEn("，继续找油", " · Continuing search");
    }

    private void approach(BlockPos3 feet, NavigationEngine engine) {
        if (route instanceof Shore shore) {
            if (engine.ownsGoal(route)) return;
            if (engine.getState() == NavigationEngine.State.ARRIVED
                    && shore.canFinishAt(MinecraftWorldView.liveStops(world), feet, player.onGround)
                    && banks(new LoadedSurface(world, scanner.oilBlock()), target).contains(feet)) {
                finish(zhEn("已在油池岸边落地 ", "On the shore at ") + feet, true);
            } else unavailable(zhEn("未能在岸边站稳", "Could not reach a safe shore"));
            return;
        }
        var terrain = new LoadedSurface(world, scanner.oilBlock());
        if (distanceSq(feet, target) <= 40 * 40 && terrain.loaded(target.x, target.z)) {
            // 没有岸边的大片油面只需间隔几刻重新检查，给相邻区块留出加载时间。
            if (++waiting < 40 && waiting % 5 != 1) return;
            var landing = banks(terrain, target);
            if (!landing.isEmpty()) {
                begin(new Shore(target, landing));
                return;
            }
            // 等边界区块和液体更新，不能把尚未加载的水面当作消失的油池。
            if (waiting >= 40) unavailable(terrain.oil(target.x, target.z) < 1
                    ? zhEn("原位置已看不到石油", "Oil no longer visible here")
                    : zhEn("油池周围没有安全的干燥岸边", "No dry, safe shore nearby"));
            return;
        }
        if (route == null) begin(new Approach(target.x, target.z, 12));
        else if (!engine.ownsGoal(route) && ++waiting >= 40)
            unavailable(zhEn("未能接近油池", "Cannot approach oil pool"));
    }

    static final class LoadedSurface implements Surface {
        private final World world;
        private final Block oil;
        private final Goal.StopView stops;

        LoadedSurface(World world, Block oil) {
            this.world = world;
            this.oil = oil;
            stops = MinecraftWorldView.liveStops(world);
        }

        private Chunk chunk(int x, int z) {
            if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4)) return null;
            var c = world.getChunkFromChunkCoords(x >> 4, z >> 4);
            return c != null && c.isChunkLoaded && !c.isEmpty() ? c : null;
        }

        boolean loaded(int x, int z) { return chunk(x, z) != null; }

        @Override public int oil(int x, int z) {
            var c = chunk(x, z);
            if (c == null) return -1;
            int y = c.getHeightValue(x & 15, z & 15) - 1;
            return y > 0 && y < 255 && c.getBlock(x & 15, y, z & 15) == oil ? y : -1;
        }

        @Override public int feet(int x, int z) {
            var c = chunk(x, z);
            if (c == null) return -1;
            int y = c.getHeightValue(x & 15, z & 15);
            if (y < 1 || y > 254) return -1;
            var floor = c.getBlock(x & 15, y - 1, z & 15);
            if (floor == oil || floor.getMaterial().isLiquid() || floor.getMaterial() == Material.leaves) return -1;
            return stops.isSafeGround(x, y, z) && !stops.isDoorway(x, y, z) ? y : -1;
        }
    }
}
