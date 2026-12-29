package com.rtsforeman.legacy.ai;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 地图「路径 / 历史足迹」采样（只读玩家位置，不影响操作）。
 *
 * <ul>
 *   <li>每 250ms 最多采样一次：玩家所在的方块变了就记一个点。</li>
 *   <li>连续记录成一条足迹；超过 30s 没动过 / 换维度 / 换世界后，下一个点带 start 标记
 *       （页面上断开成新的一段，不会从一个地点直线连到另一个地点）。</li>
 *   <li>环形缓冲：最多 {@link #MAX_POINTS} 个点，满了扔最旧的。</li>
 * </ul>
 *
 * <p>由 ClientEventRegistrar 按 {@code @SubscribeEvent} + {@code static get()} 自动注册。</p>
 */
public final class MapTrailTracker {
    public static final int MAX_POINTS = 4000;
    public static final long SAMPLE_INTERVAL_MS = 250L;
    public static final long SEGMENT_GAP_MS = 30_000L;

    private static final MapTrailTracker INSTANCE = new MapTrailTracker();

    public static MapTrailTracker get() {
        return INSTANCE;
    }

    public static final class Point {
        public final int x;
        public final int y;
        public final int z;
        public final long t;
        public final boolean start;

        Point(int x, int y, int z, long t, boolean start) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.t = t;
            this.start = start;
        }
    }

    private final ArrayDeque<Point> points = new ArrayDeque<>();
    private long lastSampleAt;
    private int lastX;
    private int lastY;
    private int lastZ;
    private boolean hasLast;
    private int lastDim = Integer.MIN_VALUE;
    private String lastWorld = "";

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;
        try {
            sample(Minecraft.getMinecraft(), System.currentTimeMillis());
        } catch (Throwable ignored) {
            // 采样失败绝不能影响 tick
        }
    }

    synchronized void sample(Minecraft mc, long now) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
        if (now - lastSampleAt < SAMPLE_INTERVAL_MS) return;
        lastSampleAt = now;
        int dim = mc.theWorld.provider == null ? 0 : mc.theWorld.provider.dimensionId;
        String world = "";
        try {
            world = mc.theWorld.getWorldInfo() == null ? "" : mc.theWorld.getWorldInfo().getWorldName();
            if (world == null) world = "";
        } catch (Throwable ignored) {
        }
        int x = (int) Math.floor(mc.thePlayer.posX);
        int y = (int) Math.floor(mc.thePlayer.posY);
        int z = (int) Math.floor(mc.thePlayer.posZ);
        record(dim, world, x, y, z, now);
    }

    /** 纯逻辑采样（无 Minecraft 依赖，可测）：换维度/换世界清空；方块变了才记点；空档超 30s 新开一段。 */
    synchronized boolean record(int dim, String world, int x, int y, int z, long now) {
        if (world == null) world = "";
        if (dim != lastDim || !world.equals(lastWorld)) {
            points.clear();
            hasLast = false;
            lastDim = dim;
            lastWorld = world;
        }
        if (hasLast && x == lastX && y == lastY && z == lastZ) return false;
        long prevT = points.isEmpty() ? 0L : points.peekLast().t;
        boolean start = !hasLast || prevT == 0L || now - prevT > SEGMENT_GAP_MS;
        points.addLast(new Point(x, y, z, now, start));
        while (points.size() > MAX_POINTS) points.removeFirst();
        lastX = x;
        lastY = y;
        lastZ = z;
        hasLast = true;
        return true;
    }

    public synchronized List<Point> snapshot() {
        return new ArrayList<>(points);
    }

    public synchronized void clear() {
        points.clear();
        hasLast = false;
    }

    public synchronized int size() {
        return points.size();
    }
}
