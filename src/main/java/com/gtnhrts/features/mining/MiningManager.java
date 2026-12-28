package com.gtnhrts.features.mining;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.VisualProspectingBridge;
import com.gtnhrts.compat.VisualProspectingBridge.Observation;
import com.gtnhrts.features.mining.GtnhOreSimulator.PredictedOilField;
import com.gtnhrts.features.mining.GtnhOreSimulator.TerrainCoverage;
import com.gtnhrts.features.mining.automation.OreMiningController;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PlacementRule;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCracker;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedResolution;
import com.gtnhrts.features.mining.seedcracker.VeinEvidence;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.NetworkManager;
import net.minecraft.world.World;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * GTNH OreSim、SeedCracker 种子反推与 种子导引自动挖矿的客户端核心协调器。
 */
public final class MiningManager {
    public enum SeedSource {
        NONE("None", "gui.gtnhrts.oresim.source.none"),
        SINGLEPLAYER("Singleplayer Auto", "gui.gtnhrts.oresim.source.singleplayer"),
        SAVED("Saved Config", "gui.gtnhrts.oresim.source.saved"),
        MANUAL("Manual", "gui.gtnhrts.oresim.source.manual"),
        CRACKED("SeedCracker", "gui.gtnhrts.oresim.source.cracked"),
        ORE_ONLY("Ores and structure candidates (S48)", "gui.gtnhrts.oresim.source.ore_only"),
        OVERWORLD_ORES("Overworld S48", "gui.gtnhrts.oresim.source.overworld_ores");

        public boolean oreOnly() {
            return this == ORE_ONLY || this == OVERWORLD_ORES;
        }

        public final String label;
        private final String langKey;

        SeedSource(String label, String langKey) {
            this.label = label;
            this.langKey = langKey;
        }

        public String displayLabel() {
            return RtsI18n.tr(langKey, label);
        }
    }

    private record CachedVeinRoll(VeinRoll first, VeinRoll roll, TerrainCoverage terrain, Observation observed, GtnhVeinObs scan) {}

    private static final MiningManager INSTANCE = new MiningManager();
    /** 必须大于 (2 * maxChunkRadius + 1)^2 = (2 * 8 + 1)^2 = 289，以防在半径 >= 129 时发生缓存反复抖动淘汰。 */
    private static final int MAX_CACHED_CHUNKS = 512;
    private static final int MAX_CACHED_VEIN_ROLLS = 2048;
    private static final int CHUNKS_COMPUTED_PER_TICK = 4;

    private final MinedOreTracker tracker = new MinedOreTracker();
    // 每个维度各自保留观测，断开连接时一起释放。
    private volatile GtnhSeedCracker seedCracker = new GtnhSeedCracker();
    private final Map<Integer, GtnhSeedCracker> dimensions = new java.util.HashMap<>();
    private int ticksUntilSave = 200;
    private record SessionSeed(long value, SeedSource source, boolean recovered, boolean blocked) {}
    private final Map<Integer, SessionSeed> sessionSeeds = new java.util.HashMap<>();
    private String dimensionName = "";
    private boolean standardOrePlanet;
    private String seedKey = "";
    private final OreMiningController miner = new OreMiningController(this);
    private final ExplorationRadar radar = new ExplorationRadar(this);
    private final SurfaceOilNavigation surfaceOil = new SurfaceOilNavigation(this);

    public ExplorationRadar radar() { return radar; }
    public SurfaceOilNavigation surfaceOil() { return surfaceOil; }

    private final ConcurrentHashMap<Long, List<PredictedOre>> chunkOreCache = new ConcurrentHashMap<>(256);
    private final ConcurrentHashMap<Long, CachedVeinRoll> veinRollCache = new ConcurrentHashMap<>(256);
    private volatile List<VeinRoll> nearbyVeins = Collections.emptyList();
    private volatile List<PredictedOilField> nearbyOilFields = Collections.emptyList();

    private volatile boolean hasSeed = false;
    private volatile long activeSeed = 0L;
    private volatile long seedRevision;
    private volatile SeedSource seedSource = SeedSource.NONE;
    private String currentWorldKey = "";
    private volatile NetworkManager connection;
    private int currentDimId = Integer.MIN_VALUE;
    private int lastCenterCx = Integer.MIN_VALUE;
    private int lastCenterCz = Integer.MIN_VALUE;
    private int beaconRefreshCooldown = 0;
    private long lastVeinRevision = -1;
    private volatile VeinEvidence evidence = VeinEvidence.NONE;
    private volatile boolean predictionBlocked;
    private boolean recoveredLowBits;

    private MiningManager() {}

    public static MiningManager get() {
        return INSTANCE;
    }

    public MinedOreTracker getTracker() {
        return tracker;
    }

    public GtnhSeedCracker getSeedCracker() {
        return seedCracker;
    }

    public OreMiningController getMiner() {
        return miner;
    }

    public int dimensionId() { return currentDimId; }
    public String dimensionName() { return dimensionName; }

    public boolean hasSeed() {
        return hasSeed && !predictionBlocked;
    }

    public boolean isPredictionBlocked() {
        return predictionBlocked;
    }

    public VeinEvidence getVeinEvidence() {
        return evidence;
    }

    PlacementRule placementRule(long seed, int dimension) {
        return hasSeed && activeSeed == seed && currentDimId == dimension
                ? evidence.predictionRule() : PlacementRule.CURRENT;
    }

    public boolean hasWorldSeed() {
        return hasSeed() && !seedSource.oreOnly();
    }

    public long getSeedRevision() {
        return seedRevision;
    }

    public long getActiveSeed() {
        return activeSeed;
    }

    public SeedSource getSeedSource() {
        return seedSource;
    }

    public synchronized boolean hasSavedSeed() {
        return hasSeed && seedSource != SeedSource.OVERWORLD_ORES
                && MiningConfig.saved(seedKey, activeSeed, seedSource.oreOnly());
    }

    public synchronized void setWorldSeed(long seed, SeedSource source, boolean persist) {
        activateSeed(seed, source, persist, false);
    }

    private void activateSeed(long seed, SeedSource source, boolean persist, boolean recovered) {
        seedRevision++;
        this.activeSeed = seed;
        this.hasSeed = true;
        this.seedSource = source != null ? source : SeedSource.MANUAL;
        recoveredLowBits = recovered;
        lastVeinRevision = -1;
        invalidateSimulationCaches();
        refreshSurvey();
        if (persist && hasSeed() && !seedKey.isEmpty() && seedSource != SeedSource.OVERWORLD_ORES) {
            if (seedSource == SeedSource.ORE_ONLY) MiningConfig.savePartialSeed(seedKey, seed);
            else MiningConfig.saveSeed(seedKey, seed);
        }
    }

    private VeinEvidence checkVeins(long seed) {
        if (!Loader.isModLoaded("gregtech") || dimensionName.isEmpty()) return VeinEvidence.NONE;
        World world = Minecraft.getMinecraft().theWorld;
        if (world == null || world.provider == null || world.provider.dimensionId != currentDimId) return VeinEvidence.NONE;
        return seedCracker.checkVeins(seed, GtnhOreSimulator.getDimensionPool(world, dimensionName));
    }

    /** 先核验再切换。输错种子时继续使用原来的有效记录。 */
    public synchronized boolean tryManualSeed(long seed, boolean oreOnly, boolean persist) {
        refreshSurvey();
        VeinEvidence match = checkVeins(seed);
        if (seedCracker.getScanner().getTerrain().conflict() || match.contradictsSeed()) return false;
        if (oreOnly && Objects.equals(seedCracker.pendingOreSeed(), seed)
                && (match.checked() < GtnhSeedCracker.REVIEW_VEINS || !match.supportsSeed())) return false;
        seedCracker.clearResult();
        setWorldSeed(seed, oreOnly ? SeedSource.ORE_ONLY : SeedSource.MANUAL, persist);
        return hasSeed();
    }

    /** 反推结果只能更新发起任务时的世界和种子，不能覆盖手填值或单人世界的真实种子。 */
    public synchronized boolean applyRecoveredSeed(SeedResolution result, long expectedRevision) {
        if (seedRevision != expectedRevision || !seedCracker.isCurrent(result) || result.seed() == null) return false;
        if (seedSource == SeedSource.MANUAL || seedSource == SeedSource.SINGLEPLAYER
                || seedSource == SeedSource.SAVED) return false;
        boolean full = result.kind() == SeedResolution.Kind.WORLD;
        if (!full && (result.kind() != SeedResolution.Kind.ORE_ONLY || seedSource == SeedSource.CRACKED)) return false;

        // 后台求解结束到主线程接收结果之间，玩家仍可增删矿点。
        VeinEvidence latest = checkVeins(result.seed());
        if (latest.contradictsSeed() || (!full && !latest.supportsSeed())) return false;

        activateSeed(result.seed(), full ? SeedSource.CRACKED : SeedSource.ORE_ONLY, false, !full);
        if (hasSeed()) {
            // 连同核验依据一起落盘。重进若证据不足仍暂停预测，不能将自动低位当成手填种子。
            seedCracker.getScanner().saveObservations(true);
            MiningConfig.saveRecovered(seedKey, result.seed(), full);
        }
        return hasSeed();
    }

    public synchronized void clearSeed() {
        seedCracker.clearResult();
        sessionSeeds.remove(currentDimId);
        MiningConfig.forgetSeed(seedKey);
        deactivateSeed();
    }

    private void deactivateSeed() {
        seedRevision++;
        this.hasSeed = false;
        this.activeSeed = 0L;
        this.seedSource = SeedSource.NONE;
        evidence = VeinEvidence.NONE;
        predictionBlocked = false;
        recoveredLowBits = false;
        invalidateSimulationCaches();
    }

    /** 只在矿点有增删时重新计分。后续观测推翻旧记录时暂停使用，保留文件供玩家核对。 */
    public void refreshSurvey() {
        var scanner = seedCracker.getScanner();
        long revision = scanner.getVeinRevision();
        if (revision != lastVeinRevision) {
            GtnhVeinObs change = scanner.singleChangeSince(lastVeinRevision);
            lastVeinRevision = revision;
            if (change == null) {
                chunkOreCache.clear();
            } else if (change.dimId == currentDimId) {
                // 与 simulateChunk 查找潜在矿脉中心的范围对称，避免每探明一个矿点重建整片透视缓存。
                for (int x = change.oreseedX - 2; x <= change.oreseedX + 2; x++) {
                    for (int z = change.oreseedZ - 2; z <= change.oreseedZ + 2; z++) {
                        chunkOreCache.remove(GtnhOreSimMath.packChunkPos(x, z));
                    }
                }
            }
            beaconRefreshCooldown = 0;
            if (change == null || change.dimId == currentDimId) {
                PlacementRule previous = evidence.predictionRule();
                evidence = hasSeed ? checkVeins(activeSeed) : VeinEvidence.NONE;
                if (previous != evidence.predictionRule()) {
                    seedRevision++;
                    invalidateSimulationCaches();
                }
            }
        }
        boolean blocked = hasSeed && seedSource != SeedSource.SINGLEPLAYER
                && (scanner.getTerrain().conflict() || evidence.contradictsSeed()
                    || (recoveredLowBits && !evidence.supportsSeed()));
        if (blocked != predictionBlocked) {
            predictionBlocked = blocked;
            if (blocked && miner.isActive()) miner.stop(false);
            invalidateSimulationCaches();
        }
    }

    public synchronized void invalidateSimulationCaches() {
        chunkOreCache.clear();
        veinRollCache.clear();
        nearbyVeins = Collections.emptyList();
        nearbyOilFields = Collections.emptyList();
        lastCenterCx = Integer.MIN_VALUE;
        lastCenterCz = Integer.MIN_VALUE;
        beaconRefreshCooldown = 0;
    }

    /**
     * 纯客户端本地单人存档种子检测：直接从磁盘读取 {@code saves/<folder>/level.dat}
     * （零服务端世界对象窥探）。在多人联机服务器上返回 false。
     */
    public boolean tryAutoDetectSingleplayerSeed() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || !mc.isSingleplayer() || mc.mcDataDir == null) {
                return false;
            }
            String folderName = null;
            try {
                if (mc.getIntegratedServer() != null) {
                    folderName = mc.getIntegratedServer().getFolderName();
                }
            } catch (Throwable ignored) {}
            if ((folderName == null || folderName.isEmpty())
                    && mc.theWorld != null && mc.theWorld.getWorldInfo() != null) {
                folderName = mc.theWorld.getWorldInfo().getWorldName();
            }
            if (folderName == null || folderName.isEmpty()) {
                return false;
            }
            if (mc.theWorld == null || mc.theWorld.provider == null
                    || mc.theWorld.provider.dimensionId != currentDimId) return false;
            File dir = new File(new File(mc.mcDataDir, "saves"), folderName);
            File levelDat = new File(dir, "level.dat");
            if (currentDimId != 0) {
                String provider = mc.theWorld.provider.getClass().getName();
                // 暮色可以配置独立种子，此时直接使用其 WorldProvider 的规则。
                if (MiningSeed.TWILIGHT_PROVIDER.equals(provider)) {
                    Object override = Class.forName("twilightforest.TwilightForestMod")
                            .getField("twilightForestSeed").get(null);
                    if (override instanceof String text && !text.isEmpty()) {
                        setWorldSeed(mc.theWorld.provider.getSeed(), SeedSource.SINGLEPLAYER, false);
                        return true;
                    }
                }
                String sub = mc.theWorld.provider.getSaveFolder();
                File separate = sub == null || sub.isEmpty() ? null : new File(new File(dir, sub), "level.dat");
                if (separate != null && separate.isFile()) levelDat = separate;
                else if (!MiningSeed.sharesOverworldSeed(currentDimId, provider, standardOrePlanet)) return false;
            }
            if (!levelDat.isFile()) return false;
            try (FileInputStream fis = new FileInputStream(levelDat)) {
                NBTTagCompound root = CompressedStreamTools.readCompressed(fis);
                if (root == null || !root.hasKey("Data", 10)) {
                    return false;
                }
                NBTTagCompound data = root.getCompoundTag("Data");
                if (!data.hasKey("RandomSeed", 4)) {
                    return false;
                }
                long seed = data.getLong("RandomSeed");
                setWorldSeed(seed, SeedSource.SINGLEPLAYER, false);
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    public List<PredictedOre> getCachedChunkOres(int chunkX, int chunkZ) {
        List<PredictedOre> list = chunkOreCache.get(GtnhOreSimMath.packChunkPos(chunkX, chunkZ));
        return list != null ? list : Collections.emptyList();
    }

    public List<VeinRoll> getNearbyVeinsSnapshot() {
        return nearbyVeins;
    }

    public List<PredictedOilField> getNearbyOilFieldsSnapshot() {
        return nearbyOilFields;
    }

    public VeinRoll getCachedOrPredictVeinAtOreChunk(World world, int dimId, String dimName,
                                                     int oreseedX, int oreseedZ) {
        VeinRoll first = GtnhOreSimulator.predictVeinAtOreChunk(activeSeed, dimId, dimName, oreseedX, oreseedZ, null);
        return first == null ? null : resolveVein(world, dimId, dimName, first);
    }

    /** 区块首次载入或探矿记录变化后，雷达和世界内标记都不能继续使用旧的首次抽取结果。 */
    public VeinRoll resolveVein(World world, int dimId, String dimName, VeinRoll first) {
        long key = GtnhOreSimMath.packChunkPos(first.oreseedX, first.oreseedZ);
        TerrainCoverage terrain = GtnhOreSimulator.terrainCoverage(world, first.oreseedX, first.oreseedZ);
        Observation observed = VisualProspectingBridge.getVein(world, dimId, first.oreseedX, first.oreseedZ);
        GtnhVeinObs scan = GtnhOreSimulator.scannedVein(world, dimId, first.oreseedX, first.oreseedZ);
        PlacementRule rule = placementRule(activeSeed, dimId);
        if (rule == PlacementRule.CURRENT && terrain == TerrainCoverage.UNLOADED && observed == null && scan == null)
            return first;
        CachedVeinRoll cached = veinRollCache.get(key);
        // 切换语言或重建维度矿脉池时，同一个位置也需要更新显示名。
        if (cached != null && cached.first.oreveinSeed == first.oreveinSeed && cached.first.vein == first.vein
                && cached.terrain == terrain && cached.scan == scan && Objects.equals(cached.observed, observed)) {
            return cached.roll;
        }
        VeinRoll roll = GtnhOreSimulator.resolvePlacement(first, GtnhOreSimulator.getDimensionPool(world, dimName),
                world, observed, scan, terrain, rule);
        if (veinRollCache.size() >= MAX_CACHED_VEIN_ROLLS) veinRollCache.clear();
        veinRollCache.put(key, new CachedVeinRoll(first, roll, terrain, observed, scan));
        return roll;
    }

    private synchronized void leaveServer() {
        surfaceOil.reset();
        radar.reset();
        miner.stop(false);
        seedCracker.cancel();
        // 退出和界面上的“清除样本”是两种操作，不能用 reset 处理断线。
        for (var dimension : dimensions.values()) dimension.getScanner().saveObservations(true);
        dimensions.clear();
        seedCracker = new GtnhSeedCracker();
        GtnhOreSimulator.clearPoolCache();
        sessionSeeds.clear();
        tracker.clearAll();
        connection = null;
        seedKey = currentWorldKey = dimensionName = "";
        standardOrePlanet = false;
        currentDimId = Integer.MIN_VALUE;
        deactivateSeed();
    }

    private synchronized void enterDimension(World world, String worldKey, int dimId) {
        surfaceOil.reset();
        if (!worldKey.equals(currentWorldKey)) {
            leaveServer();
            currentWorldKey = worldKey;
        } else {
            seedCracker.cancel();
            seedCracker.getScanner().saveObservations(true);
            // 不能把借来的值缓存为独立种子，否则更正主世界后再次进门仍会用旧值。
            if (hasSeed && seedSource != SeedSource.OVERWORLD_ORES) {
                sessionSeeds.put(currentDimId, new SessionSeed(activeSeed, seedSource, recoveredLowBits, predictionBlocked));
            }
            miner.stop(false);
            tracker.clearAll();
            deactivateSeed();
        }
        currentDimId = dimId;
        seedKey = MiningConfig.savedKey(worldKey, dimId);
        dimensionName = GtnhOreSimulator.getDimensionName(world);
        standardOrePlanet = GtnhOreSimulator.isStandardOrePlanet(world);
        seedCracker = dimensions.computeIfAbsent(dimId, ignored -> new GtnhSeedCracker());
        seedCracker.getScanner().identifyWorld(world);
        seedCracker.getScanner().openObservations(MiningConfig.scanDirectory(), worldKey, dimId);
        ticksUntilSave = 200;
        SessionSeed previous = sessionSeeds.remove(dimId);
        if (previous != null) {
            activateSeed(previous.value(), previous.source(), false, previous.recovered());
        } else {
            MiningSeed saved = MiningConfig.readSeed(seedKey);
            if (worldKey.startsWith("sp:") && (dimId == 0 || saved == null) && tryAutoDetectSingleplayerSeed()) return;
            if (saved != null) activateSeed(saved.value(), saved.oreOnly() ? SeedSource.ORE_ONLY : SeedSource.SAVED,
                    false, MiningConfig.recoveredOre(seedKey));
            else useOverworldOres(world);
        }
    }

    private void useOverworldOres(World world) {
        String provider = world.provider.getClass().getName();
        if (!MiningSeed.sharesOverworldSeed(currentDimId, provider, standardOrePlanet)) return;
        SessionSeed main = sessionSeeds.get(0);
        if (main != null && main.blocked()) return;
        String overworldKey = MiningConfig.savedKey(currentWorldKey, 0);
        if (main == null && MiningConfig.recoveredOre(overworldKey)) return;
        MiningSeed source = main == null ? MiningConfig.readSeed(overworldKey)
                : new MiningSeed(main.value(), main.source().oreOnly());
        MiningSeed shared = MiningSeed.sharedOres(currentWorldKey, source);
        if (shared != null) setWorldSeed(shared.value(), SeedSource.OVERWORLD_ORES, false);
    }

    @SubscribeEvent
    public synchronized void onDisconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        // 直接关闭游戏可能没有下一帧。这里只写已采集的快照，世界与界面的清理由客户端线程负责。
        if (connection != null && event.manager == connection) seedCracker.getScanner().saveObservations(true);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            surfaceOil.reset();
            // 传送期间客户端可能临时没有世界或玩家。网络连接仍在时保留尚未保存的矿脉种子。
            if (!currentWorldKey.isEmpty() && (connection == null || !connection.isChannelOpen())) leaveServer();
            return;
        }
        World world = mc.theWorld;
        if (world.provider == null) return;
        int dimId = world.provider.dimensionId;
        NetworkManager network = mc.getNetHandler() == null ? null : mc.getNetHandler().getNetworkManager();
        if (connection != null && network != null && connection != network) leaveServer();
        // 直连和部分启动器可能不保留 ServerData。进入同一连接的其他维度时沿用已识别的地址。
        String worldKey = connection != null && network == connection && !mc.isSingleplayer()
                && currentWorldKey.startsWith("mp:") && !SurveyServer.UNKNOWN.equals(currentWorldKey)
                ? currentWorldKey : resolveWorldKey(mc, network);
        if (!worldKey.equals(currentWorldKey) || dimId != currentDimId) enterDimension(world, worldKey, dimId);
        if (network != null) connection = network;

        seedCracker.getScanner().identifyWorld(world);
        // 1. 被动式 SeedCracker 世界特征扫描（限流为每 tick 最多 2 个区块）
        if (MiningConfig.autoScanSeedFeatures) {
            seedCracker.getScanner().tickScan(mc);
        }
        if (--ticksUntilSave <= 0) {
            seedCracker.getScanner().saveObservations(false);
            ticksUntilSave = 200;
        }

        refreshSurvey();
        radar.tick(mc);
        surfaceOil.tick(mc);

        // 2. 当 ESP 透视或自动挖矿机需要时，在玩家周围增量填充 OreSim 区块预测缓存
        if (hasSeed() && (MiningConfig.espEnabled || miner.isActive()) && Loader.isModLoaded("gregtech")) {
            updateLocalSimulationCache(mc, world, dimId);
        }

        // 3. 若 种子导引挖矿机处于激活状态，则推进其状态机
        if (miner.isActive()) {
            try {
                miner.tick(mc);
            } catch (RuntimeException | LinkageError error) {
                com.gtnhrts.FailureLog.record(mc, "挖矿异常", "miner", error.getMessage(), error, miner::diagnosticContext);
                throw error;
            }
        }
    }

    private void updateLocalSimulationCache(Minecraft mc, World world, int dimId) {
        int pcx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
        int pcz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
        String dimName = GtnhOreSimulator.getDimensionName(world);

        // 每 tick 在 ESP 半径内最多计算 CHUNKS_COMPUTED_PER_TICK 个未缓存区块
        int chunkRadius = Math.max(2, Math.min(8, (MiningConfig.espRangeBlocks + 15) >> 4));
        int computed = 0;
        for (int r = 0; r <= chunkRadius && computed < CHUNKS_COMPUTED_PER_TICK; r++) {
            for (int dx = -r; dx <= r && computed < CHUNKS_COMPUTED_PER_TICK; dx++) {
                for (int dz = -r; dz <= r && computed < CHUNKS_COMPUTED_PER_TICK; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int cx = pcx + dx;
                    int cz = pcz + dz;
                    long key = GtnhOreSimMath.packChunkPos(cx, cz);
                    if (!chunkOreCache.containsKey(key)) {
                        List<PredictedOre> ores = GtnhOreSimulator.simulateChunk(
                                activeSeed, dimId, dimName, cx, cz, world, tracker, standardOrePlanet);
                        List<PredictedOre> imm = ores.isEmpty()
                                ? Collections.emptyList()
                                : Collections.unmodifiableList(ores);
                        chunkOreCache.put(key, imm);
                        computed++;
                    }
                }
            }
        }
        if (chunkOreCache.size() > MAX_CACHED_CHUNKS) {
            evictDistantChunks(pcx, pcz, chunkRadius + 3);
        }

        // 每当玩家跨越区块边界（或每隔 60 tick）时，刷新附近矿脉中心与地下油田列表
        if (beaconRefreshCooldown > 0) beaconRefreshCooldown--;
        if (pcx != lastCenterCx || pcz != lastCenterCz || beaconRefreshCooldown == 0) {
            lastCenterCx = pcx;
            lastCenterCz = pcz;
            beaconRefreshCooldown = 60;

            List<VeinRoll> veins = new ArrayList<>();
            OregenMode mode = GtnhOreSimulator.getActiveOregenMode();
            int vRad = Math.max(6, chunkRadius + 3);
            for (int cx = pcx - vRad; cx <= pcx + vRad; cx++) {
                for (int cz = pcz - vRad; cz <= pcz + vRad; cz++) {
                    if (!GtnhOreSimMath.isOreChunk(cx, cz, mode)) continue;
                    VeinRoll roll = getCachedOrPredictVeinAtOreChunk(world, dimId, dimName, cx, cz);
                    if (roll != null) {
                        veins.add(roll);
                    }
                }
            }

            List<PredictedOilField> oils = hasWorldSeed() && MiningConfig.showFluidFields
                    ? GtnhOreSimulator.findNearestOilFields(activeSeed, dimId,
                            mc.thePlayer.posX, mc.thePlayer.posZ, 2, "", 16)
                    : Collections.emptyList();

            this.nearbyVeins = veins.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(veins);
            this.nearbyOilFields = oils.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(oils));
        }
    }

    private void evictDistantChunks(int pcx, int pcz, int keepChebyshevRadius) {
        Iterator<Map.Entry<Long, List<PredictedOre>>> it = chunkOreCache.entrySet().iterator();
        while (it.hasNext() && chunkOreCache.size() > MAX_CACHED_CHUNKS) {
            long packed = it.next().getKey();
            int ecx = (int) (packed >> 32);
            int ecz = (int) packed;
            if (Math.max(Math.abs(ecx - pcx), Math.abs(ecz - pcz)) > keepChebyshevRadius) {
                it.remove();
            }
        }
    }

    static String resolveWorldKey(Minecraft mc, NetworkManager network) {
        if (mc.isSingleplayer()) {
            try {
                if (mc.getIntegratedServer() != null && mc.getIntegratedServer().getFolderName() != null) {
                    return "sp:" + mc.getIntegratedServer().getFolderName();
                }
                if (mc.theWorld != null && mc.theWorld.getWorldInfo() != null
                        && mc.theWorld.getWorldInfo().getWorldName() != null) {
                    return "sp:" + mc.theWorld.getWorldInfo().getWorldName();
                }
            } catch (Throwable ignored) {}
            return "sp:default";
        }
        ServerData sd = mc.func_147104_D();
        String listed = sd == null ? null : sd.serverIP;
        return SurveyServer.key(listed, (listed == null || listed.isBlank()) && network != null && network.isChannelOpen()
                ? network.getSocketAddress() : null);
    }
}
