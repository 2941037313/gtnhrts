package com.rtsforeman.legacy.features.mining.seedcracker;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.features.mining.GtnhOreSimulator.DimensionVeinPool;
import com.rtsforeman.legacy.features.mining.GtnhOreSimulator;
import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.BiomeObs;
import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.StructureObs;
import net.minecraft.world.World;
import net.minecraft.world.WorldType;
import net.minecraft.world.gen.layer.GenLayer;
import net.minecraft.world.gen.layer.IntCache;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

/**
 * GTNH 1.7.10 纯客户端世界种子异步反推（SeedCracker）后台控制器。
 *
 * <p>结合 {@link WorldFeatureScanner} 采集到的 1.7.10 遗迹结构、GTNH 矿脉与生物群系观测数据，
 * 调用 {@link GtnhSeedCrackerMath} 执行多线程 48 位 LCG 低位提升与 1.7.10 {@link GenLayer} 64 位完整种子还原。
 */
public final class GtnhSeedCracker {
    public enum Status {
        IDLE,
        CRACKING_48,
        LIFTING_64,
        CRACKED,
        ORE_ONLY,
        AMBIGUOUS,
        FAILED
    }

    private final WorldFeatureScanner scanner = new WorldFeatureScanner();
    // 每次求解独立计数并持有自己的取消标记。重开任务不能重新启用旧线程。
    private static final class Search {
        final AtomicBoolean cancelled = new AtomicBoolean();
        final AtomicLong checked = new AtomicLong();
        final AtomicLong total = new AtomicLong(1);
        Thread worker;
        volatile SeedResolution result;
        TerrainProfile terrain;
        int dimension;
        int attempts;
        final AtomicBoolean rejected = new AtomicBoolean();
        boolean retried;
        volatile Long pending;
        List<StructureObs> automatic;
    }

    private volatile Search current = new Search();

    private volatile Status status = Status.IDLE;
    private volatile String statusDetail = "";
    private volatile Long crackedSeed64 = null;
    private volatile List<Long> crackedStructureSeeds = Collections.emptyList();

    // 忽略一条结构或未通过群系核验时，只有足够多的矿点吻合才能交给用户复核。
    public static final int REVIEW_VEINS = 12;

    public Long pendingOreSeed() {
        Search run = current;
        return status == Status.ORE_ONLY ? run.pending : null;
    }

    public List<GtnhVeinObs> usableVeins(DimensionVeinPool pool) {
        if (pool == null || pool.totalWeight <= 0) return List.of();
        int dimension = scanner.dimensionId();
        return scanner.getGtnhVeins().stream()
                .filter(v -> VeinEvidence.usable(v, dimension, pool.respectsHeights) && pool.byName.containsKey(v.veinInternalName))
                .map(v -> VeinEvidence.forPool(v, pool.respectsHeights)).toList();
    }

    public WorldFeatureScanner getScanner() {
        return scanner;
    }

    public Status getStatus() {
        return status;
    }

    public String getStatusDetail() {
        if (statusDetail == null || statusDetail.isEmpty()) {
            return RtsI18n.tr("gtnhrts.cracker.ready", "Scan structures or enter start chunks.");
        }
        return statusDetail;
    }

    public Long getCrackedSeed64() {
        return crackedSeed64;
    }

    public List<Long> getCrackedStructureSeeds() {
        return crackedStructureSeeds;
    }

    public String guidance(GtnhSeedCrackerMath.Readiness state) {
        if (state == GtnhSeedCrackerMath.Readiness.TERRAIN_CONFLICT) return terrainConflictMessage();
        if (!scanner.scansSurface() && state == GtnhSeedCrackerMath.Readiness.NEED_ANCHOR) {
            return RtsI18n.zhEn("缺少可定位的结构，可手填本维度种子。", "No anchor structure. Enter this dimension’s seed.");
        }
        return switch (state) {
            case NEED_ANCHOR -> RtsI18n.zhEn("请找村庄水井、雪屋或柳条人。", "Find a village well, igloo or wicker man.");
            case NEED_MORE -> RtsI18n.zhEn("请再找一处村庄、神殿或 AE2 陨石。", "Find another village, temple or AE2 meteorite.");
            case READY -> RtsI18n.zhEn("结构样本已足够，可以开始反推。", "Enough structures to start recovery.");
            case TERRAIN_CONFLICT -> terrainConflictMessage();
        };
    }

    public boolean isRunning() {
        return status == Status.CRACKING_48 || status == Status.LIFTING_64;
    }

    public double getProgressFraction() {
        if (status == Status.CRACKED || status == Status.ORE_ONLY) return 1.0;
        Search run = current;
        return Math.min(1.0, (double) run.checked.get() / Math.max(1L, run.total.get()));
    }

    public boolean isCurrent(SeedResolution result) {
        Search run = current;
        return result != null && run.result == result && !run.cancelled.get()
                && scanner.dimensionId() == run.dimension && scanner.getTerrain().compatibleWith(run.terrain);
    }

    public synchronized void cancel() {
        current.cancelled.set(true);
        if (current.worker != null) current.worker.interrupt();
        if (isRunning()) {
            status = Status.IDLE;
            statusDetail = RtsI18n.tr("gtnhrts.cracker.cancelled", "Cancelled");
        }
    }

    public synchronized void clearResult() {
        cancel();
        current = new Search();
        crackedSeed64 = null;
        crackedStructureSeeds = Collections.emptyList();
        status = Status.IDLE;
        statusDetail = "";
    }

    public synchronized void reset() {
        clearResult();
        scanner.clear();
        statusDetail = RtsI18n.tr("gtnhrts.cracker.cleared", "Cleared observations");
    }

    /**
     * 在后台守护线程上启动异步 1.7.10 + GTNH 完整种子反推任务。
     *
     * @param world 当前客户端世界（用于获取当前维度 GTNH 矿脉池与世界类型 WorldType）
     * @param onSeedCracked 成功反推出唯一确认的 64 位种子时触发的回调
     */
    public boolean startCrack(World world, LongConsumer onSeedCracked) {
        return startRecovery(world, result -> {
            if (result.kind() == SeedResolution.Kind.WORLD && onSeedCracked != null) {
                onSeedCracked.accept(result.seed());
            }
        });
    }

    public synchronized boolean startRecovery(World world, Consumer<SeedResolution> onResolved) {
        if (isRunning()) return false;
        crackedSeed64 = null;
        crackedStructureSeeds = Collections.emptyList();

        current.cancelled.set(true);
        current = new Search();
        scanner.identifyWorld(world);
        TerrainProfile terrain = scanner.getTerrain();
        if (world == null || world.provider == null) {
            status = Status.FAILED;
            statusDetail = RtsI18n.zhEn("请先进入世界。", "Enter a world first.");
            return false;
        }

        List<StructureObs> structs = GtnhSeedCrackerMath.validStructures(scanner.getStructures());
        var readiness = GtnhSeedCrackerMath.readiness(structs, terrain.conflict());
        if (readiness != GtnhSeedCrackerMath.Readiness.READY) {
            status = Status.IDLE;
            statusDetail = guidance(readiness);
            return false;
        }
        DimensionVeinPool pool = GtnhOreSimulator.getDimensionPool(world, GtnhOreSimulator.getDimensionName(world));
        List<GtnhVeinObs> veins = usableVeins(pool);
        List<BiomeObs> biomes = scanner.getBiomes();
        WorldType wt = world.getWorldInfo() == null ? null : world.getWorldInfo().getTerrainType();

        Search run = current;
        run.terrain = terrain;
        run.dimension = world.provider.dimensionId;
        run.automatic = structs.stream().filter(obs -> !scanner.manual(obs)).limit(16).toList();
        run.attempts = veins.isEmpty() ? 0 : GtnhOreSimulator.placementAttempts();
        status = Status.CRACKING_48;
        statusDetail = RtsI18n.trf("gtnhrts.cracker.cracking_48",
                "Checking %d structures for candidate seeds…", structs.size());

        Thread t = new Thread(() -> runCrackWorker(run, structs, veins, biomes, pool, wt, onResolved),
                "gtnhrts-seedcracker");
        t.setDaemon(true);
        run.worker = t;
        t.start();
        return true;
    }

    private List<Long> searchStructures(Search run, List<StructureObs> structs, List<GtnhVeinObs> veins,
                                         DimensionVeinPool pool) {
        LongPredicate verifier = GtnhSeedCrackerMath.verifier(veins, pool.veins, pool.totalWeight,
                pool.oreVeinChance, run.attempts);
        LongPredicate checkCandidate = seed -> {
            if (verifier.test(seed)) return true;
            if (!run.rejected.get()) run.rejected.set(true);
            return false;
        };
        List<Long> candidates = GtnhSeedCrackerMath.crackStructureSeeds48(structs, checkCandidate,
                0, 1 << 28, SeedResolution.MAX_CANDIDATES + 1, run.cancelled, run.checked, run.total);
        if (candidates.isEmpty() && structs.size() >= 4 && !run.automatic.isEmpty()) {
            synchronized (this) {
                if (current != run || run.cancelled.get()) return List.of();
                run.retried = true;
                statusDetail = RtsI18n.zhEn("正在排查可能误识别的结构…", "Checking for misidentified structures…");
            }
            candidates = GtnhSeedCrackerMath.retryOneOutlier(structs, run.automatic, checkCandidate,
                    run.cancelled, run.checked, run.total);
        }
        return candidates;
    }

    private void runCrackWorker(Search run, List<StructureObs> structs, List<GtnhVeinObs> veins,
                                List<BiomeObs> biomes, DimensionVeinPool pool, WorldType worldType,
                                Consumer<SeedResolution> onResolved) {
        try {
            List<Long> candidates = searchStructures(run, structs, veins, pool);

            // RWG、RTG 的群系生成不服从原版 GenLayer，不能用它们补出高 16 位。
            boolean verify = !run.retried && run.dimension == 0 && run.terrain.allowsVanillaCheck()
                    && !biomes.isEmpty() && usesVanillaBiomes(worldType) && !candidates.isEmpty()
                    && candidates.size() <= SeedResolution.MAX_CANDIDATES;
            synchronized (this) {
                if (current != run || run.cancelled.get()) return;
                crackedStructureSeeds = List.copyOf(candidates);
                if (verify) {
                    status = Status.LIFTING_64;
                    statusDetail = RtsI18n.trf("gtnhrts.cracker.lifting",
                            "Checking %d candidates against %d biomes...", candidates.size(), biomes.size());
                    run.checked.set(0);
                    run.total.set(65536L * candidates.size());
                }
            }
            LongPredicate biomeCheck = verify ? seed -> {
                boolean matches = matchesBiomes1710(seed, worldType, biomes);
                run.checked.incrementAndGet();
                return matches;
            } : null;
            SeedResolution result = SeedResolution.resolve(candidates, biomeCheck, run.cancelled);
            synchronized (this) {
                if (current != run || run.cancelled.get()) return;
                TerrainProfile latest = scanner.getTerrain();
                if (scanner.dimensionId() != run.dimension || !latest.compatibleWith(run.terrain)) {
                    status = Status.FAILED;
                    statusDetail = terrainConflictMessage();
                    return;
                }
                if (candidates.isEmpty() && run.rejected.get()) {
                    status = Status.FAILED;
                    statusDetail = RtsI18n.zhEn("结构候选均未通过矿脉核验，请检查本维度的样本。",
                            "No structure candidate passed vein verification. Check the local observations.");
                    return;
                }
                if (verify && result.kind() == SeedResolution.Kind.NO_MATCH) {
                    status = Status.FAILED;
                    statusDetail = RtsI18n.zhEn("低位有候选，但群系核验失败，请核对服务器地形设置。",
                            "Low bits found but biome verification failed. Check the server terrain settings.");
                    if (candidates.size() == 1) {
                        long low = candidates.get(0);
                        VeinEvidence match = checkVeins(low, pool);
                        if (match.checked() >= REVIEW_VEINS && match.supportsSeed()) {
                            offerPartial(run, low, match, RtsI18n.zhEn("群系未通过，仅可试用矿脉低位", "Biome mismatch. Ore candidate only"));
                        }
                    }
                    return;
                }
                if (result.seed() != null) {
                    VeinEvidence evidence = checkVeins(result.seed(), pool);
                    if (evidence.contradictsSeed()) {
                        status = Status.FAILED;
                        statusDetail = RtsI18n.zhEn("候选与矿脉不符，吻合 ", "Vein mismatch ")
                                + evidence.matched() + "/" + evidence.checked();
                        return;
                    }
                    if (result.kind() == SeedResolution.Kind.ORE_ONLY && (!evidence.supportsSeed()
                            || (run.retried && evidence.checked() < REVIEW_VEINS))) {
                        status = Status.AMBIGUOUS;
                        statusDetail = RtsI18n.zhEn("结构候选尚未通过核验，请再扫描附近矿脉。",
                                "Found a low-bit candidate. Survey more veins and retry.");
                        return;
                    }
                    if (run.retried) {
                        String reason = RtsI18n.zhEn("已重试，请核对结构", "Review structures");
                        for (StructureObs obs : structs) {
                            if (!GtnhSeedCrackerMath.matchesStructureFull(result.seed(), obs)) {
                                reason = RtsI18n.zhEn("疑似误识别 ", "Check ") + obs.type.displayLabel()
                                        + " (" + obs.chunkX + ", " + obs.chunkZ + ")";
                                break;
                            }
                        }
                        offerPartial(run, result.seed(), evidence, reason);
                        return;
                    }
                }
                run.result = result;
                publish(result);
                if (result.seed() != null && onResolved != null) onResolved.accept(result);
            }
        } catch (RuntimeException | LinkageError e) {
            synchronized (this) {
                if (current != run || run.cancelled.get()) return;
                GtnhRtsMod.LOG.error("SeedCracker worker error", e);
                status = Status.FAILED;
                statusDetail = RtsI18n.trf("gtnhrts.cracker.error", "Error: %s", String.valueOf(e.getMessage()));
            }
        }
    }

    /** 有冲突或搜索范围受限时仅展示候选，不走自动应用回调。 */
    private void offerPartial(Search run, long low, VeinEvidence evidence, String reason) {
        run.pending = low;
        statusDetail = reason + RtsI18n.zhEn(" · 矿脉吻合 ", " · Veins ") + evidence.matched() + "/" + evidence.checked()
                + " · S48=" + low;
        status = Status.ORE_ONLY;
    }

    private static String terrainConflictMessage() {
        return RtsI18n.zhEn("地形信息不一致，已停止反推。请核对主世界并重新扫描。",
                "Terrain mismatch. Check the Overworld and rescan.");
    }

    public VeinEvidence checkVeins(long seed, DimensionVeinPool pool) {
        if (pool == null || pool.veins.isEmpty()) return VeinEvidence.NONE;
        List<GtnhVeinObs> samples = usableVeins(pool);
        if (samples.isEmpty()) return VeinEvidence.NONE;
        return VeinEvidence.checkPrepared(seed, samples, pool.veins, pool.totalWeight, pool.oreVeinChance,
                GtnhOreSimulator.placementAttempts());
    }

    private void publish(SeedResolution result) {
        switch (result.kind()) {
            case WORLD -> {
                crackedSeed64 = result.seed();
                status = Status.CRACKED;
                statusDetail = RtsI18n.zhEn("群系核验通过，世界种子 ", "Verified world seed ") + result.seed();
            }
            case ORE_ONLY -> {
                status = Status.ORE_ONLY;
                statusDetail = RtsI18n.zhEn("可预测矿脉和结构候选，高 16 位未确认。", "Ores and structure candidates available. Upper 16 bits unknown. ")
                        + " S48=" + result.seed();
            }
            case AMBIGUOUS -> {
                status = Status.AMBIGUOUS;
                statusDetail = RtsI18n.zhEn("仍有多个候选，请增加村庄、神殿或陨石等结构。",
                        "Several candidates remain. Find more structures.");
            }
            case NO_MATCH -> {
                status = Status.FAILED;
                statusDetail = RtsI18n.zhEn("未找到低位候选，请核对结构区块和服务器生成配置。",
                        "No low-bit candidate. Check structure chunks and server generation settings.");
            }
            case CANCELLED -> status = Status.IDLE;
        }
    }

    // 超平坦、自定义生成器和未知类型均不能用原版噪声图核验高 16 位。
    static boolean usesVanillaBiomes(WorldType type) {
        return type == WorldType.DEFAULT || type == WorldType.DEFAULT_1_1
                || type == WorldType.LARGE_BIOMES || type == WorldType.AMPLIFIED;
    }

    public static boolean matchesBiomes1710(long candidateSeed, WorldType worldType, List<BiomeObs> biomes) {
        if (!usesVanillaBiomes(worldType) || biomes == null || biomes.isEmpty()) return false;
        GenLayer[] layers = GenLayer.initializeAllBiomeGenerators(candidateSeed, worldType);
        if (layers == null || layers.length < 2 || layers[1] == null) {
            throw new IllegalStateException("Missing block-level biome layer");
        }
        for (BiomeObs sample : biomes) {
            // 1.7.10 的缓存由所有层共享。只在一次坐标查询内持锁，及时归还临时数组。
            synchronized (IntCache.class) {
                IntCache.resetIntCache();
                int[] ids = layers[1].getInts(sample.blockX, sample.blockZ, 1, 1);
                if (ids == null || ids.length == 0) throw new IllegalStateException("Empty biome sample");
                if (ids[0] != sample.biomeId) return false;
            }
        }
        return true;
    }
}
