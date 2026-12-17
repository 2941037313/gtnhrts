package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.features.mining.GtnhOreSimulator.DimensionVeinPool;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.BiomeObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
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
    }

    private volatile Search current = new Search();

    private volatile Status status = Status.IDLE;
    private volatile String statusDetail = "";
    private volatile Long crackedSeed64 = null;
    private volatile List<Long> crackedStructureSeeds = Collections.emptyList();

    public WorldFeatureScanner getScanner() {
        return scanner;
    }

    public Status getStatus() {
        return status;
    }

    public String getStatusDetail() {
        if (statusDetail == null || statusDetail.isEmpty()) {
            return RtsI18n.tr("gtnhrts.cracker.ready", "Ready — explore structures & ore veins or add coordinates");
        }
        return statusDetail;
    }

    public Long getCrackedSeed64() {
        return crackedSeed64;
    }

    public List<Long> getCrackedStructureSeeds() {
        return crackedStructureSeeds;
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
                && scanner.getTerrain().compatibleWith(run.terrain);
    }

    public synchronized void cancel() {
        current.cancelled.set(true);
        if (current.worker != null) current.worker.interrupt();
        if (isRunning()) {
            status = Status.IDLE;
            statusDetail = RtsI18n.tr("gtnhrts.cracker.cancelled", "Cancelled");
        }
    }

    public synchronized void reset() {
        cancel();
        scanner.clear();
        crackedSeed64 = null;
        crackedStructureSeeds = Collections.emptyList();
        status = Status.IDLE;
        statusDetail = RtsI18n.tr("gtnhrts.cracker.cleared", "Cleared observations");
    }

    /**
     * 在后台守护线程上启动异步 1.7.10 + GTNH 完整种子反推任务。
     *
     * @param world 当前客户端世界（用于获取主世界 GTNH 矿脉池与世界类型 WorldType）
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

        scanner.identifyWorld(world);
        TerrainProfile terrain = scanner.getTerrain();
        if (world == null || world.provider == null || world.provider.dimensionId != 0 || terrain.conflict()) {
            status = Status.FAILED;
            statusDetail = terrain.conflict() ? terrainConflictMessage()
                    : RtsI18n.zhEn("请回到主世界再反推种子。", "Return to the Overworld to recover the seed.");
            return false;
        }

        List<StructureObs> structs = scanner.getStructures();
        List<GtnhVeinObs> veins = scanner.getGtnhVeins();
        List<BiomeObs> biomes = scanner.getBiomes();

        // 校验是否至少包含 1 处支持低位同余筛或 CRT 锚点步进的 GTNH 原生结构（现代村庄/雪屋/柳条人/原点精确陨石/原版神殿）
        if (!GtnhSeedCrackerMath.hasLowBitAnchor(structs)) {
            status = Status.FAILED;
            statusDetail = RtsI18n.trf("gtnhrts.cracker.need_structs",
                    "Need >= 1 GTNH anchor structure (GTNH Village / Igloo / Witchery Wicker Man); have %d", structs.size());
            return false;
        }
        // 多结构联合反推（>=2 处结构）仅需 24 bits 总约束熵；单锚点结构模式需搭配周边 GTNH 大型矿脉凑满 34 bits 以消除假阳性
        double bits = GtnhSeedCrackerMath.estimateConstraintBits(structs, veins);
        double minBits = structs.size() >= 2 ? 24.0 : 34.0;
        if (bits < minBits) {
            status = Status.FAILED;
            statusDetail = RtsI18n.trf("gtnhrts.cracker.low_entropy",
                    "Low entropy (%s bits). Scan nearby GTNH ore veins or structures (need >=%s bits).",
                    String.format("%.1f", bits), String.format("%.0f", minBits));
            return false;
        }

        DimensionVeinPool owPool = GtnhOreSimulator.getDimensionPool(world, "Overworld");
        WorldType wt = (world != null && world.getWorldInfo() != null && world.getWorldInfo().getTerrainType() != null)
                ? world.getWorldInfo().getTerrainType()
                : null;

        Search run = new Search();
        run.terrain = terrain;
        current = run;
        status = Status.CRACKING_48;
        statusDetail = RtsI18n.trf("gtnhrts.cracker.cracking_48",
                "Cracking 48-bit seed (%d structs, %d GTNH veins, %s bits)...",
                structs.size(), veins.size(), String.format("%.1f", bits));

        Thread t = new Thread(() -> runCrackWorker(run, structs, veins, biomes, owPool, wt, onResolved),
                "gtnhrts-seedcracker");
        t.setDaemon(true);
        run.worker = t;
        t.start();
        return true;
    }

    private void runCrackWorker(Search run, List<StructureObs> structs, List<GtnhVeinObs> veins,
                                List<BiomeObs> biomes, DimensionVeinPool pool, WorldType worldType,
                                Consumer<SeedResolution> onResolved) {
        try {
            List<Long> candidates = GtnhSeedCrackerMath.crackStructureSeeds48(
                    structs, veins, pool != null ? pool.veins : Collections.emptyList(),
                    pool != null ? pool.totalWeight : 0, pool != null ? pool.oreVeinChance : 80,
                    0, 1 << 28, SeedResolution.MAX_CANDIDATES + 1, run.cancelled, run.checked, run.total);

            // RWG、RTG 的群系生成不服从原版 GenLayer，不能用它们补出高 16 位。
            boolean verify = run.terrain.allowsVanillaCheck() && !biomes.isEmpty() && usesVanillaBiomes(worldType) && !candidates.isEmpty()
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
                if (!latest.compatibleWith(run.terrain)) {
                    status = Status.FAILED;
                    statusDetail = terrainConflictMessage();
                    return;
                }
                if (result.seed() != null) {
                    VeinEvidence evidence = checkVeins(result.seed(), pool);
                    if (evidence.contradictsSeed()) {
                        status = Status.FAILED;
                        statusDetail = RtsI18n.zhEn("候选种子与已探明矿脉不符，未应用。", "Candidate disagrees with surveyed veins. Not applied.");
                        return;
                    }
                    if (result.kind() == SeedResolution.Kind.ORE_ONLY && !evidence.supportsSeed()) {
                        status = Status.AMBIGUOUS;
                        statusDetail = RtsI18n.zhEn("仅得到低位候选，请再探明几处矿脉后重试。",
                                "Found a low-bit candidate. Survey more veins and retry.");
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

    private static String terrainConflictMessage() {
        return RtsI18n.zhEn("地形信息不一致，已停止反推。请核对主世界并重新扫描。",
                "Terrain mismatch. Check the Overworld and rescan.");
    }

    public VeinEvidence checkVeins(long seed, DimensionVeinPool pool) {
        if (pool == null || !pool.respectsHeights || pool.veins.isEmpty()) return VeinEvidence.NONE;
        return VeinEvidence.check(seed, scanner.getGtnhVeins(), pool.veins, pool.totalWeight, pool.oreVeinChance,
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
                statusDetail = RtsI18n.zhEn("仅矿脉可用，高 16 位未确认。", "Ore prediction only. Upper 16 bits unknown. ")
                        + " S48=" + result.seed();
            }
            case AMBIGUOUS -> {
                status = Status.AMBIGUOUS;
                statusDetail = RtsI18n.zhEn("仍有多个候选，请继续探索新的村庄、矿脉或群系。",
                        "Several candidates remain. Explore more structures, veins or biomes.");
            }
            case NO_MATCH -> {
                status = Status.FAILED;
                statusDetail = RtsI18n.zhEn("观测不一致，请检查结构坐标和群系样本。",
                        "No match. Check structure coordinates and biome samples.");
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
