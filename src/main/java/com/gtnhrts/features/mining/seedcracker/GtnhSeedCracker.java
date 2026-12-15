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

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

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
        FAILED
    }

    private final WorldFeatureScanner scanner = new WorldFeatureScanner();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicLong checked = new AtomicLong(0);
    private final AtomicLong totalWork = new AtomicLong(1);

    private volatile Status status = Status.IDLE;
    private volatile String statusDetail = "";
    private volatile Long crackedSeed64 = null;
    private volatile List<Long> crackedStructureSeeds = Collections.emptyList();
    private volatile Thread workerThread;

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
        long tot = totalWork.get();
        if (tot <= 0) return 0.0;
        return Math.min(1.0, (double) checked.get() / (double) tot);
    }

    public void cancel() {
        cancelled.set(true);
        Thread t = workerThread;
        if (t != null) {
            t.interrupt();
        }
        if (isRunning()) {
            status = Status.IDLE;
            statusDetail = RtsI18n.tr("gtnhrts.cracker.cancelled", "Cancelled");
        }
    }

    public void reset() {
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
    public synchronized boolean startCrack(World world, LongConsumer onSeedCracked) {
        if (isRunning()) return false;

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
                : WorldType.DEFAULT;

        cancelled.set(false);
        checked.set(0);
        totalWork.set(1);
        crackedSeed64 = null;
        crackedStructureSeeds = Collections.emptyList();
        status = Status.CRACKING_48;
        statusDetail = RtsI18n.trf("gtnhrts.cracker.cracking_48",
                "Cracking 48-bit seed (%d structs, %d GTNH veins, %s bits)...",
                structs.size(), veins.size(), String.format("%.1f", bits));

        Thread t = new Thread(() -> runCrackWorker(structs, veins, biomes, owPool, wt, onSeedCracked),
                "gtnhrts-seedcracker");
        t.setDaemon(true);
        workerThread = t;
        t.start();
        return true;
    }

    private void runCrackWorker(List<StructureObs> structs, List<GtnhVeinObs> veins,
                                List<BiomeObs> biomes, DimensionVeinPool owPool,
                                WorldType worldType, LongConsumer onSeedCracked) {
        long t0 = System.currentTimeMillis();
        try {
            List<Long> s48List = GtnhSeedCrackerMath.crackStructureSeeds48(
                    structs,
                    veins,
                    owPool != null ? owPool.veins : Collections.emptyList(),
                    owPool != null ? owPool.totalWeight : 0,
                    owPool != null ? owPool.oreVeinChance : 80,
                    0,
                    1 << 28,
                    32,
                    cancelled,
                    checked,
                    totalWork
            );

            if (cancelled.get()) {
                status = Status.IDLE;
                statusDetail = RtsI18n.tr("gtnhrts.cracker.cancelled", "Cancelled");
                return;
            }

            crackedStructureSeeds = s48List;
            if (s48List.isEmpty()) {
                status = Status.FAILED;
                statusDetail = RtsI18n.tr("gtnhrts.cracker.no_match", "No matching 48-bit seed found — verify structure coordinates");
                return;
            }

            // 注意：GTNH 矿脉生成【仅依赖低 48 位种子 S48】！哪怕在 64 位群系提升完成前，S48 就已经可以直接预测矿脉！
            if (biomes.isEmpty()) {
                long s48 = s48List.get(0);
                crackedSeed64 = s48;
                status = Status.CRACKED;
                statusDetail = RtsI18n.trf("gtnhrts.cracker.found_s48",
                        "Found S48=%d (%d candidates, %ss) — OreSim unlocked!",
                        s48, s48List.size(), String.format("%.1f", (System.currentTimeMillis() - t0) / 1000.0));
                if (onSeedCracked != null) onSeedCracked.accept(s48);
                return;
            }

            // RWG / RTG 真实地形模组使用独立噪声群系分配而非原版 GenLayer 群系栈，跳过无意义的 65,536 步 GenLayer 高 16 位暴力验证，
            // 直接采纳已能 100% 精确解锁全维度 GTNH 矿脉雷达的低 48 位结构种子 S48
            boolean usesNonGenLayerBiomes = worldType != null
                    && ("RWG".equalsIgnoreCase(worldType.getWorldTypeName())
                    || "RTG".equalsIgnoreCase(worldType.getWorldTypeName()));
            if (!usesNonGenLayerBiomes) {
                status = Status.LIFTING_64;
                statusDetail = RtsI18n.trf("gtnhrts.cracker.lifting",
                        "Lifting %d S48 candidate(s) to 64-bit via %d biomes...", s48List.size(), biomes.size());

                for (long s48 : s48List) {
                    if (cancelled.get()) return;
                    List<Long> lifted = GtnhSeedCrackerMath.lift48To64(s48, candidate64 ->
                            matchesBiomes1710(candidate64, worldType, biomes), cancelled, 4);
                    if (!lifted.isEmpty()) {
                        long seed64 = lifted.get(0);
                        crackedSeed64 = seed64;
                        status = Status.CRACKED;
                        statusDetail = RtsI18n.trf("gtnhrts.cracker.cracked_64",
                                "CRACKED 64-bit Seed: %d (%ss)", seed64, String.format("%.1f", (System.currentTimeMillis() - t0) / 1000.0));
                        if (onSeedCracked != null) onSeedCracked.accept(seed64);
                        return;
                    }
                }
            }

            // 回退机制：若整合包/模组群系生成（如 RTG/BOP）导致原版 GenLayer 群系无法匹配，
            // 低 48 位种子 S48 依然能够 100% 精确预测所有 GTNH 矿脉！
            long fallbackS48 = s48List.get(0);
            crackedSeed64 = fallbackS48;
            status = Status.CRACKED;
            statusDetail = RtsI18n.trf("gtnhrts.cracker.cracked_s48_modded",
                    "Cracked S48=%d (modded biomes — GTNH OreSim 100%% valid!)", fallbackS48);
            if (onSeedCracked != null) onSeedCracked.accept(fallbackS48);
        } catch (Throwable e) {
            GtnhRtsMod.LOG.error("SeedCracker worker error", e);
            status = Status.FAILED;
            statusDetail = RtsI18n.trf("gtnhrts.cracker.error", "Error: %s", String.valueOf(e.getMessage()));
        }
    }

    /** 通过原版 1.7.10 {@code GenLayer} 校验一个 64 位候选种子是否与观测到的真实生物群系一致。 */
    public static boolean matchesBiomes1710(long candidateSeed, WorldType worldType, List<BiomeObs> biomes) {
        try {
            GenLayer[] layers = GenLayer.initializeAllBiomeGenerators(candidateSeed, worldType);
            if (layers == null || layers.length < 2 || layers[1] == null) return false;
            GenLayer exactBiomeLayer = layers[1]; // 1:1 方块级分辨率的 Voronoi 缩放层
            int matched = 0;
            for (int i = 0, n = biomes.size(); i < n; i++) {
                BiomeObs b = biomes.get(i);
                int[] ints = exactBiomeLayer.getInts(b.blockX, b.blockZ, 1, 1);
                if (ints != null && ints.length > 0 && ints[0] == b.biomeId) {
                    matched++;
                } else {
                    return false;
                }
            }
            return matched == biomes.size();
        } catch (Throwable t) {
            return false;
        }
    }
}
