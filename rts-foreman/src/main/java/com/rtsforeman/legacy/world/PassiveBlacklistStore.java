package com.rtsforeman.legacy.world;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * 被动产线交互黑名单持久化存储（第 12 项功能）。
 *
 * <p>允许玩家将单台机器/仓室/箱子或整个三维包围盒区域（例如专属的乙烯 / 氧气 / 矿处 / 发电被动产线）
 * 标记为禁区，使 GTNH-RTS 的自动合成、仓库取物、背包清仓存入及收尾清理绝不触碰它们。</p>
 */
public final class PassiveBlacklistStore {
    public static final class Region {
        public final String label;
        public final int minX, minY, minZ;
        public final int maxX, maxY, maxZ;

        public Region(String label, int x1, int y1, int z1, int x2, int y2, int z2) {
            this.label = (label == null || label.trim().isEmpty())
                    ? RtsI18n.zhEn("被动产线区", "Passive Line Zone") : label.trim();
            this.minX = Math.min(x1, x2);
            this.minY = Math.min(y1, y2);
            this.minZ = Math.min(z1, z2);
            this.maxX = Math.max(x1, x2);
            this.maxY = Math.max(y1, y2);
            this.maxZ = Math.max(z1, z2);
        }

        public boolean contains(BlockPos3 pos) {
            return pos != null
                    && pos.x >= minX && pos.x <= maxX
                    && pos.y >= minY && pos.y <= maxY
                    && pos.z >= minZ && pos.z <= maxZ;
        }

        @Override
        public String toString() {
            return label + " [" + minX + "," + minY + "," + minZ + " -> " + maxX + "," + maxY + "," + maxZ + "]";
        }
    }

    private static final PassiveBlacklistStore INSTANCE = new PassiveBlacklistStore();

    private final Set<BlockPos3> blockedPositions = new LinkedHashSet<>();
    private final List<Region> blockedRegions = new ArrayList<>();
    private String loadedWorldKey = "";
    private int loadedDim = Integer.MIN_VALUE;
    private volatile int revision;

    private PassiveBlacklistStore() {}

    public static PassiveBlacklistStore get() {
        return INSTANCE;
    }

    public int getRevision() {
        return revision;
    }

    public synchronized void ensureLoadedFor(String worldKey, int dim) {
        if (worldKey == null) worldKey = "";
        if (worldKey.equals(loadedWorldKey) && dim == loadedDim) return;
        loadedWorldKey = worldKey;
        loadedDim = dim;
        blockedPositions.clear();
        blockedRegions.clear();
        File f = resolveFile(worldKey, dim);
        if (f != null && f.isFile()) {
            loadFromFile(f, blockedPositions, blockedRegions);
        }
        revision++;
    }

    public synchronized void clearAllInMemory() {
        blockedPositions.clear();
        blockedRegions.clear();
        loadedWorldKey = "";
        loadedDim = Integer.MIN_VALUE;
        revision++;
    }

    /** 若 {@code pos} 被直接拉黑，或位于任意被拉黑的被动产线区域内，则返回 true。 */
    public synchronized boolean isBlacklisted(BlockPos3 pos) {
        if (pos == null) return false;
        if (blockedPositions.contains(pos)) return true;
        for (Region r : blockedRegions) {
            if (r.contains(pos)) return true;
        }
        return false;
    }

    /** 若某个 {@link WorldStation}（或多方块结构所属的任意仓室/总线）处于黑名单中，则返回 true。 */
    public synchronized boolean isStationBlacklisted(WorldStation st) {
        if (st == null) return false;
        if (isBlacklisted(st.pos)) return true;
        if (isBlacklisted(st.telemetryPos)) return true;
        for (BlockPos3 p : st.inputBuses) if (isBlacklisted(p)) return true;
        for (BlockPos3 p : st.outputBuses) if (isBlacklisted(p)) return true;
        for (BlockPos3 p : st.inputHatches) if (isBlacklisted(p)) return true;
        for (BlockPos3 p : st.outputHatches) if (isBlacklisted(p)) return true;
        return false;
    }

    public void ensureLoadedCurrent() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.theWorld != null) {
                int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
                String wk = StorageCacheStore.resolveCurrentWorldKey(mc);
                ensureLoadedFor(wk, dim);
            }
        } catch (Throwable ignored) {}
    }

    /** 切换单方块黑名单状态并立即持久化落盘；返回切换后的最新黑名单状态。 */
    public synchronized boolean toggleBlock(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean nowBlocked;
        if (blockedPositions.contains(pos)) {
            blockedPositions.remove(pos);
            nowBlocked = false;
        } else {
            blockedPositions.add(pos);
            nowBlocked = true;
        }
        saveCurrent();
        return nowBlocked;
    }

    public synchronized void addBlock(BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (blockedPositions.add(pos)) {
            saveCurrent();
        }
    }

    public synchronized void removeBlock(BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (blockedPositions.remove(pos)) {
            saveCurrent();
        }
    }

    public synchronized void addRegion(Region region) {
        if (region == null) return;
        ensureLoadedCurrent();
        blockedRegions.add(region);
        saveCurrent();
    }

    public synchronized boolean removeRegionAt(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean removed = blockedRegions.removeIf(r -> r.contains(pos));
        if (removed) saveCurrent();
        return removed;
    }

    public synchronized boolean removeRegion(int index) {
        ensureLoadedCurrent();
        if (index < 0 || index >= blockedRegions.size()) return false;
        blockedRegions.remove(index);
        saveCurrent();
        return true;
    }

    public synchronized void clearRegions() {
        ensureLoadedCurrent();
        if (!blockedRegions.isEmpty()) {
            blockedRegions.clear();
            saveCurrent();
        }
    }

    public synchronized Set<BlockPos3> getBlockedPositions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(blockedPositions));
    }

    public synchronized List<Region> getBlockedRegions() {
        return Collections.unmodifiableList(new ArrayList<>(blockedRegions));
    }

    public synchronized int totalEntryCount() {
        return blockedPositions.size() + blockedRegions.size();
    }

    private void saveCurrent() {
        revision++;
        if (loadedWorldKey == null || loadedWorldKey.isEmpty() || loadedDim == Integer.MIN_VALUE) return;
        File f = resolveFile(loadedWorldKey, loadedDim);
        if (f != null) {
            saveToFile(f, blockedPositions, blockedRegions);
        }
    }

    private static File resolveFile(String worldKey, int dim) {
        if (worldKey == null || worldKey.isEmpty()) return null;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.mcDataDir == null) return null;
            File dir = new File(new File(mc.mcDataDir, "config/gtnhrts"), "blacklist");
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, worldKey + "_d" + dim + ".properties");
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void saveToFile(File file, Set<BlockPos3> positions, List<Region> regions) {
        Properties p = new Properties();
        StringBuilder pb = new StringBuilder();
        for (BlockPos3 pos : positions) {
            if (pb.length() > 0) pb.append(';');
            pb.append(pos.x).append(',').append(pos.y).append(',').append(pos.z);
        }
        p.setProperty("blocks", pb.toString());
        p.setProperty("regionCount", Integer.toString(regions.size()));
        for (int i = 0; i < regions.size(); i++) {
            Region r = regions.get(i);
            p.setProperty("region." + i + ".label", r.label);
            p.setProperty("region." + i + ".box",
                    r.minX + "," + r.minY + "," + r.minZ + "," + r.maxX + "," + r.maxY + "," + r.maxZ);
        }
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            p.store(w, "GTNH-RTS Passive Production Line Blacklist");
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[PassiveBlacklist] Save failed: {}", t.toString());
        }
    }

    public static void loadFromFile(File file, Set<BlockPos3> outPos, List<Region> outRegions) {
        Properties p = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(r);
            String rawBlocks = p.getProperty("blocks", "").trim();
            if (!rawBlocks.isEmpty()) {
                for (String tok : rawBlocks.split(";")) {
                    String[] xyz = tok.split(",");
                    if (xyz.length == 3) {
                        outPos.add(new BlockPos3(
                                Integer.parseInt(xyz[0].trim()),
                                Integer.parseInt(xyz[1].trim()),
                                Integer.parseInt(xyz[2].trim())));
                    }
                }
            }
            int rc = Integer.parseInt(p.getProperty("regionCount", "0").trim());
            for (int i = 0; i < rc; i++) {
                String lbl = p.getProperty("region." + i + ".label",
                        RtsI18n.zhEn("被动产线区", "Passive Line Zone"));
                String box = p.getProperty("region." + i + ".box", "").trim();
                String[] c = box.split(",");
                if (c.length == 6) {
                    outRegions.add(new Region(lbl,
                            Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim()),
                            Integer.parseInt(c[3].trim()), Integer.parseInt(c[4].trim()), Integer.parseInt(c[5].trim())));
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[PassiveBlacklist] Load failed: {}", t.toString());
        }
    }
}
