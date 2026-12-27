package com.gtnhrts.features.mining;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

/**
 * GTNH OreSim 与 SeedCracker 的持久化配置及按世界/按服务器隔离的种子存储库。
 */
public final class MiningConfig {
    public enum EspStyle {
        OUTLINES("Outlines", "gui.gtnhrts.oresim.style.outlines"),
        BOXES("Boxes", "gui.gtnhrts.oresim.style.boxes"),
        VEINS("Veins", "gui.gtnhrts.oresim.style.veins");

        public final String label;
        private final String langKey;

        EspStyle(String label, String langKey) {
            this.label = label;
            this.langKey = langKey;
        }

        public String displayLabel() {
            return RtsI18n.tr(langKey, label);
        }

        public EspStyle next() {
            EspStyle[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
    }

    private static File configDir;
    private static File cfgFile;
    private static File seedFile;
    private static boolean seedsOnDisk;
    private static volatile ExplorationPreferences exploration = ExplorationPreferences.DEFAULT;

    public static ExplorationPreferences exploration() { return exploration; }

    public static synchronized void saveExploration(ExplorationPreferences value) {
        if (exploration.equals(value)) return;
        exploration = value;
        save();
    }

    public static volatile boolean espEnabled = true;
    public static volatile EspStyle espStyle = EspStyle.OUTLINES;
    public static volatile int espRangeBlocks = 96;
    public static volatile float fillAlpha = 0.24F;
    public static volatile float lineWidth = 2.0F;
    public static volatile boolean showVeinCenters = true;
    public static volatile boolean showFluidFields = false;
    public static volatile boolean showAllVeinsInEsp = false;
    public static volatile boolean autoScanSeedFeatures = true;

    /** 显式勾选启用 3D ESP 透视的矿脉内部名称集合（集合为空且 showAllVeinsInEsp=false 时默认不显示，直至玩家勾选）。 */
    private static final Set<String> enabledVeins = new HashSet<>();
    private static volatile Set<String> enabledVeinsSnapshot = Collections.emptySet();
    private static final Properties savedSeeds = new Properties();

    private MiningConfig() {}

    static java.nio.file.Path scanDirectory() {
        return configDir == null ? null : configDir.toPath().resolve("seed-scans");
    }

    private static void publishEnabledVeinsSnapshot() {
        enabledVeinsSnapshot = enabledVeins.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new HashSet<>(enabledVeins));
    }

    public static synchronized void load(File modConfigRoot) {
        configDir = new File(modConfigRoot, "gtnhrts");
        if (!configDir.exists()) {
            configDir.mkdirs();
        }
        cfgFile = new File(configDir, "oresim.properties");
        seedFile = new File(configDir, "oresim_seeds.properties");

        exploration = ExplorationPreferences.DEFAULT;
        if (cfgFile.exists()) {
            Properties p = new Properties();
            try (FileInputStream in = new FileInputStream(cfgFile)) {
                p.load(in);
                exploration = ExplorationPreferences.read(p);
                espEnabled = Boolean.parseBoolean(p.getProperty("espEnabled", "true"));
                try {
                    espStyle = EspStyle.valueOf(p.getProperty("espStyle", "OUTLINES"));
                } catch (IllegalArgumentException ignored) {
                    espStyle = EspStyle.OUTLINES;
                }
                espRangeBlocks = clamp(parseInt(p.getProperty("espRangeBlocks"), 96), 16, 256);
                fillAlpha = Math.max(0.05F, Math.min(0.85F, parseFloat(p.getProperty("fillAlpha"), 0.24F)));
                lineWidth = Math.max(1.0F, Math.min(5.0F, parseFloat(p.getProperty("lineWidth"), 2.0F)));
                showVeinCenters = Boolean.parseBoolean(p.getProperty("showVeinCenters", "true"));
                showFluidFields = Boolean.parseBoolean(p.getProperty("showFluidFields", "false"));
                showAllVeinsInEsp = Boolean.parseBoolean(p.getProperty("showAllVeinsInEsp", "false"));
                autoScanSeedFeatures = Boolean.parseBoolean(p.getProperty("autoScanSeedFeatures", "true"));
                enabledVeins.clear();
                String veins = p.getProperty("enabledVeins", "");
                if (!veins.trim().isEmpty()) {
                    for (String s : veins.split(",")) {
                        String t = s.trim();
                        if (!t.isEmpty()) enabledVeins.add(t);
                    }
                }
                publishEnabledVeinsSnapshot();
            } catch (Exception e) {
                GtnhRtsMod.LOG.warn("Failed to load oresim.properties: {}", e.getMessage());
            }
        } else {
            publishEnabledVeinsSnapshot();
        }

        savedSeeds.clear();
        seedsOnDisk = false;
        if (seedFile.exists()) {
            try (FileInputStream in = new FileInputStream(seedFile)) {
                savedSeeds.load(in);
                seedsOnDisk = true;
            } catch (Exception e) {
                GtnhRtsMod.LOG.warn("Failed to load oresim_seeds.properties: {}", e.getMessage());
            }
        }
    }

    public static synchronized void save() {
        if (cfgFile == null) return;
        Properties p = new Properties();
        exploration.store(p);
        p.setProperty("espEnabled", Boolean.toString(espEnabled));
        p.setProperty("espStyle", espStyle.name());
        p.setProperty("espRangeBlocks", Integer.toString(espRangeBlocks));
        p.setProperty("fillAlpha", Float.toString(fillAlpha));
        p.setProperty("lineWidth", Float.toString(lineWidth));
        p.setProperty("showVeinCenters", Boolean.toString(showVeinCenters));
        p.setProperty("showFluidFields", Boolean.toString(showFluidFields));
        p.setProperty("showAllVeinsInEsp", Boolean.toString(showAllVeinsInEsp));
        p.setProperty("autoScanSeedFeatures", Boolean.toString(autoScanSeedFeatures));
        StringBuilder sb = new StringBuilder();
        for (String v : enabledVeins) {
            if (sb.length() > 0) sb.append(',');
            sb.append(v);
        }
        p.setProperty("enabledVeins", sb.toString());
        try (FileOutputStream out = new FileOutputStream(cfgFile)) {
            p.store(out, "GTNH RTS OreSim Configuration");
        } catch (Exception e) {
            GtnhRtsMod.LOG.warn("Failed to save oresim.properties: {}", e.getMessage());
        }
    }

    public static boolean isVeinEspEnabled(String veinInternalName) {
        if (showAllVeinsInEsp) return true;
        return veinInternalName != null && enabledVeinsSnapshot.contains(veinInternalName);
    }

    public static synchronized void setVeinEspEnabled(String veinInternalName, boolean enabled) {
        if (veinInternalName == null || veinInternalName.isEmpty()) return;
        if (enabled) {
            enabledVeins.add(veinInternalName);
        } else {
            showAllVeinsInEsp = false;
            enabledVeins.remove(veinInternalName);
        }
        publishEnabledVeinsSnapshot();
        save();
    }

    public static synchronized void toggleVeinEsp(String veinInternalName) {
        if (veinInternalName == null || veinInternalName.isEmpty()) return;
        if (showAllVeinsInEsp) {
            showAllVeinsInEsp = false;
            enabledVeins.clear();
            enabledVeins.add(veinInternalName);
        } else if (enabledVeins.contains(veinInternalName)) {
            enabledVeins.remove(veinInternalName);
        } else {
            enabledVeins.add(veinInternalName);
        }
        publishEnabledVeinsSnapshot();
        save();
    }

    public static synchronized void enableAllVeins() {
        showAllVeinsInEsp = true;
        save();
    }

    public static synchronized void disableAllVeins() {
        showAllVeinsInEsp = false;
        enabledVeins.clear();
        publishEnabledVeinsSnapshot();
        save();
    }

    public static Set<String> getEnabledVeinsSnapshot() {
        return enabledVeinsSnapshot;
    }

    public static synchronized Long getSavedSeed(String worldKey) {
        MiningSeed saved = readSeed(worldKey);
        return saved == null ? null : saved.value();
    }

    static synchronized String savedKey(String world, int dimension) {
        String key = MiningSeed.dimensionKey(world, dimension);
        String old = SurveyServer.legacy(world);
        if (old != null && !savedSeeds.containsKey(key)) {
            String previous = MiningSeed.dimensionKey(old, dimension);
            if (savedSeeds.containsKey(previous)) return previous;
        }
        return key;
    }

    static synchronized MiningSeed readSeed(String worldKey) {
        return MiningSeed.read(savedSeeds, worldKey);
    }

    static synchronized boolean recoveredOre(String key) {
        return MiningSeed.recoveredOre(savedSeeds, key);
    }

    static synchronized boolean saved(String key, long value, boolean oreOnly) {
        if (!seedsOnDisk || key.isEmpty()) return false;
        var saved = MiningSeed.read(savedSeeds, key);
        return saved != null && saved.value() == value && saved.oreOnly() == oreOnly;
    }

    static synchronized void saveRecovered(String key, long value, boolean full) {
        if (MiningSeed.storeRecovered(savedSeeds, key, value, full)) flushSeeds();
    }

    public static synchronized void saveSeed(String worldKey, long seed) {
        if (worldKey == null || worldKey.isEmpty()) return;
        MiningSeed.storeWorldSeed(savedSeeds, worldKey, seed);
        flushSeeds();
    }

    static synchronized void savePartialSeed(String key, long seed) {
        if (key.isEmpty()) return;
        MiningSeed.remove(savedSeeds, key);
        savedSeeds.setProperty(key, "S48=" + seed);
        flushSeeds();
    }

    static synchronized void forgetSeed(String key) {
        if (key.isEmpty() || !savedSeeds.containsKey(key)) return;
        MiningSeed.remove(savedSeeds, key);
        flushSeeds();
    }

    private static void flushSeeds() {
        seedsOnDisk = false;
        if (seedFile == null) return;
        try {
            writeSeeds(seedFile.toPath(), savedSeeds);
            seedsOnDisk = true;
        } catch (Exception e) {
            GtnhRtsMod.LOG.warn("Failed to save oresim_seeds.properties: {}", e.getMessage());
        }
    }

    static void writeSeeds(Path path, Properties seeds) throws IOException {
        Path directory = path.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        Path tmp = Files.createTempFile(directory, "oresim-", ".tmp");
        try {
            try (var out = Files.newOutputStream(tmp)) {
                seeds.store(out, "GTNH RTS OreSim Saved World Seeds");
            }
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static float parseFloat(String s, float def) {
        if (s == null) return def;
        try {
            return Float.parseFloat(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
