package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.features.mining.GtnhOreSimulator.DimensionVeinPool;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCrackerMath.VeinCheck;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.BiomeObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import net.minecraft.world.World;
import net.minecraft.world.WorldType;
import net.minecraft.world.gen.layer.GenLayer;
import net.minecraft.world.gen.layer.IntCache;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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
        final AtomicReference<Long> rejectedExample = new AtomicReference<>();
        volatile Map<GtnhVeinObs, GtnhSeedCrackerMath.Finding> checks = Map.of();
        final LateMatches late = new LateMatches();
        boolean retried;
        volatile Long pending;
        List<StructureObs> automatic;
        NaturalSurvey.Prepared natural;
        volatile int matchingSprings = -1;
        boolean useOres;
        boolean structureFallback;
    }

    private volatile Search current = new Search();

    private volatile Status status = Status.IDLE;
    private volatile String statusDetail = "";
    private volatile Long crackedSeed64 = null;
    private volatile List<Long> crackedStructureSeeds = Collections.emptyList();

    // 忽略一条结构或未通过群系核验时，只有足够多的矿点吻合才能交给用户复核。
    public static final int REVIEW_VEINS = 12;

    // 只记住“无、唯一、多个”三种情况，不能从多个弱匹配里按分数选一个。
    static final class LateMatches {
        private Long first;
        private boolean multiple;

        synchronized void add(long seed) {
            if (first == null) first = seed;
            else if (first != seed) multiple = true;
        }

        synchronized Long unique() { return multiple ? null : first; }
        synchronized boolean any() { return first != null; }
    }

    public Long pendingOreSeed() {
        Search run = current;
        return status == Status.ORE_ONLY ? run.pending : null;
    }

    /** 按启动时的样本报告，途中经过新油池不会改变这次核验的分母。 */
    public String oilResult() {
        Search run = current;
        int hits = run.matchingSprings;
        return hits < 0 ? "" : RtsI18n.zhEnf("油池吻合 %d/%d", "Oil matches %d/%d", hits, run.natural.oil().size());
    }

    public List<GtnhVeinObs> usableVeins(DimensionVeinPool pool) {
        if (pool == null || pool.totalWeight <= 0) return List.of();
        int dimension = scanner.dimensionId();
        return scanner.getGtnhVeins().stream()
                .filter(v -> VeinEvidence.usable(v, dimension, pool.respectsHeights, pool.byName.get(v.veinInternalName)))
                .map(v -> VeinEvidence.forPool(v, pool.respectsHeights)).toList();
    }

    public VeinCheck lastVeinCheck(GtnhVeinObs sample) {
        if (status != Status.FAILED || sample == null) return null;
        var finding = current.checks.get(sample);
        return finding != null && finding.describes(sample) ? finding.reason() : null;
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
            case NEED_ANCHOR -> RtsI18n.zhEn("靠近村庄水井、雪屋或柳条人，再扫描。", "Scan near a village well, igloo or wicker man.");
            case NEED_MORE -> RtsI18n.zhEn("换个地点扫描另一座村庄、神殿或 AE2 陨石。", "Scan a different village, temple or AE2 meteorite.");
            case READY -> RtsI18n.zhEn("结构样本已足够，可以开始反推。", "Enough structures to start recovery.");
            case TERRAIN_CONFLICT -> terrainConflictMessage();
        };
    }

    public record StartCheck(boolean ready, String guidance) {}

    /** 和执行时的核验条件保持一致，避免非原版地形只有结构样本却一直显示“可启动”。 */
    public StartCheck checkStart(World world, List<StructureObs> structures, int biomeCount,
                                 DimensionVeinPool pool, int usable) {
        if (world == null || world.provider == null) {
            return new StartCheck(false, RtsI18n.zhEn("请先进入世界。", "Enter a world first."));
        }
        var terrain = scanner.getTerrain();
        var state = GtnhSeedCrackerMath.readiness(structures, terrain.conflict());
        if (terrain.conflict()) return new StartCheck(false, terrainConflictMessage());
        boolean structuresReady = state == GtnhSeedCrackerMath.Readiness.READY;
        var survey = scanner.naturalSamples();
        boolean ores = scanner.supportsSmallOres() && survey.ores().ready(survey.oil());
        if (!structuresReady && !ores) {
            if (scanner.supportsSmallOres()) {
                if (survey.ores().hasOrigin()) {
                    int more = survey.ores().oilNeeded() - survey.oil().size();
                    return new StartCheck(false, RtsI18n.zhEnf("补扫周边小矿，或再找 %d 处天然油池。",
                            "Scan nearby ores or find %d more natural oil springs.", more));
                }
                if (survey.oil().size() > 0) return new StartCheck(false, RtsI18n.zhEn(
                        "油池已记录。到 X=16、Z=16 扫小矿，或补充结构。",
                        "Oil recorded. Scan ores at X=16, Z=16 or add structures."));
                return new StartCheck(false, RtsI18n.zhEn("到主世界 X=16、Z=16 附近采集小矿。", "Visit Overworld X=16, Z=16 for small ores."));
            }
            return new StartCheck(false, guidance(state));
        }
        if (scanner.dimensionId() == 0 && survey.stone().ready()) {
            if (survey.oil().size() > 0) return new StartCheck(true, ores
                    ? RtsI18n.zhEn("可用小矿、油池和岩石反推。", "Ready with ores, oil and rocks.")
                    : RtsI18n.zhEn("可用结构、油池和岩石反推。", "Ready with structures, oil and rocks."));
            return new StartCheck(true, ores
                    ? RtsI18n.zhEn("小矿和岩石已足够，可以反推。", "Ready to recover from ores and rocks.")
                    : RtsI18n.zhEn("可用岩石核验结构候选。", "Ready to check structures using rocks."));
        }
        WorldType type = world.getWorldInfo() == null ? null : world.getWorldInfo().getTerrainType();
        boolean vanilla = scanner.dimensionId() == 0 && terrain.allowsVanillaCheck() && usesVanillaBiomes(type);
        var check = verificationCheck(vanilla, biomeCount, pool != null && pool.totalWeight > 0, usable);
        if (!ores) return check;
        if (!check.ready()) return new StartCheck(false, RtsI18n.zhEn("小矿已足够，继续探索以采集岩石。",
                "Enough ores. Explore more chunks for rocks."));
        return vanilla && biomeCount > 0 ? new StartCheck(true, RtsI18n.zhEn("可用小矿和群系反推。",
                "Ready to check small ores and biomes.")) : check;
    }

    static StartCheck verificationCheck(boolean vanilla, int biomeCount, boolean hasPool, int usable) {
        if (vanilla && biomeCount > 0) {
            return new StartCheck(true, RtsI18n.zhEn("结构已足够，可用群系核验。", "Ready for biome verification."));
        }
        int missing = VeinEvidence.requiredMatches(0) - usable;
        if (vanilla && (!hasPool || missing > 0)) {
            return new StartCheck(false, RtsI18n.zhEn("请扫描附近区块，补充群系样本。", "Scan nearby chunks for biome samples."));
        }
        if (!hasPool) return new StartCheck(false, RtsI18n.zhEn("当前维度无法核验矿点，请填入种子。",
                "No vein data for this dimension. Enter a seed."));
        if (missing > 0) return new StartCheck(false, RtsI18n.zhEnf("还需扫描 %d 个不同矿点核验。", "Scan %d more distinct veins.", missing));
        return new StartCheck(true, RtsI18n.zhEn("可核验矿脉，油田仍需完整种子。", "Ready for ores. Oil needs a full seed."));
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
        scanner.saveObservations(true);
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
        scanner.saveObservations(true);
        TerrainProfile terrain = scanner.getTerrain();
        if (world == null || world.provider == null) {
            status = Status.FAILED;
            statusDetail = RtsI18n.zhEn("请先进入世界。", "Enter a world first.");
            return false;
        }

        List<StructureObs> structs = GtnhSeedCrackerMath.validStructures(scanner.getStructures());
        DimensionVeinPool pool = GtnhOreSimulator.getDimensionPool(world, GtnhOreSimulator.getDimensionName(world));
        List<GtnhVeinObs> veins = usableVeins(pool);
        List<BiomeObs> biomes = scanner.getBiomes();
        var start = checkStart(world, structs, biomes.size(), pool, veins.size());
        if (!start.ready()) {
            status = Status.IDLE;
            statusDetail = start.guidance();
            return false;
        }
        WorldType wt = world.getWorldInfo() == null ? null : world.getWorldInfo().getTerrainType();

        Search run = current;
        run.terrain = terrain;
        run.dimension = world.provider.dimensionId;
        run.automatic = structs.stream().filter(obs -> !scanner.manual(obs)).limit(16).toList();
        run.attempts = pool.veins.isEmpty() ? 0 : GtnhOreSimulator.placementAttempts();
        run.natural = scanner.naturalSamples();
        run.useOres = run.dimension == 0 && run.natural.ores().ready(run.natural.oil());
        run.structureFallback = GtnhSeedCrackerMath.isReadyToCrack(structs);
        status = Status.CRACKING_48;
        statusDetail = run.natural.oil().size() > 0
                ? (run.useOres ? RtsI18n.zhEn("正在用小矿和天然油池筛选…", "Checking ores and oil springs…")
                : RtsI18n.zhEn("正在用结构和天然油池筛选…", "Checking structures and oil springs…"))
                : run.useOres ? RtsI18n.zhEn("正在核对原点和周围的小矿…", "Checking small ores near the origin…")
                : RtsI18n.trf("gtnhrts.cracker.cracking_48",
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
        // 放矿较晚的弱匹配只在满足全部结构、矿种和高度证据充足时允许人工复核。
        boolean canReview = pool.respectsHeights && veins.size() >= REVIEW_VEINS;
        LongPredicate verifier = GtnhSeedCrackerMath.verifier(veins, pool.veins, pool.totalWeight,
                pool.oreVeinChance, run.attempts, canReview ? seed -> {
                    // 排除结构的重试不能同时放宽放矿次序要求。
                    if (!run.retried) run.late.add(seed);
                } : null);
        LongPredicate checkCandidate = seed -> {
            if (verifier.test(seed)) return true;
            if (run.rejectedExample.get() == null) run.rejectedExample.compareAndSet(null, seed);
            return false;
        };
        var oil = run.natural.oil();
        var springs = oil.size() == 0 ? null : oil.new Filter();
        LongPredicate verify = springs == null ? checkCandidate : checkCandidate.and(springs);
        List<Long> candidates = GtnhSeedCrackerMath.crackStructureSeeds48(structs, verify,
                0, 1 << 28, SeedResolution.MAX_CANDIDATES + 1, run.cancelled, run.checked, run.total);
        if (springs != null) candidates = springs.result(candidates);
        // 诊断记录不能抢占主分支的正常结构复核流程。
        if (candidates.isEmpty() && structs.size() >= 4 && !run.automatic.isEmpty()) {
            synchronized (this) {
                if (current != run || run.cancelled.get()) return List.of();
                run.retried = true;
                statusDetail = RtsI18n.zhEn("正在排查可能误识别的结构…", "Checking for misidentified structures…");
            }
            candidates = GtnhSeedCrackerMath.retryOneOutlier(structs, run.automatic, verify,
                    run.cancelled, run.checked, run.total);
            if (springs != null) candidates = springs.result(candidates);
        }
        return candidates;
    }

    private void runCrackWorker(Search run, List<StructureObs> structs, List<GtnhVeinObs> veins,
                                List<BiomeObs> biomes, DimensionVeinPool pool, WorldType worldType,
                                Consumer<SeedResolution> onResolved) {
        try {
            var oil = run.natural.oil();
            List<Long> candidates = run.useOres
                    ? run.natural.ores().find(oil, run.cancelled, run.checked, run.total) : List.of();
            if (run.cancelled.get()) return;
            boolean rocks = run.natural.stone().ready();
            boolean vanilla = run.terrain.allowsVanillaCheck() && !biomes.isEmpty() && usesVanillaBiomes(worldType);
            // 油池参与时小矿分支会保留完整的候选集合，交给独立的高位证据判定唯一性。
            boolean canVerifySeveral = oil.size() > 0 && candidates.size() > 1
                    && candidates.size() <= SeedResolution.MAX_CANDIDATES && (rocks || vanilla);
            if (run.useOres && candidates.size() != 1 && !canVerifySeveral) {
                synchronized (this) {
                    if (current != run || run.cancelled.get()) return;
                    if (!run.structureFallback) {
                        status = candidates.isEmpty() ? Status.FAILED : Status.AMBIGUOUS;
                        statusDetail = oil.size() > 0 ? RtsI18n.zhEn("小矿和油池未能确定种子。请核对油池或补扫结构。",
                                "Ores and oil inconclusive. Check springs or add structures.")
                                : RtsI18n.zhEn("小矿分布不符。请在原点重扫，或补充结构。",
                                "Small ores did not agree. Rescan at the origin or survey structures.");
                        return;
                    }
                    statusDetail = RtsI18n.zhEn("小矿未能确定种子，正在检查结构…",
                            "Small ores inconclusive. Checking structures…");
                    run.useOres = false;
                }
            }
            if (!run.useOres) candidates = searchStructures(run, structs, veins, pool);

            // GT 岩体独立于地表生成器，RWG 和 RWG2 不经过原版 GenLayer。
            boolean verify = !run.retried && run.dimension == 0 && (rocks || vanilla) && !candidates.isEmpty()
                    && candidates.size() <= SeedResolution.MAX_CANDIDATES;
            synchronized (this) {
                if (current != run || run.cancelled.get()) return;
                crackedStructureSeeds = List.copyOf(candidates);
                if (verify) {
                    status = Status.LIFTING_64;
                    statusDetail = rocks ? RtsI18n.zhEn("正在用地下岩石核验世界种子…", "Verifying world seed with rocks…")
                            : RtsI18n.trf("gtnhrts.cracker.lifting",
                            "Checking %d candidates against %d biomes...", candidates.size(), biomes.size());
                    run.checked.set(0);
                    run.total.set(65536L * candidates.size());
                }
            }
            LongPredicate worldCheck = verify ? seed -> {
                boolean matches = rocks ? run.natural.stone().test(seed) : matchesBiomes1710(seed, worldType, biomes);
                run.checked.incrementAndGet();
                return matches;
            } : null;
            SeedResolution result = SeedResolution.resolve(candidates, worldCheck, run.cancelled);
            synchronized (this) {
                if (current != run || run.cancelled.get()) return;
                TerrainProfile latest = scanner.getTerrain();
                if (scanner.dimensionId() != run.dimension || !latest.compatibleWith(run.terrain)) {
                    status = Status.FAILED;
                    statusDetail = terrainConflictMessage();
                    return;
                }
                if (candidates.isEmpty() && run.late.any()) {
                    Long low = run.late.unique();
                    if (low == null) {
                        statusDetail = RtsI18n.zhEn("多个候选仅在后续放矿时吻合，请补充结构。",
                                "Multiple candidates rely on late placement. Add a structure.");
                        status = Status.AMBIGUOUS;
                    } else {
                        var evidence = checkVeins(low, pool);
                        if (evidence.supportsSeed() && evidence.checked() >= REVIEW_VEINS) {
                            offerPartial(run, low, evidence, RtsI18n.zhEn("多次重试后吻合，需人工复核",
                                    "Late placement matches. Review before use"));
                        } else reportMismatch(run, low, usableVeins(pool), pool);
                    }
                    return;
                }
                if (candidates.isEmpty() && run.rejectedExample.get() != null) {
                    reportMismatch(run, run.rejectedExample.get(), veins, pool);
                    return;
                }
                if (verify && rocks && result.kind() != SeedResolution.Kind.WORLD) {
                    // 自定义岩体或异服样本不能作为完整种子的凭据。低位另须经独立的大矿脉核验。
                    if (candidates.size() == 1 && checkVeins(candidates.get(0), pool).supportsSeed()) {
                        result = new SeedResolution(SeedResolution.Kind.ORE_ONLY, candidates.get(0));
                    } else {
                        status = result.kind() == SeedResolution.Kind.AMBIGUOUS ? Status.AMBIGUOUS : Status.FAILED;
                        statusDetail = RtsI18n.zhEn("岩石未能核实种子。请补充样本或检查世界生成设置。",
                                "Rock check inconclusive. Gather more samples or check world generation.");
                        return;
                    }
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
                    if (oil.size() > 0) run.matchingSprings = oil.matches(result.seed());
                    VeinEvidence evidence = checkVeins(result.seed(), pool);
                    if (evidence.contradictsSeed()) {
                        reportMismatch(run, result.seed(), usableVeins(pool), pool);
                        return;
                    }
                    if (result.kind() == SeedResolution.Kind.ORE_ONLY && (!evidence.supportsSeed()
                            || (run.retried && evidence.checked() < REVIEW_VEINS))) {
                        status = Status.AMBIGUOUS;
                        statusDetail = RtsI18n.zhEn("候选尚未通过核验，请再扫描附近矿脉。",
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

    // 只在最终失败时对一个被拒绝的例子逐点复查。不能把它当成已解出的种子，也不按吻合数挑选结果。
    private void reportMismatch(Search run, long seed, List<GtnhVeinObs> samples, DimensionVeinPool pool) {
        int matched = 0, early = 0, empty = 0, wrongOre = 0, wrongY = 0;
        var requiredRule = VeinEvidence.allowMixed(samples.size()) ? null
                : VeinEvidence.checkPrepared(seed, samples, pool.veins, pool.totalWeight,
                        pool.oreVeinChance, run.attempts).preferredRule();
        var checks = GtnhSeedCrackerMath.diagnose(seed, samples, pool.veins, pool.totalWeight,
                pool.oreVeinChance, run.attempts, requiredRule);
        for (var finding : checks.values()) {
            switch (finding.reason()) {
                case MATCH -> {
                    matched++;
                    if (finding.early()) early++;
                }
                case NO_VEIN -> empty++;
                case WRONG_ORE -> wrongOre++;
                case WRONG_HEIGHT -> wrongY++;
            }
        }
        run.checks = Map.copyOf(checks);
        statusDetail = RtsI18n.zhEn("矿脉未通过，示例吻合 ", "Vein check failed. Example matches ")
                + matched + "/" + checks.size() + RtsI18n.zhEn("，预测无矿 ", ", empty ") + empty
                + RtsI18n.zhEn("，矿种不符 ", ", wrong type ") + wrongOre
                + RtsI18n.zhEn("，高度不符 ", ", wrong height ") + wrongY
                + RtsI18n.zhEn("。见「已扫矿点」。", ". See Scanned veins.");
        if (matched >= VeinEvidence.requiredMatches(checks.size()) && early * 10 < checks.size() * 4) {
            statusDetail += RtsI18n.zhEn(" 前两次放矿仅吻合 ", " Matches in the first two attempts ")
                    + early + "/" + samples.size() + RtsI18n.zhEn("，请补充矿点。", ". Survey more veins.");
        }
        status = Status.FAILED;
        GtnhRtsMod.LOG.warn("SeedCracker vein check failed: dim={}, chance={}, attempts={}, pool={}, weight={}, "
                + "heights={}, example matches={}/{}, early={}, empty={}, wrongOre={}, wrongY={}, sample={}",
                run.dimension, pool.oreVeinChance, run.attempts, pool.veins.size(), pool.totalWeight,
                pool.respectsHeights, matched, checks.size(), early, empty, wrongOre, wrongY,
                checks.values().stream().filter(e -> e.reason() != VeinCheck.MATCH).limit(12).toList());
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
                statusDetail = RtsI18n.zhEn("世界种子已核验 ", "Verified world seed ") + result.seed();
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
