package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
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
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

/**
 * Runtime-adjustable Storage Read Range &amp; Blacklist / Whitelist / Hybrid Access Filter.
 *
 * <p>Controls which chests, drawers, barrels, and terminals GTNH-RTS is allowed to scan,
 * aggregate into available stock, fetch from, and deposit into — without requiring restarts.</p>
 *
 * <ul>
 *   <li><b>{@link StorageFilterMode#BLACKLIST}</b>: Reads all storage containers within
 *       {@code (storageScanRadius, storageScanVerticalRadius)} EXCEPT those in the storage blacklist
 *       or {@link PassiveBlacklistStore}.</li>
 *   <li><b>{@link StorageFilterMode#WHITELIST}</b>: Reads ONLY storage containers matching the
 *       storage whitelist (individual blocks or 3D regions), optionally bounded by scan radius
 *       ({@link #isWhitelistRespectsRange()}).</li>
 *   <li><b>{@link StorageFilterMode#HYBRID}</b>: Combines whitelist and blacklist with blacklist
 *       always winning:
 *       <ul>
 *         <li>{@code hybridIncludeInRange == false} (default): Whitelist area/blocks MINUS blacklisted
 *             cutouts (gracefully falls back to in-range non-blacklisted when whitelist is empty).</li>
 *         <li>{@code hybridIncludeInRange == true}: In-range non-blacklisted containers PLUS any
 *             out-of-range whitelisted containers (still excluding blacklisted ones).</li>
 *       </ul>
 *   </li>
 * </ul>
 */
public final class StorageAccessConfig {

    public enum StorageFilterMode {
        BLACKLIST,
        WHITELIST,
        HYBRID;

        public static StorageFilterMode fromString(String raw) {
            if (raw == null) return BLACKLIST;
            String s = raw.trim().toUpperCase(Locale.ROOT);
            for (StorageFilterMode m : values()) {
                if (m.name().equals(s)) return m;
            }
            return BLACKLIST;
        }
    }

    private static final StorageAccessConfig INSTANCE = new StorageAccessConfig();

    private final Set<BlockPos3> whitelistPositions = new LinkedHashSet<>();
    private final List<PassiveBlacklistStore.Region> whitelistRegions = new ArrayList<>();
    private final Set<BlockPos3> blacklistPositions = new LinkedHashSet<>();
    private final List<PassiveBlacklistStore.Region> blacklistRegions = new ArrayList<>();

    private StorageFilterMode filterMode = StorageFilterMode.fromString(RtsConfig.defaultStorageFilterMode);
    private int storageScanRadius = Math.max(4, Math.min(256, RtsConfig.storageScanRadius));
    private int storageScanVerticalRadius = Math.max(0, Math.min(128, RtsConfig.storageScanVerticalRadius));
    private boolean whitelistRespectsRange = true;
    private boolean hybridIncludeInRange = false;
    private boolean allowAe2WirelessInWhitelistMode = true;

    private String loadedWorldKey = "";
    private int loadedDim = Integer.MIN_VALUE;
    private final File isolatedTestFile;
    private volatile int revision = 1;

    private StorageAccessConfig() {
        this.isolatedTestFile = null;
    }

    private StorageAccessConfig(File isolatedFile) {
        this.isolatedTestFile = isolatedFile;
        if (isolatedFile != null && isolatedFile.isFile()) {
            loadFromFile(isolatedFile);
        }
    }

    public static StorageAccessConfig get() {
        return INSTANCE;
    }

    /** Monotonically increasing revision counter incremented whenever storage access rules mutate. */
    public int getRevision() {
        return revision;
    }

    /** Creates a standalone file-backed instance for headless unit tests without touching global state or Minecraft. */
    public static StorageAccessConfig createIsolatedForTest(File file) {
        return new StorageAccessConfig(file);
    }

    public synchronized void ensureLoadedFor(String worldKey, int dim) {
        if (isolatedTestFile != null) return;
        if (worldKey == null) worldKey = "";
        if (worldKey.equals(loadedWorldKey) && dim == loadedDim) return;
        loadedWorldKey = worldKey;
        loadedDim = dim;
        resetInMemoryToDefaults();
        File f = resolveFile(worldKey, dim);
        if (f != null && f.isFile()) {
            loadFromFile(f);
        }
    }

    public synchronized void clearMemory() {
        if (isolatedTestFile != null) return;
        loadedWorldKey = "";
        loadedDim = Integer.MIN_VALUE;
        resetInMemoryToDefaults();
    }

    private void resetInMemoryToDefaults() {
        whitelistPositions.clear();
        whitelistRegions.clear();
        blacklistPositions.clear();
        blacklistRegions.clear();
        filterMode = StorageFilterMode.fromString(RtsConfig.defaultStorageFilterMode);
        storageScanRadius = Math.max(4, Math.min(256, RtsConfig.storageScanRadius));
        storageScanVerticalRadius = Math.max(0, Math.min(128, RtsConfig.storageScanVerticalRadius));
        whitelistRespectsRange = true;
        hybridIncludeInRange = false;
        allowAe2WirelessInWhitelistMode = true;
        revision++;
    }

    public void ensureLoadedCurrent() {
        if (isolatedTestFile != null) return;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.theWorld != null) {
                int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
                String wk = StorageCacheStore.resolveCurrentWorldKey(mc);
                ensureLoadedFor(wk, dim);
            }
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    //  Adjustable Range & Mode API (clean backend API for UI & commands)
    // -------------------------------------------------------------------------

    public synchronized int getStorageScanRadius() {
        return storageScanRadius;
    }

    public synchronized void setStorageScanRadius(int radius) {
        ensureLoadedCurrent();
        int clamped = Math.max(4, Math.min(256, radius));
        this.storageScanRadius = clamped;
        if (isolatedTestFile == null) {
            RtsConfig.setStorageScanRadius(clamped);
        }
        saveCurrent();
    }

    public synchronized int getStorageScanVerticalRadius() {
        return storageScanVerticalRadius;
    }

    public synchronized void setStorageScanVerticalRadius(int verticalRadius) {
        ensureLoadedCurrent();
        int clamped = Math.max(0, Math.min(128, verticalRadius));
        this.storageScanVerticalRadius = clamped;
        if (isolatedTestFile == null) {
            RtsConfig.setStorageScanVerticalRadius(clamped);
        }
        saveCurrent();
    }

    public synchronized StorageFilterMode getFilterMode() {
        return filterMode;
    }

    public synchronized void setFilterMode(StorageFilterMode mode) {
        ensureLoadedCurrent();
        this.filterMode = mode != null ? mode : StorageFilterMode.BLACKLIST;
        if (isolatedTestFile == null) {
            RtsConfig.defaultStorageFilterMode = this.filterMode.name();
            RtsConfig.save();
        }
        saveCurrent();
    }

    public synchronized StorageFilterMode cycleFilterMode() {
        StorageFilterMode[] vals = StorageFilterMode.values();
        StorageFilterMode next = vals[(filterMode.ordinal() + 1) % vals.length];
        setFilterMode(next);
        return next;
    }

    public synchronized boolean isWhitelistRespectsRange() {
        return whitelistRespectsRange;
    }

    public synchronized void setWhitelistRespectsRange(boolean respectsRange) {
        ensureLoadedCurrent();
        this.whitelistRespectsRange = respectsRange;
        saveCurrent();
    }

    public synchronized boolean isHybridIncludeInRange() {
        return hybridIncludeInRange;
    }

    public synchronized void setHybridIncludeInRange(boolean includeInRange) {
        ensureLoadedCurrent();
        this.hybridIncludeInRange = includeInRange;
        saveCurrent();
    }

    public synchronized boolean isAllowAe2WirelessInWhitelistMode() {
        return allowAe2WirelessInWhitelistMode;
    }

    public synchronized void setAllowAe2WirelessInWhitelistMode(boolean allow) {
        ensureLoadedCurrent();
        this.allowAe2WirelessInWhitelistMode = allow;
        saveCurrent();
    }

    // -------------------------------------------------------------------------
    //  Whitelist & Blacklist Entry Management
    // -------------------------------------------------------------------------

    public synchronized boolean toggleWhitelistBlock(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean added;
        if (whitelistPositions.contains(pos)) {
            whitelistPositions.remove(pos);
            added = false;
        } else {
            whitelistPositions.add(pos);
            added = true;
        }
        saveCurrent();
        return added;
    }

    public synchronized void addWhitelistBlock(BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (whitelistPositions.add(pos)) saveCurrent();
    }

    public synchronized void removeWhitelistBlock(BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (whitelistPositions.remove(pos)) saveCurrent();
    }

    public synchronized void addWhitelistRegion(PassiveBlacklistStore.Region region) {
        if (region == null) return;
        ensureLoadedCurrent();
        whitelistRegions.add(region);
        saveCurrent();
    }

    public synchronized boolean removeWhitelistRegionAt(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean removed = whitelistRegions.removeIf(r -> r.contains(pos));
        if (removed) saveCurrent();
        return removed;
    }

    public synchronized boolean removeWhitelistRegion(int index) {
        ensureLoadedCurrent();
        if (index < 0 || index >= whitelistRegions.size()) return false;
        whitelistRegions.remove(index);
        saveCurrent();
        return true;
    }

    public synchronized void clearWhitelist() {
        ensureLoadedCurrent();
        if (!whitelistPositions.isEmpty() || !whitelistRegions.isEmpty()) {
            whitelistPositions.clear();
            whitelistRegions.clear();
            saveCurrent();
        }
    }

    public synchronized boolean toggleBlacklistBlock(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean added;
        if (blacklistPositions.contains(pos)) {
            blacklistPositions.remove(pos);
            added = false;
        } else {
            blacklistPositions.add(pos);
            added = true;
        }
        saveCurrent();
        return added;
    }

    public synchronized void addBlacklistBlock(BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (blacklistPositions.add(pos)) saveCurrent();
    }

    public synchronized void removeBlacklistBlock(BlockPos3 pos) {
        if (pos == null) return;
        ensureLoadedCurrent();
        if (blacklistPositions.remove(pos)) saveCurrent();
    }

    public synchronized void addBlacklistRegion(PassiveBlacklistStore.Region region) {
        if (region == null) return;
        ensureLoadedCurrent();
        blacklistRegions.add(region);
        saveCurrent();
    }

    public synchronized boolean removeBlacklistRegionAt(BlockPos3 pos) {
        if (pos == null) return false;
        ensureLoadedCurrent();
        boolean removed = blacklistRegions.removeIf(r -> r.contains(pos));
        if (removed) saveCurrent();
        return removed;
    }

    public synchronized boolean removeBlacklistRegion(int index) {
        ensureLoadedCurrent();
        if (index < 0 || index >= blacklistRegions.size()) return false;
        blacklistRegions.remove(index);
        saveCurrent();
        return true;
    }

    public synchronized void clearBlacklist() {
        ensureLoadedCurrent();
        if (!blacklistPositions.isEmpty() || !blacklistRegions.isEmpty()) {
            blacklistPositions.clear();
            blacklistRegions.clear();
            saveCurrent();
        }
    }

    public synchronized Set<BlockPos3> getWhitelistPositions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(whitelistPositions));
    }

    public synchronized List<PassiveBlacklistStore.Region> getWhitelistRegions() {
        return Collections.unmodifiableList(new ArrayList<>(whitelistRegions));
    }

    public synchronized Set<BlockPos3> getBlacklistPositions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(blacklistPositions));
    }

    public synchronized List<PassiveBlacklistStore.Region> getBlacklistRegions() {
        return Collections.unmodifiableList(new ArrayList<>(blacklistRegions));
    }

    public synchronized boolean isInStorageWhitelist(BlockPos3 pos) {
        if (pos == null) return false;
        if (whitelistPositions.contains(pos)) return true;
        for (PassiveBlacklistStore.Region r : whitelistRegions) {
            if (r.contains(pos)) return true;
        }
        return false;
    }

    public synchronized boolean isInStorageBlacklist(BlockPos3 pos) {
        if (pos == null) return false;
        if (blacklistPositions.contains(pos)) return true;
        for (PassiveBlacklistStore.Region r : blacklistRegions) {
            if (r.contains(pos)) return true;
        }
        return false;
    }

    public synchronized boolean hasAnyWhitelistEntries() {
        return !whitelistPositions.isEmpty() || !whitelistRegions.isEmpty();
    }

    // -------------------------------------------------------------------------
    //  Core Storage Access Predicate (Pure-Java Testable!)
    // -------------------------------------------------------------------------

    /** Live check combining range, BLACKLIST/WHITELIST/HYBRID mode, PassiveBlacklistStore, and ProductionLineStore. */
    public synchronized boolean isStorageReadable(BlockPos3 pos, BlockPos3 playerFeet) {
        if (pos == null) return false;
        boolean isWireless = WorldStation.AE2_WIRELESS_POS.equals(pos)
                || WorldStation.isVirtualBackpackPos(pos);
        if (!isWireless && isolatedTestFile == null) {
            if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
                return false;
            }
        }
        boolean passiveBlacklisted = (!isWireless && isolatedTestFile == null)
                && PassiveBlacklistStore.get().isBlacklisted(pos);
        boolean blacklisted = isInStorageBlacklist(pos) || passiveBlacklisted;
        boolean whitelisted = isInStorageWhitelist(pos);
        return evaluateStorageAccess(
                pos,
                playerFeet,
                storageScanRadius,
                storageScanVerticalRadius,
                filterMode,
                whitelisted,
                blacklisted,
                hasAnyWhitelistEntries(),
                whitelistRespectsRange,
                hybridIncludeInRange,
                allowAe2WirelessInWhitelistMode);
    }

    /** Pure headless-testable storage access rule evaluator. */
    public static boolean evaluateStorageAccess(BlockPos3 pos,
                                                BlockPos3 playerFeet,
                                                int radius,
                                                int verticalRadius,
                                                StorageFilterMode mode,
                                                boolean isWhitelisted,
                                                boolean isBlacklisted,
                                                boolean hasAnyWhitelistEntries,
                                                boolean whitelistRespectsRange,
                                                boolean hybridIncludeInRange,
                                                boolean allowAe2WirelessInWhitelistMode) {
        if (pos == null) return false;
        StorageFilterMode m = mode != null ? mode : StorageFilterMode.BLACKLIST;

        if (WorldStation.AE2_WIRELESS_POS.equals(pos)
                || WorldStation.isVirtualBackpackPos(pos)) {
            if (isBlacklisted) return false;
            if (WorldStation.AE2_WIRELESS_POS.equals(pos)
                    && m == StorageFilterMode.WHITELIST && !allowAe2WirelessInWhitelistMode) return false;
            return true;
        }

        boolean withinRange = isWithinStorageRange(pos, playerFeet, radius, verticalRadius);
        switch (m) {
            case BLACKLIST:
                return withinRange && !isBlacklisted;
            case WHITELIST:
                return isWhitelisted && (!whitelistRespectsRange || withinRange);
            case HYBRID:
                if (isBlacklisted) return false;
                if (isWhitelisted) {
                    return hybridIncludeInRange || !whitelistRespectsRange || withinRange;
                }
                if (hybridIncludeInRange) {
                    return withinRange;
                }
                return !hasAnyWhitelistEntries && withinRange;
            default:
                return withinRange && !isBlacklisted;
        }
    }

    /** Checks horizontal/spherical + optional vertical Y radius around {@code playerFeet}. */
    public static boolean isWithinStorageRange(BlockPos3 pos, BlockPos3 playerFeet, int radius, int verticalRadius) {
        if (pos == null) return false;
        if (playerFeet == null) return true;
        int r = Math.max(1, radius);
        long dx = (long) pos.x - playerFeet.x;
        long dy = (long) pos.y - playerFeet.y;
        long dz = (long) pos.z - playerFeet.z;
        long rSq = (long) r * (long) r;
        if (verticalRadius > 0) {
            return (dx * dx + dz * dz) <= rSq && Math.abs(dy) <= verticalRadius;
        }
        return (dx * dx + dy * dy + dz * dz) <= rSq;
    }

    public synchronized String getStatusSummary() {
        return "mode=" + filterMode
                + ", radius=" + storageScanRadius
                + ", vRadius=" + storageScanVerticalRadius
                + ", wlRespectRange=" + whitelistRespectsRange
                + ", hybridInRange=" + hybridIncludeInRange
                + ", allowAe2InWl=" + allowAe2WirelessInWhitelistMode
                + ", wlBlocks=" + whitelistPositions.size()
                + ", wlRegions=" + whitelistRegions.size()
                + ", blBlocks=" + blacklistPositions.size()
                + ", blRegions=" + blacklistRegions.size();
    }

    // -------------------------------------------------------------------------
    //  Persistence
    // -------------------------------------------------------------------------

    private void saveCurrent() {
        revision++;
        File f = isolatedTestFile != null ? isolatedTestFile : resolveFile(loadedWorldKey, loadedDim);
        if (f != null) {
            saveToFile(f);
        }
    }

    private static File resolveFile(String worldKey, int dim) {
        if (worldKey == null || worldKey.isEmpty() || dim == Integer.MIN_VALUE) return null;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.mcDataDir == null) return null;
            File dir = new File(new File(mc.mcDataDir, "config/gtnhrts"), "storage_filter");
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, worldKey + "_d" + dim + ".properties");
        } catch (Throwable ignored) {
            return null;
        }
    }

    public synchronized void saveToFile(File file) {
        if (file == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();

        Properties p = new Properties();
        p.setProperty("mode", filterMode.name());
        p.setProperty("radius", Integer.toString(storageScanRadius));
        p.setProperty("verticalRadius", Integer.toString(storageScanVerticalRadius));
        p.setProperty("whitelistRespectsRange", Boolean.toString(whitelistRespectsRange));
        p.setProperty("hybridIncludeInRange", Boolean.toString(hybridIncludeInRange));
        p.setProperty("allowAe2WirelessInWhitelistMode", Boolean.toString(allowAe2WirelessInWhitelistMode));
        p.setProperty("whitelistBlocks", serializePositions(whitelistPositions));
        p.setProperty("blacklistBlocks", serializePositions(blacklistPositions));
        serializeRegions(p, "whitelistRegion", whitelistRegions);
        serializeRegions(p, "blacklistRegion", blacklistRegions);

        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            p.store(w, "GTNH-RTS Adjustable Storage Range & Whitelist/Blacklist/Hybrid Config");
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageAccessConfig] Save failed: {}", t.toString());
        }
    }

    public synchronized void loadFromFile(File file) {
        if (file == null || !file.isFile()) return;
        Properties p = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(r);
            filterMode = StorageFilterMode.fromString(p.getProperty("mode", RtsConfig.defaultStorageFilterMode));
            storageScanRadius = Math.max(4, Math.min(256,
                    parseInt(p.getProperty("radius"), RtsConfig.storageScanRadius)));
            storageScanVerticalRadius = Math.max(0, Math.min(128,
                    parseInt(p.getProperty("verticalRadius"), RtsConfig.storageScanVerticalRadius)));
            whitelistRespectsRange = Boolean.parseBoolean(p.getProperty("whitelistRespectsRange", "true"));
            hybridIncludeInRange = Boolean.parseBoolean(p.getProperty("hybridIncludeInRange", "false"));
            allowAe2WirelessInWhitelistMode = Boolean.parseBoolean(
                    p.getProperty("allowAe2WirelessInWhitelistMode", "true"));

            whitelistPositions.clear();
            parsePositions(p.getProperty("whitelistBlocks", ""), whitelistPositions);
            blacklistPositions.clear();
            parsePositions(p.getProperty("blacklistBlocks", ""), blacklistPositions);
            whitelistRegions.clear();
            parseRegions(p, "whitelistRegion", whitelistRegions,
                    RtsI18n.zhEn("白名单仓储区", "Whitelist Storage Zone"));
            blacklistRegions.clear();
            parseRegions(p, "blacklistRegion", blacklistRegions,
                    RtsI18n.zhEn("黑名单仓储区", "Blacklist Storage Zone"));
            revision++;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageAccessConfig] Load failed: {}", t.toString());
        }
    }

    private static String serializePositions(Set<BlockPos3> set) {
        StringBuilder sb = new StringBuilder();
        for (BlockPos3 pos : set) {
            if (sb.length() > 0) sb.append(';');
            sb.append(pos.x).append(',').append(pos.y).append(',').append(pos.z);
        }
        return sb.toString();
    }

    private static void parsePositions(String raw, Set<BlockPos3> out) {
        if (raw == null || raw.trim().isEmpty()) return;
        for (String tok : raw.trim().split(";")) {
            String[] xyz = tok.split(",");
            if (xyz.length == 3) {
                try {
                    out.add(new BlockPos3(
                            Integer.parseInt(xyz[0].trim()),
                            Integer.parseInt(xyz[1].trim()),
                            Integer.parseInt(xyz[2].trim())));
                } catch (NumberFormatException ignored) {}
            }
        }
    }

    private static void serializeRegions(Properties p, String prefix, List<PassiveBlacklistStore.Region> list) {
        p.setProperty(prefix + "Count", Integer.toString(list.size()));
        for (int i = 0; i < list.size(); i++) {
            PassiveBlacklistStore.Region r = list.get(i);
            p.setProperty(prefix + "." + i + ".label", r.label);
            p.setProperty(prefix + "." + i + ".box",
                    r.minX + "," + r.minY + "," + r.minZ + "," + r.maxX + "," + r.maxY + "," + r.maxZ);
        }
    }

    private static void parseRegions(Properties p, String prefix, List<PassiveBlacklistStore.Region> out, String defLabel) {
        int count = parseInt(p.getProperty(prefix + "Count"), 0);
        for (int i = 0; i < count; i++) {
            String lbl = p.getProperty(prefix + "." + i + ".label", defLabel);
            String box = p.getProperty(prefix + "." + i + ".box", "").trim();
            String[] c = box.split(",");
            if (c.length == 6) {
                try {
                    out.add(new PassiveBlacklistStore.Region(lbl,
                            Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim()),
                            Integer.parseInt(c[3].trim()), Integer.parseInt(c[4].trim()), Integer.parseInt(c[5].trim())));
                } catch (NumberFormatException ignored) {}
            }
        }
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
