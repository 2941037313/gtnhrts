package com.gtnhrts.api.ui;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.MiningConfig;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.features.mining.MiningSeed;
import com.gtnhrts.features.mining.automation.OreMiningController;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCracker;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCrackerMath;
import com.gtnhrts.features.mining.seedcracker.SeedObservations;
import com.gtnhrts.features.mining.seedcracker.WorldFeatureScanner;
import com.gtnhrts.features.mining.seedcracker.TerrainProfile;
import com.gtnhrts.features.mining.seedcracker.VeinEvidence;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 涵盖 OreSim 世界种子管理、GTNH 矿脉与地下水/石油储层预测、
 * ESP 透视渲染设置以及种子引导自动挖矿的完整 UI API。
 */
public final class OreSimUiApi {
    private static final OreSimUiApi INSTANCE = new OreSimUiApi();

    public static final class OreSimStatusSnapshot {
        public final int dimensionId;
        public final String dimensionName;
        public final TerrainProfile terrain;
        public final VeinEvidence evidence;
        public final boolean predictionBlocked;
        public final boolean hasSeed;
        public final boolean savedSeed;
        public final long activeSeed;
        public final MiningManager.SeedSource seedSource;
        public final boolean minerActive;
        public final OreMiningController.State minerState;
        public final int minedCount;
        public final String minerStatus;
        public final boolean espEnabled;
        public final MiningConfig.EspStyle espStyle;
        public final int espRangeBlocks;
        public final boolean showVeinCenters;
        public final boolean showFluidFields;
        public final boolean showAllVeinsInEsp;

        public OreSimStatusSnapshot(boolean hasSeed,
                                    long activeSeed,
                                    MiningManager.SeedSource seedSource,
                                    boolean minerActive,
                                    OreMiningController.State minerState,
                                    int minedCount,
                                    String minerStatus,
                                    boolean espEnabled,
                                    MiningConfig.EspStyle espStyle,
                                    int espRangeBlocks,
                                    boolean showVeinCenters,
                                    boolean showFluidFields,
                                    boolean showAllVeinsInEsp) {
            MiningManager mgr = MiningManager.get();
            this.dimensionId = mgr.dimensionId();
            this.dimensionName = mgr.dimensionName();
            this.terrain = mgr.getSeedCracker().getScanner().getTerrain();
            this.evidence = mgr.getVeinEvidence();
            this.predictionBlocked = mgr.isPredictionBlocked();
            this.hasSeed = hasSeed;
            this.savedSeed = mgr.hasSavedSeed();
            this.activeSeed = activeSeed;
            this.seedSource = seedSource;
            this.minerActive = minerActive;
            this.minerState = minerState;
            this.minedCount = minedCount;
            this.minerStatus = minerStatus != null ? minerStatus : "";
            this.espEnabled = espEnabled;
            this.espStyle = espStyle;
            this.espRangeBlocks = espRangeBlocks;
            this.showVeinCenters = showVeinCenters;
            this.showFluidFields = showFluidFields;
            this.showAllVeinsInEsp = showAllVeinsInEsp;
        }
    }

    private static final int DEFAULT_VEIN_WARM_RADIUS = 24;
    private static final int DEFAULT_OIL_WARM_RADIUS = 4;

    private static final class CachedVeinSnapshot {
        final long seed;
        final int dimId;
        final int centerCx;
        final int centerCz;
        final int radiusChunks;
        final String langCode;
        final List<GtnhOreSimMath.VeinRoll> rolls;

        CachedVeinSnapshot(long seed, int dimId, int centerCx, int centerCz, int radiusChunks,
                           String langCode, List<GtnhOreSimMath.VeinRoll> rolls) {
            this.seed = seed;
            this.dimId = dimId;
            this.centerCx = centerCx;
            this.centerCz = centerCz;
            this.radiusChunks = radiusChunks;
            this.langCode = langCode;
            this.rolls = rolls;
        }
    }

    private static final class CachedOilSnapshot {
        final long seed;
        final int dimId;
        final int centerRegX;
        final int centerRegZ;
        final int radiusRegions;
        final String langCode;
        final List<GtnhOreSimulator.PredictedOilField> fields;

        CachedOilSnapshot(long seed, int dimId, int centerRegX, int centerRegZ, int radiusRegions,
                          String langCode, List<GtnhOreSimulator.PredictedOilField> fields) {
            this.seed = seed;
            this.dimId = dimId;
            this.centerRegX = centerRegX;
            this.centerRegZ = centerRegZ;
            this.radiusRegions = radiusRegions;
            this.langCode = langCode;
            this.fields = fields;
        }
    }

    private volatile CachedVeinSnapshot veinCache;
    private volatile CachedOilSnapshot oilCache;

    private OreSimUiApi() {}

    public static OreSimUiApi get() {
        return INSTANCE;
    }

    public void invalidateCaches() {
        veinCache = null;
        oilCache = null;
    }

    /**
     * 在非客户端线程上使用纯数学运算（{@code world == null}，严禁跨线程读取 MC 世界/区块）
     * 预先计算 24 区块半径矿脉与 4 区域地下石油储层。
     */
    public void warmSnapshotsAsync(final long seed, final int dimId, final String dimName,
                                   final double playerX, final double playerZ) {
        final String resolvedDim = dimName != null ? dimName : "Overworld";
        ClientWarmupManager.runWorldAsync("warmup:oresim", new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                int veins = computeAndPublishVeins(seed, dimId, resolvedDim, playerX, playerZ, DEFAULT_VEIN_WARM_RADIUS);
                int oils = MiningManager.get().hasWorldSeed()
                        ? computeAndPublishOils(seed, dimId, playerX, playerZ, DEFAULT_OIL_WARM_RADIUS) : 0;
                ClientWarmupManager.logPerf("oresim_radar", System.currentTimeMillis() - t0,
                        "dim=" + dimId + " veins=" + veins + " oils=" + oils);
            }
        });
    }

    private int computeAndPublishVeins(long seed, int dimId, String dimName,
                                       double playerX, double playerZ, int radiusChunks) {
        // 纯数学预测（world = null）：严禁在主线程之外访问任何 MC World/Chunk 对象！
        String lang = RtsI18n.activeLanguageCode();
        List<GtnhOreSimulator.VeinSearchResult> raw = GtnhOreSimulator.findNearestVeins(
                seed, dimId, dimName, playerX, playerZ, radiusChunks, "", Integer.MAX_VALUE, null);
        List<GtnhOreSimMath.VeinRoll> rolls = new ArrayList<>(raw.size());
        for (GtnhOreSimulator.VeinSearchResult r : raw) {
            if (r != null && r.roll != null) rolls.add(r.roll);
        }
        int pcx = ((int) Math.floor(playerX)) >> 4;
        int pcz = ((int) Math.floor(playerZ)) >> 4;
        veinCache = new CachedVeinSnapshot(seed, dimId, pcx, pcz, radiusChunks, lang, Collections.unmodifiableList(rolls));
        return rolls.size();
    }

    private int computeAndPublishOils(long seed, int dimId, double playerX, double playerZ, int radiusRegions) {
        String lang = RtsI18n.activeLanguageCode();
        List<GtnhOreSimulator.PredictedOilField> raw = GtnhOreSimulator.findNearestOilFields(
                seed, dimId, playerX, playerZ, radiusRegions, "", Integer.MAX_VALUE);
        int regX = (((int) Math.floor(playerX)) >> 4) >> 3;
        int regZ = (((int) Math.floor(playerZ)) >> 4) >> 3;
        oilCache = new CachedOilSnapshot(seed, dimId, regX, regZ, radiusRegions, lang, Collections.unmodifiableList(raw));
        return raw.size();
    }

    public OreSimStatusSnapshot getStatus() {
        MiningManager mgr = MiningManager.get();
        OreMiningController miner = mgr.getMiner();
        return new OreSimStatusSnapshot(
                mgr.hasSeed(),
                mgr.getActiveSeed(),
                mgr.getSeedSource(),
                miner.isActive(),
                miner.getState(),
                miner.getMinedCount(),
                miner.getStatusText(),
                MiningConfig.espEnabled,
                MiningConfig.espStyle,
                MiningConfig.espRangeBlocks,
                MiningConfig.showVeinCenters,
                MiningConfig.showFluidFields,
                MiningConfig.showAllVeinsInEsp);
    }

    // -------------------------------------------------------------------------
    // 种子与矿脉预测
    // -------------------------------------------------------------------------

    public void setWorldSeed(long seed, boolean persist) {
        applyManualSeed(seed, false, persist);
    }

    private boolean applyManualSeed(long seed, boolean oreOnly, boolean persist) {
        if (!MiningManager.get().tryManualSeed(seed, oreOnly, persist)) return false;
        invalidateCaches();
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null && mc.thePlayer != null) {
            int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
            warmSnapshotsAsync(seed, dimId, GtnhOreSimulator.getDimensionName(mc.theWorld),
                    mc.thePlayer.posX, mc.thePlayer.posZ);
        }
        return true;
    }

    public void clearSeed() {
        MiningManager.get().clearSeed();
        invalidateCaches();
    }

    public boolean tryAutoDetectSingleplayerSeed() {
        boolean ok = MiningManager.get().tryAutoDetectSingleplayerSeed();
        if (ok) {
            invalidateCaches();
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.theWorld != null && mc.thePlayer != null && MiningManager.get().hasSeed()) {
                int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
                warmSnapshotsAsync(MiningManager.get().getActiveSeed(), dimId,
                        GtnhOreSimulator.getDimensionName(mc.theWorld),
                        mc.thePlayer.posX, mc.thePlayer.posZ);
            }
        }
        return ok;
    }

    public List<GtnhOreSimulator.VeinSearchResult> findNearestVeins(String query, int radiusChunks, int maxResults) {
        Minecraft mc = Minecraft.getMinecraft();
        MiningManager mgr = MiningManager.get();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || !mgr.hasSeed()) {
            return Collections.emptyList();
        }
        final long seed = mgr.getActiveSeed();
        final int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        final String dimName = GtnhOreSimulator.getDimensionName(mc.theWorld);
        final double px = mc.thePlayer.posX;
        final double pz = mc.thePlayer.posZ;
        final int pcx = ((int) Math.floor(px)) >> 4;
        final int pcz = ((int) Math.floor(pz)) >> 4;
        final int reqRadius = Math.max(4, Math.min(64, radiusChunks));
        final int cap = Math.max(1, Math.min(50, maxResults));
        final String qLower = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";

        CachedVeinSnapshot snap = veinCache;
        String lang = RtsI18n.activeLanguageCode();
        boolean sameWorldSeed = snap != null && snap.seed == seed && snap.dimId == dimId && lang.equals(snap.langCode);
        boolean fresh = sameWorldSeed
                && snap.radiusChunks >= reqRadius
                && Math.max(Math.abs(pcx - snap.centerCx), Math.abs(pcz - snap.centerCz)) <= 2;

        if (!fresh) {
            final int targetRadius = Math.max(DEFAULT_VEIN_WARM_RADIUS, reqRadius);
            ClientWarmupManager.runWorldAsync("oresim:veins:" + dimId + ":" + targetRadius, new Runnable() {
                @Override
                public void run() {
                    long t0 = System.currentTimeMillis();
                    int n = computeAndPublishVeins(seed, dimId, dimName, px, pz, targetRadius);
                    ClientWarmupManager.logPerf("oresim_veins", System.currentTimeMillis() - t0,
                            "dim=" + dimId + " r=" + targetRadius + " veins=" + n);
                }
            });
            if (!sameWorldSeed) {
                return Collections.emptyList();
            }
        }

        List<GtnhOreSimulator.VeinSearchResult> out = new ArrayList<>();
        for (GtnhOreSimMath.VeinRoll first : snap.rolls) {
            if (Math.abs(first.oreseedX - pcx) > reqRadius || Math.abs(first.oreseedZ - pcz) > reqRadius) {
                continue;
            }
            // 必须先复核再按关键词筛选。重抽后可能是另一类矿，先筛选会同时造成误报和漏报。
            GtnhOreSimMath.VeinRoll roll = mgr.resolveVein(mc.theWorld, dimId, dimName, first);
            if (roll == null || !roll.vein.matchesQuery(qLower)) continue;
            double dx = roll.centerBlockX() - px;
            double dz = roll.centerBlockZ() - pz;
            out.add(new GtnhOreSimulator.VeinSearchResult(roll, Math.sqrt(dx * dx + dz * dz)));
        }
        out.sort(Comparator.comparingDouble(r -> r.distanceBlocks));
        if (out.size() > cap) {
            return Collections.unmodifiableList(new ArrayList<>(out.subList(0, cap)));
        }
        return Collections.unmodifiableList(out);
    }

    public List<GtnhOreSimulator.PredictedOilField> findNearestOilFields(String query, int radiusRegions, int maxResults) {
        Minecraft mc = Minecraft.getMinecraft();
        MiningManager mgr = MiningManager.get();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || !mgr.hasWorldSeed()) {
            return Collections.emptyList();
        }
        final long seed = mgr.getActiveSeed();
        final int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        final double px = mc.thePlayer.posX;
        final double pz = mc.thePlayer.posZ;
        final int regX = (((int) Math.floor(px)) >> 4) >> 3;
        final int regZ = (((int) Math.floor(pz)) >> 4) >> 3;
        final int reqRegions = Math.max(1, Math.min(8, radiusRegions));
        final int cap = Math.max(1, Math.min(32, maxResults));
        final String qLower = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";

        CachedOilSnapshot snap = oilCache;
        String lang = RtsI18n.activeLanguageCode();
        boolean sameWorldSeed = snap != null && snap.seed == seed && snap.dimId == dimId && lang.equals(snap.langCode);
        boolean fresh = sameWorldSeed
                && snap.radiusRegions >= reqRegions
                && snap.centerRegX == regX
                && snap.centerRegZ == regZ;

        if (!fresh) {
            final int targetRegions = Math.max(DEFAULT_OIL_WARM_RADIUS, reqRegions);
            ClientWarmupManager.runWorldAsync("oresim:oils:" + dimId + ":" + targetRegions, new Runnable() {
                @Override
                public void run() {
                    long t0 = System.currentTimeMillis();
                    int n = computeAndPublishOils(seed, dimId, px, pz, targetRegions);
                    ClientWarmupManager.logPerf("oresim_oils", System.currentTimeMillis() - t0,
                            "dim=" + dimId + " r=" + targetRegions + " fields=" + n);
                }
            });
            if (!sameWorldSeed) {
                return Collections.emptyList();
            }
        }

        List<GtnhOreSimulator.PredictedOilField> out = new ArrayList<>();
        for (GtnhOreSimulator.PredictedOilField f : snap.fields) {
            if (Math.abs(f.regionX - regX) > reqRegions || Math.abs(f.regionZ - regZ) > reqRegions) {
                continue;
            }
            if (!qLower.isEmpty()) {
                String hay = (f.fluidRegistry + " " + f.fluidDisplayName).toLowerCase(Locale.ROOT);
                if (!hay.contains(qLower)) continue;
            }
            double dx = f.centerBlockX() - px;
            double dz = f.centerBlockZ() - pz;
            out.add(new GtnhOreSimulator.PredictedOilField(
                    f.regionX, f.regionZ, f.chunkX, f.chunkZ,
                    f.fluidRegistry, f.fluidDisplayName,
                    f.pristineAmount, f.litersPerCycle, f.colorRgb,
                    Math.sqrt(dx * dx + dz * dz)));
        }
        out.sort(Comparator.comparingDouble(r -> r.distanceBlocks));
        if (out.size() > cap) {
            return Collections.unmodifiableList(new ArrayList<>(out.subList(0, cap)));
        }
        return Collections.unmodifiableList(out);
    }

    // -------------------------------------------------------------------------
    // 种子引导式自动挖矿机
    // -------------------------------------------------------------------------

    public UiActionResult startMineNearestVein(String query, int radiusChunks) {
        if (!MiningManager.get().hasSeed()) {
            return UiActionResult.fail("NO_SEED", RtsI18n.zhEn("尚未配置世界种子，请先设置种子。", "World seed is not configured yet; please set a seed first."));
        }
        if (query == null || query.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("请提供矿脉或矿物关键词。", "Please enter a vein or ore keyword."));
        }
        List<GtnhOreSimulator.VeinSearchResult> hits = findNearestVeins(query, radiusChunks, 1);
        if (hits.isEmpty()) {
            // 用户显式点击：若后台预热尚未填充缓存，则同步执行一次计算。
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.thePlayer != null && mc.theWorld != null) {
                int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
                hits = GtnhOreSimulator.findNearestVeins(
                        MiningManager.get().getActiveSeed(),
                        dimId,
                        GtnhOreSimulator.getDimensionName(mc.theWorld),
                        mc.thePlayer.posX,
                        mc.thePlayer.posZ,
                        Math.max(4, Math.min(64, radiusChunks)),
                        query.trim(),
                        1,
                        mc.theWorld);
            }
        }
        if (hits.isEmpty()) {
            return UiActionResult.fail("NO_VEIN_FOUND",
                    RtsI18n.zhEn("指定半径内未找到匹配“" + query + "”的矿脉。",
                            "No vein matching \"" + query + "\" found within radius."));
        }
        return startMineVein(hits.get(0).roll, query.trim());
    }

    public UiActionResult startMineVein(GtnhOreSimMath.VeinRoll roll, String fallbackQuery) {
        if (roll == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("矿脉目标不能为空。", "Vein target cannot be null."));
        OreMiningController miner = MiningManager.get().getMiner();
        boolean ok = miner.startMiningVein(roll, fallbackQuery);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动自动挖矿: ", "Started auto-mining: ") + roll.vein.displayName)
                : UiActionResult.fail("MINER_FAILED", miner.getStatusText());
    }

    public void stopMiner() {
        MiningManager.get().getMiner().stop(false);
    }

    // -------------------------------------------------------------------------
    // ESP 透视叠加层设置（自动持久化）
    // -------------------------------------------------------------------------

    public void setEspEnabled(boolean enabled) {
        MiningConfig.espEnabled = enabled;
        MiningConfig.save();
    }

    public void setEspStyle(MiningConfig.EspStyle style) {
        if (style != null) {
            MiningConfig.espStyle = style;
            MiningConfig.save();
        }
    }

    public void setEspRangeBlocks(int rangeBlocks) {
        MiningConfig.espRangeBlocks = Math.max(16, Math.min(256, rangeBlocks));
        MiningConfig.save();
    }

    public void setShowVeinCenters(boolean show) {
        MiningConfig.showVeinCenters = show;
        MiningConfig.save();
    }

    public void setShowFluidFields(boolean show) {
        MiningConfig.showFluidFields = show;
        MiningConfig.save();
    }

    public void setShowAllVeinsInEsp(boolean show) {
        MiningConfig.showAllVeinsInEsp = show;
        MiningConfig.save();
    }

    public void toggleVeinEsp(String veinInternalName) {
        MiningConfig.toggleVeinEsp(veinInternalName);
    }

    public void setVeinEspEnabled(String veinInternalName, boolean enabled) {
        MiningConfig.setVeinEspEnabled(veinInternalName, enabled);
    }

    public Set<String> getEnabledVeins() {
        return MiningConfig.getEnabledVeinsSnapshot();
    }

    public void enableAllVeins() {
        MiningConfig.enableAllVeins();
    }

    public void disableAllVeins() {
        MiningConfig.disableAllVeins();
    }

    // -------------------------------------------------------------------------
    // SeedCracker 种子反推（结构求解，矿脉核验，群系还原高位）
    // -------------------------------------------------------------------------

    public static final class SeedCrackerSnapshot {
        public final GtnhSeedCracker.Status status;
        public final String statusDetail;
        public final boolean running;
        public final double progressFraction;
        public final boolean autoScan;
        public final int scannedChunks;
        public final int dungeonCount;
        public final int originOres;
        public final int rockSamples;
        public final List<SeedObservations.OilSpringObs> oilSprings;
        public final String oilResult;
        public final String guidance;
        public final int usableVeins;
        public final Long pendingOreSeed;
        public final boolean canStartCrack;
        public final Long crackedSeed64;
        public final List<Long> crackedStructureSeeds;
        public final List<SeedObservations.StructureObs> structures;
        public final List<SeedObservations.GtnhVeinObs> gtnhVeins;
        public final List<SeedObservations.BiomeObs> biomes;

        /** 兼容尚未提供天然油池观测的调用方。 */
        public SeedCrackerSnapshot(GtnhSeedCracker.Status status, String statusDetail, boolean running,
                                   double progressFraction, boolean autoScan, int scannedChunks,
                                   int dungeonCount, int originOres, int rockSamples, String guidance,
                                   boolean canStartCrack, int usableVeins, Long pendingOreSeed, Long crackedSeed64,
                                   List<Long> crackedStructureSeeds, List<SeedObservations.StructureObs> structures,
                                   List<SeedObservations.GtnhVeinObs> gtnhVeins, List<SeedObservations.BiomeObs> biomes) {
            this(status, statusDetail, running, progressFraction, autoScan, scannedChunks, dungeonCount,
                    originOres, rockSamples, List.of(), "", guidance, canStartCrack, usableVeins, pendingOreSeed,
                    crackedSeed64, crackedStructureSeeds, structures, gtnhVeins, biomes);
        }

        public SeedCrackerSnapshot(GtnhSeedCracker.Status status,
                                   String statusDetail,
                                   boolean running,
                                   double progressFraction,
                                   boolean autoScan,
                                   int scannedChunks,
                                   int dungeonCount, int originOres, int rockSamples,
                                   List<SeedObservations.OilSpringObs> oilSprings, String oilResult,
                                   String guidance,
                                   boolean canStartCrack, int usableVeins, Long pendingOreSeed,
                                   Long crackedSeed64,
                                   List<Long> crackedStructureSeeds,
                                   List<SeedObservations.StructureObs> structures,
                                   List<SeedObservations.GtnhVeinObs> gtnhVeins,
                                   List<SeedObservations.BiomeObs> biomes) {
            this.status = status;
            this.statusDetail = statusDetail != null ? statusDetail : "";
            this.running = running;
            this.progressFraction = progressFraction;
            this.autoScan = autoScan;
            this.scannedChunks = scannedChunks;
            this.dungeonCount = dungeonCount;
            this.originOres = originOres;
            this.rockSamples = rockSamples;
            this.oilSprings = List.copyOf(oilSprings);
            this.oilResult = oilResult == null ? "" : oilResult;
            this.guidance = guidance;
            this.usableVeins = usableVeins;
            this.pendingOreSeed = pendingOreSeed;
            this.canStartCrack = canStartCrack;
            this.crackedSeed64 = crackedSeed64;
            this.crackedStructureSeeds = crackedStructureSeeds != null ? crackedStructureSeeds : Collections.emptyList();
            this.structures = structures != null ? structures : Collections.emptyList();
            this.gtnhVeins = gtnhVeins != null ? gtnhVeins : Collections.emptyList();
            this.biomes = biomes != null ? biomes : Collections.emptyList();
        }
    }

    public SeedCrackerSnapshot getSeedCrackerStatus() {
        GtnhSeedCracker cracker = MiningManager.get().getSeedCracker();
        WorldFeatureScanner scanner = cracker.getScanner();
        List<SeedObservations.StructureObs> structs = GtnhSeedCrackerMath.validStructures(scanner.getStructures());
        List<SeedObservations.GtnhVeinObs> veins = scanner.getGtnhVeins();
        List<SeedObservations.BiomeObs> biomes = scanner.getBiomes();
        var world = Minecraft.getMinecraft().theWorld;
        var pool = world == null ? null : GtnhOreSimulator.getDimensionPool(world, GtnhOreSimulator.getDimensionName(world));
        var usable = cracker.usableVeins(pool);
        var readiness = cracker.checkStart(world, structs, biomes.size(), pool, usable.size());
        boolean canStart = readiness.ready();
        String guidance = readiness.guidance();
        return new SeedCrackerSnapshot(
                cracker.getStatus(),
                cracker.getStatus() == GtnhSeedCracker.Status.IDLE ? guidance : cracker.getStatusDetail(),
                cracker.isRunning(),
                cracker.getProgressFraction(),
                MiningConfig.autoScanSeedFeatures,
                scanner.getScannedChunkCount(),
                scanner.getDungeons().size(), scanner.supportsSmallOres() ? scanner.originOres() : -1, scanner.rockSamples(),
                scanner.getOilSprings(), cracker.oilResult(),
                guidance,
                canStart, usable.size(), cracker.pendingOreSeed(),
                cracker.getCrackedSeed64(),
                cracker.getCrackedStructureSeeds(),
                structs,
                veins,
                biomes);
    }

    public UiActionResult parseAndApplySeed(String raw, boolean persist) {
        if (raw == null || raw.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_SEED",
                    RtsI18n.zhEn("请输入 64 位整数 / 48 位 S48 或字符串种子。",
                            "Please enter a 64-bit integer, 48-bit S48, or string seed."));
        }
        MiningSeed seed;
        try {
            seed = MiningSeed.parse(raw);
        } catch (NumberFormatException invalid) {
            return UiActionResult.fail("INVALID_SEED", RtsI18n.zhEn(
                    "种子数值无效。请检查 64 位整数或 S48 的范围。", "Invalid seed. Check the 64-bit integer or S48 range."));
        }
        if (!applyManualSeed(seed.value(), seed.oreOnly(), persist)) return seedMismatch();
        if (persist && !MiningManager.get().hasSavedSeed()) {
            return UiActionResult.ok(RtsI18n.zhEn("种子仅本次生效。请检查服务器地址和配置目录写入权限。",
                    "Seed applied for this session only. Check the server address and config folder permissions."));
        }
        if (seed.oreOnly()) {
            return UiActionResult.ok(RtsI18n.zhEn("已为当前维度应用 S48。", "Applied S48 to this dimension."));
        }
        return UiActionResult.ok(RtsI18n.zhEn("已应用世界种子 ", "Applied world seed ") + seed.value());
    }

    private static UiActionResult seedMismatch() {
        return UiActionResult.fail("SEED_MISMATCH", RtsI18n.zhEn(
                "地形或已探明矿脉与输入不符。未应用，原种子不变。",
                "Terrain or vein mismatch. Input rejected. Previous seed unchanged."));
    }

    public void setAutoScanSeedFeatures(boolean enabled) {
        MiningConfig.autoScanSeedFeatures = enabled;
        MiningConfig.save();
    }

    private static boolean nearbyVillagers(Minecraft mc) {
        for (Object entity : mc.theWorld.loadedEntityList) {
            if (entity instanceof net.minecraft.entity.passive.EntityVillager villager
                    && villager.getDistanceSqToEntity(mc.thePlayer) <= 64 * 64) return true;
        }
        return false;
    }

    public UiActionResult scanLoadedChunksNow(int radiusChunks) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            return UiActionResult.fail("NO_WORLD", RtsI18n.zhEn("请先进入世界再扫描周围区块。", "Please enter a world before scanning nearby chunks."));
        }
        int pcx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
        int pcz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
        int r = Math.max(1, Math.min(8, radiusChunks));
        WorldFeatureScanner scanner = MiningManager.get().getSeedCracker().getScanner();
        int previousSprings = scanner.getOilSprings().size();
        int scanned = scanner.scanLoadedChunksNow(mc.theWorld, pcx, pcz, r);
        if (scanned > 0) scanner.saveObservations(false);
        MiningManager.get().refreshSurvey();
        int springs = scanner.getOilSprings().size();
        if (springs > previousSprings) return UiActionResult.ok(RtsI18n.zhEnf(
                "新发现 %d 处天然油池，已记录 %d 处。", "Found %d new oil springs, %d recorded.",
                springs - previousSprings, springs));
        if (scanner.supportsSmallOres() && scanner.originOres() > 0 && Math.abs(pcx - 1) <= r && Math.abs(pcz - 1) <= r) {
            return UiActionResult.ok(RtsI18n.zhEnf("已扫 %d 个区块，原点小矿 %d，岩石样本 %d。",
                    "Scanned %d chunks, %d origin ores, %d rock samples.", scanned, scanner.originOres(), scanner.rockSamples()));
        }
        for (var obs : scanner.getStructures()) {
            if ((obs.type == SeedObservations.StructureType.VILLAGE || obs.type == SeedObservations.StructureType.GTNH_VILLAGE)
                    && !scanner.manual(obs) && Math.abs(obs.chunkX - pcx) <= r && Math.abs(obs.chunkZ - pcz) <= r) {
                return UiActionResult.ok(obs.type.displayLabel() + RtsI18n.zhEn(" · 起始区块 ", " · Start chunk ")
                        + obs.chunkX + ", " + obs.chunkZ);
            }
        }
        if (scanned > 0 && nearbyVillagers(mc)) {
            return UiActionResult.ok(RtsI18n.zhEn("附近有村民，尚未定位村庄中心。请靠近水井或村牌重扫。",
                    "Villagers nearby. Rescan near the well or village sign to locate the start chunk."));
        }
        return UiActionResult.ok(RtsI18n.zhEn("已扫描 " + scanned + " 个已加载区块（半径 " + r + "ch）。",
                "Scanned " + scanned + " loaded chunks (radius " + r + "ch)."));
    }

    /**
     * 手动录入一处 GTNH 结构区块观测：按当前已加载模组配置（如 RWWG 村庄、LootGames 地牢、AE2 陨石网格参数）
     * 构造观测对象，并按该结构实际的 {@code offsetRange} 动态校验有效区域偏移范围 {@code 0..maxOff}。
     */
    public UiActionResult addStructureObservation(SeedObservations.StructureType type, int chunkX, int chunkZ) {
        if (type == null) return UiActionResult.fail("INVALID_TYPE", RtsI18n.zhEn("请选择 GTNH 结构类型。", "Please select a GTNH structure type."));
        // 按 GTNH 实际模组配置网格参数（spacing / separation / offsetRange）构造结构观测，而非固定 32/24 硬编码
        SeedObservations.StructureObs obs = MiningManager.get().getSeedCracker().getScanner().configuredStructure(type, chunkX, chunkZ);
        if (!obs.isValidRegionOffset()) {
            int maxOff = Math.max(0, obs.offsetRange - 1);
            return UiActionResult.fail("INVALID_OFFSET",
                    RtsI18n.zhEn("区块 (" + chunkX + "," + chunkZ + ") 区域偏移 off(" + obs.offsetX + "," + obs.offsetZ
                                    + ") 越界，该结构仅能生成于有效偏移范围 (0.." + maxOff + ")。",
                            "Chunk (" + chunkX + "," + chunkZ + ") region offset off(" + obs.offsetX + "," + obs.offsetZ
                                    + ") out of bounds; valid offset range is 0.." + maxOff + "."));
        }
        MiningManager.get().getSeedCracker().getScanner().addManualStructure(obs);
        return UiActionResult.ok(RtsI18n.zhEn("已添加结构观测：", "Added structure observation: ") + type.displayLabel()
                + " @ Chunk(" + chunkX + "," + chunkZ + ") reg(" + obs.regionX + "," + obs.regionZ
                + ") off(" + obs.offsetX + "," + obs.offsetZ + ")");
    }

    public boolean removeStructureObservation(SeedObservations.StructureObs obs) {
        return MiningManager.get().getSeedCracker().getScanner().removeStructure(obs);
    }

    public boolean removeVeinObservation(SeedObservations.GtnhVeinObs obs) {
        return MiningManager.get().getSeedCracker().getScanner().removeGtnhVein(obs);
    }

    public boolean removeBiomeObservation(SeedObservations.BiomeObs obs) {
        return MiningManager.get().getSeedCracker().getScanner().removeBiome(obs);
    }

    public boolean removeOilSpring(SeedObservations.OilSpringObs spring) {
        var cracker = MiningManager.get().getSeedCracker();
        if (cracker.isRunning() || !cracker.getScanner().removeOilSpring(spring)) return false;
        cracker.clearResult();
        cracker.getScanner().saveObservations(false);
        return true;
    }

    public UiActionResult startSeedCracker() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) {
            return UiActionResult.fail("NO_WORLD", RtsI18n.zhEn("请先进入世界再启动种子反推。", "Please enter a world before starting SeedCracker."));
        }
        MiningManager manager = MiningManager.get();
        GtnhSeedCracker cracker = manager.getSeedCracker();
        var world = mc.theWorld;
        if (world.provider == null || world.provider.dimensionId != manager.dimensionId()) {
            return UiActionResult.fail("SWITCHING", RtsI18n.zhEn("正在切换维度，请稍后重试。", "Dimension changing. Retry shortly."));
        }
        long revision = manager.getSeedRevision();
        boolean started = cracker.startRecovery(world, result -> mc.func_152344_a((Runnable) () -> {
            // 工作线程结束后，用户可能已经换服、取消或手动修改了种子。
            if (mc.theWorld == world && manager.applyRecoveredSeed(result, revision)) invalidateCaches();
        }));
        return started
                ? UiActionResult.ok(RtsI18n.zhEn("正在按当前维度的样本反推种子。",
                        "Checking seeds against this dimension."))
                : UiActionResult.fail("CRACK_FAILED", cracker.getStatusDetail());
    }

    public void cancelSeedCracker() {
        MiningManager.get().getSeedCracker().cancel();
    }

    public void resetSeedCracker() {
        MiningManager.get().getSeedCracker().reset();
    }
}
