package com.gtnhrts.production.scheduling;

import com.gtnhrts.production.scheduling.policy.FurnaceSuspendPolicy;

import java.util.Set;

/**
 * 确定性机器加工节拍与 64 格输出槽满溢预掏空（Pre-empty）时间模型（纯 Java 零副作用）。
 *
 * <p>解决两类真实录像暴露的效率损耗：
 * <ol>
 *   <li>扩展确定性蒸汽加工集至全系列固体蒸汽单方块/多方块（研磨机、压缩机、<b>锻造锤</b>、合金炉、提取机、蒸汽熔炉），
 *       消除锻造锤每 15 秒盲目重开 GUI 轮询；</li>
 *   <li>当单方块已投原料对应的待收产出超过单槽 64 上限（{@code willSaturateOutputSlot == true}）时，
 *       提前 {@link #PRE_EMPTY_LEAD_TICKS}（12 tick = 0.6s）触发预掏空访问，避免机器因输出槽塞满 64 个而中途停机熄火；
 *       末波（{@code <= 64} 个）则依赖控制器停机信号（5 tick 即收）并以 {@code waveEnd + 60} 作为丢包兜底死线。</li>
 * </ol>
 */
public final class MachineTimingModel {
    /** 输出槽即将满 64 堵死前的预掏空提前量（12 tick = 0.6 秒）。 */
    public static final int PRE_EMPTY_LEAD_TICKS = 12;
    /** 单方块机器单输出槽堆叠上限。 */
    public static final int SINGLEBLOCK_OUTPUT_SLOT_CAP = 64;

    private static final Set<String> DETERMINISTIC_STEAM_RECIPE_MAPS = Set.of(
            "gt.recipe.macerator",
            "gt.recipe.compressor",
            "gt.recipe.hammer",
            "gt.recipe.alloy_smelter",
            "gt.recipe.extractor",
            "gt.recipe.furnace"
    );

    private MachineTimingModel() {}

    public record WaveSchedule(
            int waveBatches,
            boolean willSaturateOutputSlot,
            long waveEndTick,
            long activeDeadlineTick
    ) {}

    public static boolean isDeterministicSteamMachine(String machineId,
                                                      boolean producesFluid,
                                                      boolean hasExternalBoundLine,
                                                      boolean bronzeSteam,
                                                      boolean highPressureSteam,
                                                      boolean steamMultiblock) {
        if (hasExternalBoundLine || producesFluid || machineId == null) return false;
        if (!bronzeSteam && !highPressureSteam && !steamMultiblock) return false;
        return DETERMINISTIC_STEAM_RECIPE_MAPS.contains(machineId);
    }

    public static WaveSchedule computeSteamWaveSchedule(long visitTick,
                                                        int fullyFedBatches,
                                                        int collectedOutput,
                                                        int primaryOutputCount,
                                                        boolean singleblockOutputCap64,
                                                        int controllerCount,
                                                        int singleBatchDurationTicks) {
        int perBatch = Math.max(1, primaryOutputCount);
        int remainingFedBatches = Math.max(0, fullyFedBatches - Math.max(0, collectedOutput) / perBatch);
        int maxSlotBatches = Math.max(1, SINGLEBLOCK_OUTPUT_SLOT_CAP / perBatch);
        boolean saturates = singleblockOutputCap64 && remainingFedBatches > maxSlotBatches;
        int waveBatches = saturates ? maxSlotBatches : remainingFedBatches;
        int controllers = Math.max(1, controllerCount);
        long rounds = (Math.max(0L, waveBatches) + controllers - 1L) / controllers;
        long waveEnd = visitTick + rounds * Math.max(1L, singleBatchDurationTicks);
        long deadline = saturates
                ? Math.max(visitTick + 20L, waveEnd - PRE_EMPTY_LEAD_TICKS)
                : waveEnd + FurnaceSuspendPolicy.MAX_OVERTIME_VERIFY_TICKS;
        return new WaveSchedule(waveBatches, saturates, waveEnd, deadline);
    }
}
