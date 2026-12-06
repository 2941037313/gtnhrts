package com.gtnhrts.api.ui;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.bees.BeeBreedingAutoController;
import com.gtnhrts.bees.BeeBreedingPlanner;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.core.ClientWarmupManager;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Complete UI API for Forestry / Gendustry automated bee breeding.
 */
public final class BeesUiApi {
    private static final BeesUiApi INSTANCE = new BeesUiApi();

    public static final class BeesStatusSnapshot {
        public final boolean available;
        public final boolean active;
        public final int generationsCompleted;
        public final String statusText;

        public BeesStatusSnapshot(boolean available, boolean active, int generationsCompleted, String statusText) {
            this.available = available;
            this.active = active;
            this.generationsCompleted = generationsCompleted;
            this.statusText = statusText != null ? statusText : "";
        }
    }

    private final Object speciesLock = new Object();
    private volatile List<BeeSpeciesEntry> cachedSpecies;
    private volatile String cachedSpeciesLang;

    private BeesUiApi() {}

    public static BeesUiApi get() {
        return INSTANCE;
    }

    public boolean isCatalogReady() {
        return cachedSpecies != null && RtsI18n.activeLanguageCode().equals(cachedSpeciesLang);
    }

    /**
     * Builds and caches the full live Forestry/ExtraBees/MagicBees/GregTech/Gendustry species catalog
     * synchronously on the calling thread (invoked by {@link ClientWarmupManager} off the render thread).
     */
    public int warmCatalogSync() {
        String lang = RtsI18n.activeLanguageCode();
        List<BeeSpeciesEntry> existing = cachedSpecies;
        if (existing != null && lang.equals(cachedSpeciesLang)) return existing.size();
        synchronized (speciesLock) {
            if (cachedSpecies != null && lang.equals(cachedSpeciesLang)) return cachedSpecies.size();
            long t0 = System.currentTimeMillis();
            List<BeeBreedingPlanner.BeeMutationEdge> muts = getAllLiveMutations();
            Map<String, BeeBreedingPlanner.BeeMutationEdge> mutByRes = new HashMap<>();
            for (BeeBreedingPlanner.BeeMutationEdge e : muts) {
                if (e.resultSpecies == null || e.resultSpecies.isEmpty()) continue;
                String k = e.resultSpecies.toLowerCase(Locale.ROOT);
                if (!mutByRes.containsKey(k)) {
                    mutByRes.put(k, e);
                }
            }

            Map<String, BeeSpeciesEntry> merged = new LinkedHashMap<>();
            String wildParents = RtsI18n.zhEn("野生蜂巢 / 基础种", "Wild Hive / Base Species");
            String graphMod = RtsI18n.zhEn("育种图谱", "Breeding Graph");
            for (BeeBreedingAutoController.BeeSpeciesRecord rec : BeeBreedingAutoController.loadAllRegisteredSpecies()) {
                String key = rec.canonicalName.toLowerCase(Locale.ROOT);
                BeeBreedingPlanner.BeeMutationEdge e = mutByRes.get(key);
                String parents = e != null ? (e.parentA + " × " + e.parentB) : wildParents;
                int chance = e != null ? normalizeChancePercent(e.baseChance) : 100;
                merged.put(key, new BeeSpeciesEntry(rec.uid, rec.canonicalName, rec.displayName, rec.modName, parents, chance));
            }
            // Fallback union with any species referenced only in live mutations
            for (BeeBreedingPlanner.BeeMutationEdge e : muts) {
                if (e.resultSpecies == null || e.resultSpecies.isEmpty()) continue;
                String k = e.resultSpecies.toLowerCase(Locale.ROOT);
                if (!merged.containsKey(k)) {
                    merged.put(k, new BeeSpeciesEntry(
                            e.resultSpecies, e.resultSpecies, e.resultSpecies, graphMod,
                            e.parentA + " × " + e.parentB, normalizeChancePercent(e.baseChance)));
                }
            }
            List<BeeSpeciesEntry> out = new ArrayList<>(merged.values());
            out.sort(Comparator.comparing((BeeSpeciesEntry b) -> "GregTech".equals(b.modName) ? 0 : ("Forestry".equals(b.modName) ? 1 : 2))
                    .thenComparing(b -> b.displayName.toLowerCase(Locale.ROOT)));
            List<BeeSpeciesEntry> unmod = Collections.unmodifiableList(out);
            cachedSpecies = unmod;
            cachedSpeciesLang = lang;
            ClientWarmupManager.logPerf("bees_catalog", System.currentTimeMillis() - t0, "species=" + unmod.size());
            return unmod.size();
        }
    }

    public boolean isAvailable() {
        return BeeBreedingAutoController.isAvailable();
    }

    public BeesStatusSnapshot getStatus() {
        BeeBreedingAutoController c = BeeBreedingAutoController.get();
        return new BeesStatusSnapshot(
                BeeBreedingAutoController.isAvailable(),
                c.isActive(),
                c.getGenerationsCompleted(),
                c.getStatusText());
    }

    public UiActionResult startBreeding(String targetSpecies) {
        if (targetSpecies == null || targetSpecies.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_ARG",
                    RtsI18n.zhEn("请填写目标蜂种名称（如 Imperial / Industrious）。",
                            "Please enter a target bee species name (e.g. Imperial / Industrious)."));
        }
        boolean ok = BeeBreedingAutoController.get().startBreeding(targetSpecies.trim());
        String status = BeeBreedingAutoController.get().getStatusText();
        return ok ? UiActionResult.ok(status) : UiActionResult.fail("BEES_FAILED", status);
    }

    public void stop() {
        BeeBreedingAutoController.get().stop();
    }

    public List<BlockPos3> findNearbyApiaries(int radius) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return Collections.emptyList();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        return BeeBreedingAutoController.findNearbyApiaries(mc.theWorld, feet, Math.max(4, Math.min(96, radius)));
    }

    public List<BeeBreedingPlanner.BeeMutationEdge> getAllLiveMutations() {
        return BeeBreedingAutoController.loadLiveMutations();
    }

    /** Unified live bee species entry combining AlleleRegistry + live mutation graph for scalable UI pickers. */
    public static final class BeeSpeciesEntry {
        public final String uid;
        public final String canonicalName;
        public final String displayName;
        public final String modName;
        public final String parentsSummary;
        public final int chancePercent;

        public BeeSpeciesEntry(String uid, String canonicalName, String displayName,
                               String modName, String parentsSummary, int chancePercent) {
            this.uid = uid;
            this.canonicalName = canonicalName;
            this.displayName = displayName;
            this.modName = modName;
            this.parentsSummary = parentsSummary;
            this.chancePercent = chancePercent;
        }
    }

    /**
     * Returns EVERY live registered bee species across Forestry, ExtraBees, MagicBees, GregTech &amp; Gendustry.
     * Non-blocking: serves the pre-warmed immutable catalog in O(1), or triggers background warmup and
     * returns an empty list while loading so opening Route 7 never blocks the client thread.
     */
    public List<BeeSpeciesEntry> getAllRegisteredSpecies() {
        List<BeeSpeciesEntry> cached = cachedSpecies;
        if (cached != null && RtsI18n.activeLanguageCode().equals(cachedSpeciesLang)) {
            return cached;
        }
        ClientWarmupManager.runAsync("warmup:bees:" + RtsI18n.activeLanguageCode(), this::warmCatalogSync);
        return cached != null ? cached : Collections.emptyList();
    }

    /** Forestry IMutation.getBaseChance() returns 0..100 (or 0..1 in normalized graphs); normalize safely to 0..100%. */
    public static int normalizeChancePercent(float rawChance) {
        return BeeBreedingPlanner.normalizeChancePercent(rawChance);
    }
}
