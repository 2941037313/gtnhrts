package com.gtnhrts.crops;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.ItemKey;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Pure-client persistent per-world/dimension store for player-designated {@link CropsFarmZone}s.
 *
 * <p>Persists atomically to {@code config/gtnhrts/crops_zones/<worldKey>_d<dim>.properties}.
 * Designed with a clean public API for direct invocation by the player's custom RTS UI.</p>
 */
public final class CropsFarmZoneStore {
    private static final CropsFarmZoneStore INSTANCE = new CropsFarmZoneStore();

    private final Map<String, CropsFarmZone> zones = new LinkedHashMap<>();
    private File backingFile;
    private String loadedKey = "";

    private CropsFarmZoneStore() {}

    public static CropsFarmZoneStore get() {
        return INSTANCE;
    }

    public static CropsFarmZoneStore createIsolatedForTest(File file) {
        CropsFarmZoneStore s = new CropsFarmZoneStore();
        s.backingFile = file;
        s.loadedKey = "test";
        return s;
    }

    public synchronized void loadForWorld(String worldKey, int dim) {
        String key = (worldKey != null ? worldKey : "default") + "_d" + dim;
        if (key.equals(loadedKey) && backingFile != null) return;
        loadedKey = key;
        zones.clear();
        File dir = new File("config/gtnhrts/crops_zones");
        if (!dir.exists()) dir.mkdirs();
        String safe = key.replaceAll("[^a-zA-Z0-9._-]", "_");
        backingFile = new File(dir, safe + ".properties");
        loadFromFile(backingFile);
    }

    public synchronized void clearMemory() {
        zones.clear();
        loadedKey = "";
        backingFile = null;
    }

    /** Registers or updates a player-designated farm zone and saves atomically to disk. */
    public synchronized boolean putZone(CropsFarmZone zone) {
        if (zone == null || !zone.isValid()) return false;
        zones.put(zone.id, zone);
        saveToDisk();
        return true;
    }

    /** Removes a farm zone by ID and saves atomically to disk. */
    public synchronized boolean removeZone(String zoneId) {
        if (zoneId == null) return false;
        boolean removed = zones.remove(zoneId) != null;
        if (removed) saveToDisk();
        return removed;
    }

    public synchronized CropsFarmZone getZone(String zoneId) {
        return zoneId == null ? null : zones.get(zoneId);
    }

    public synchronized List<CropsFarmZone> getAllZones() {
        return new ArrayList<>(zones.values());
    }

    public synchronized CropsFarmZone findZoneContaining(BlockPos3 pos) {
        if (pos == null) return null;
        for (CropsFarmZone z : zones.values()) {
            if (z.containsCropPos(pos) || z.containsSoilPos(pos)) {
                return z;
            }
        }
        return null;
    }

    public synchronized void saveToDisk() {
        if (backingFile == null) return;
        Properties props = new Properties();
        props.setProperty("version", "1");
        props.setProperty("count", String.valueOf(zones.size()));
        int idx = 0;
        for (CropsFarmZone z : zones.values()) {
            String p = "z." + idx + ".";
            props.setProperty(p + "id", z.id);
            props.setProperty(p + "name", z.name);
            props.setProperty(p + "minX", String.valueOf(z.minX));
            props.setProperty(p + "maxX", String.valueOf(z.maxX));
            props.setProperty(p + "y", String.valueOf(z.y));
            props.setProperty(p + "minZ", String.valueOf(z.minZ));
            props.setProperty(p + "maxZ", String.valueOf(z.maxZ));
            if (z.underSoilBlock != null) {
                props.setProperty(p + "underSoil", z.underSoilBlock.canonicalKey());
            }
            idx++;
        }
        File parent = backingFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(backingFile.getPath() + ".tmp");
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            props.store(w, "GTNH-RTS Player-Designated CropsNH Farm Zones");
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[CropsZoneStore] Failed writing temp store: {}", t.toString());
            return;
        }
        if (backingFile.exists()) backingFile.delete();
        if (!tmp.renameTo(backingFile)) {
            GtnhRtsMod.LOG.warn("[CropsZoneStore] Failed atomic rename to {}", backingFile.getPath());
        }
    }

    public synchronized void loadFromFile(File file) {
        zones.clear();
        if (file == null || !file.isFile()) return;
        Properties props = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            props.load(r);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[CropsZoneStore] Failed reading {}: {}", file.getPath(), t.toString());
            return;
        }
        int count = parseInt(props.getProperty("count"), 0);
        for (int i = 0; i < count; i++) {
            String p = "z." + i + ".";
            String id = props.getProperty(p + "id");
            if (id == null || id.trim().isEmpty()) continue;
            String name = props.getProperty(p + "name", id);
            int minX = parseInt(props.getProperty(p + "minX"), 0);
            int maxX = parseInt(props.getProperty(p + "maxX"), 0);
            int y = parseInt(props.getProperty(p + "y"), 4);
            int minZ = parseInt(props.getProperty(p + "minZ"), 0);
            int maxZ = parseInt(props.getProperty(p + "maxZ"), 0);
            ItemKey under = parseItemKey(props.getProperty(p + "underSoil"));
            CropsFarmZone z = new CropsFarmZone(id, name, minX, minZ, maxX, maxZ, y, under);
            if (z.isValid()) {
                zones.put(z.id, z);
            }
        }
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static ItemKey parseItemKey(String spec) {
        if (spec == null || spec.trim().isEmpty()) return null;
        String s = spec.trim();
        int atIdx = s.lastIndexOf('@');
        if (atIdx > 0) {
            String tail = s.substring(atIdx + 1);
            try {
                int meta = Integer.parseInt(tail);
                String reg = s.substring(0, atIdx);
                return ItemKey.of(reg, meta, reg);
            } catch (NumberFormatException ignored) {}
        }
        int idx = s.lastIndexOf(':');
        if (idx > 0) {
            String tail = s.substring(idx + 1);
            try {
                int meta = Integer.parseInt(tail);
                String reg = s.substring(0, idx);
                return ItemKey.of(reg, meta, reg);
            } catch (NumberFormatException ignored) {}
        }
        return ItemKey.of(s, 0, s);
    }
}
