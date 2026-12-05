package com.gtnhrts.oresim;

import com.gtnhrts.GtnhRtsMod;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Persistent configuration and per-world/per-server seed store for GTNH OreSim & SeedCracker.
 */
public final class OreSimConfig {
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
            return com.gtnhrts.client.RtsI18n.tr(langKey, label);
        }

        public EspStyle next() {
            EspStyle[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
    }

    private static File configDir;
    private static File cfgFile;
    private static File seedFile;

    public static volatile boolean espEnabled = true;
    public static volatile EspStyle espStyle = EspStyle.OUTLINES;
    public static volatile int espRangeBlocks = 96;
    public static volatile float fillAlpha = 0.24F;
    public static volatile float lineWidth = 2.0F;
    public static volatile boolean showVeinCenters = true;
    public static volatile boolean showFluidFields = false;
    public static volatile boolean showAllVeinsInEsp = false;
    public static volatile boolean autoScanSeedFeatures = true;

    /** Internal names of veins explicitly enabled for 3D ESP (empty + showAllVeinsInEsp=false shows none until chosen). */
    private static final Set<String> enabledVeins = new HashSet<>();
    private static volatile Set<String> enabledVeinsSnapshot = Collections.emptySet();
    private static final Map<String, Long> savedSeeds = new HashMap<>();

    private OreSimConfig() {}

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

        if (cfgFile.exists()) {
            Properties p = new Properties();
            try (FileInputStream in = new FileInputStream(cfgFile)) {
                p.load(in);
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

        if (seedFile.exists()) {
            Properties sp = new Properties();
            try (FileInputStream in = new FileInputStream(seedFile)) {
                sp.load(in);
                savedSeeds.clear();
                for (String key : sp.stringPropertyNames()) {
                    try {
                        savedSeeds.put(key, Long.parseLong(sp.getProperty(key).trim()));
                    } catch (NumberFormatException ignored) {}
                }
            } catch (Exception e) {
                GtnhRtsMod.LOG.warn("Failed to load oresim_seeds.properties: {}", e.getMessage());
            }
        }
    }

    public static synchronized void save() {
        if (cfgFile == null) return;
        Properties p = new Properties();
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
        return worldKey != null ? savedSeeds.get(worldKey) : null;
    }

    public static synchronized void saveSeed(String worldKey, long seed) {
        if (worldKey == null || worldKey.isEmpty()) return;
        savedSeeds.put(worldKey, seed);
        if (seedFile == null) return;
        Properties sp = new Properties();
        for (Map.Entry<String, Long> e : savedSeeds.entrySet()) {
            sp.setProperty(e.getKey(), Long.toString(e.getValue()));
        }
        try (FileOutputStream out = new FileOutputStream(seedFile)) {
            sp.store(out, "GTNH RTS OreSim Saved World Seeds");
        } catch (Exception e) {
            GtnhRtsMod.LOG.warn("Failed to save oresim_seeds.properties: {}", e.getMessage());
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
