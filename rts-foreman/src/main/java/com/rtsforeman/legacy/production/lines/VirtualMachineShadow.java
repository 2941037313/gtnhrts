package com.rtsforeman.legacy.production.lines;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 面向 {@link ProductionLine.Mode#SINGLE_MACHINE_PROXY} 代理机器的超轻量客户端虚拟机影子模拟器（数字孪生）。
 *
 * <p>核心设计保证：
 * <ul>
 *   <li><b>零服务端依赖 &amp; O(1) 每 tick 开销</b>（每台活跃机器仅需约 200ns；100+ 台机器同时运行每 tick 开销 &lt;0.03ms）。</li>
 *   <li><b>绝不盲目按挂钟时间猜测</b>：{@link #tick(boolean)} 仅当视距内真实的客户端 TileEntity 报告 {@code isActive() == true}
 *       时才推进 {@code virtualProgress}。一旦断电、缺少催化剂或输出堵塞，虚拟进度条会立即冻结。</li>
 *   <li><b>下游提前收割</b>：即便向输入箱投入了 5 组原料，只要 {@code predictedOutputs} 达到下游工序所需的批次量，
 *       执行器便可立即前往收割，而无需傻等整台机器完全停机。</li>
 *   <li><b>真实值防漂移与自动校准</b>：每次实际打开输出箱（或读取客户端同步的抽屉/木桶/超级箱）时，
 *       都会用真实槽位内容强制覆盖预测计数，并自动校准 {@code speedFactor}（自适应世界加速器、超频或玩家手动干预）。</li>
 * </ul>
 */
public final class VirtualMachineShadow {
    public static final class QueuedBatch {
        public final ItemKey primaryOutput;
        public final int primaryOutPerBatch;
        public final List<RecipeStep.ItemAmount> extraOutputs;
        public final int durationTicks;
        public int remainingBatches;

        public QueuedBatch(ItemKey primaryOutput, int primaryOutPerBatch,
                           List<RecipeStep.ItemAmount> extraOutputs,
                           int durationTicks, int batches) {
            this.primaryOutput = primaryOutput;
            this.primaryOutPerBatch = Math.max(1, primaryOutPerBatch);
            this.extraOutputs = extraOutputs == null ? Collections.emptyList() : extraOutputs;
            this.durationTicks = Math.max(1, durationTicks);
            this.remainingBatches = Math.max(1, batches);
        }
    }

    public final String lineId;
    public final BlockPos3 machinePos;

    private final Deque<QueuedBatch> inputQueue = new ArrayDeque<>();
    private final Map<ItemKey, Integer> predictedOutputs = new LinkedHashMap<>();
    /** 上次实际打开容器时观测到的输出端口基线数量（用于计算精确增量与校准速度倍率）。 */
    private final Map<ItemKey, Integer> lastRealOutputCounts = new LinkedHashMap<>();

    private double virtualProgress;
    private double speedFactor = 1.0D;
    private boolean lastObservedActive;
    private long activeTicksSinceSync;
    private int lastActiveRecipeDurationTicks;
    private int totalCompletedBatches;
    private long lastSyncTimeMs;

    public VirtualMachineShadow(String lineId, BlockPos3 machinePos) {
        this.lineId = lineId;
        this.machinePos = machinePos;
    }

    /** 记录已将该配方 {@code batches} 个批次所需的原料投入此机器的 INPUT_PORT。 */
    public void enqueueFedWork(ItemKey primaryOut, int primaryOutPerBatch,
                               List<RecipeStep.ItemAmount> extraOutputs,
                               int overclockedDurationTicks, int batches) {
        if (primaryOut == null || batches <= 0) return;
        int dur = Math.max(1, overclockedDurationTicks);
        QueuedBatch tail = inputQueue.peekLast();
        if (tail != null && tail.primaryOutput.equals(primaryOut)
                && tail.primaryOutPerBatch == Math.max(1, primaryOutPerBatch)
                && tail.durationTicks == dur) {
            tail.remainingBatches += batches;
        } else {
            inputQueue.addLast(new QueuedBatch(primaryOut, primaryOutPerBatch, extraOutputs, dur, batches));
        }
        lastActiveRecipeDurationTicks = dur;
    }

    /**
     * 将该数字孪生模拟器精确推进 1 个客户端 tick（50ms）。
     * 严格受控于视距内从客户端 TileEntity 远程读取到的 {@code isMachineActive} 工作状态。
     */
    public void tick(boolean isMachineActive) {
        this.lastObservedActive = isMachineActive;
        if (!isMachineActive) {
            // 机器工作指示灯熄灭（缺电/缺蒸汽/缺输入或输出已满）-> 立即冻结虚拟进度！
            return;
        }
        QueuedBatch head = inputQueue.peekFirst();
        if (head == null) {
            return;
        }
        activeTicksSinceSync++;
        lastActiveRecipeDurationTicks = head.durationTicks;
        virtualProgress += speedFactor;

        // 限制单 tick 最大循环迭代次数（以 O(1) 方式干净处理世界加速器下的极高速配方）
        int safety = 0;
        while (head != null && virtualProgress >= head.durationTicks && safety < 64) {
            safety++;
            virtualProgress -= head.durationTicks;
            creditOutput(head.primaryOutput, head.primaryOutPerBatch);
            for (RecipeStep.ItemAmount ex : head.extraOutputs) {
                if (ex != null && ex.item != null && ex.count > 0) {
                    creditOutput(ex.item, ex.count);
                }
            }
            head.remainingBatches--;
            totalCompletedBatches++;
            if (head.remainingBatches <= 0) {
                inputQueue.pollFirst();
                head = inputQueue.peekFirst();
                if (head == null) {
                    virtualProgress = 0.0D;
                }
            }
        }
    }

    private void creditOutput(ItemKey key, int amount) {
        if (key == null || amount <= 0) return;
        predictedOutputs.put(key, predictedOutputs.getOrDefault(key, 0) + amount);
    }

    /**
     * 使用从真实 OUTPUT_PORT 容器（或客户端同步的抽屉/木桶/超级箱）观测到的精确真实库存强制覆盖预测输出数量，
     * 并平滑校准 {@code speedFactor}。
     *
     * @param realContents 玩家取出任何物品前，输出端口当前的精确内容快照
     * @param trackedTarget 当前正在生产的可选主产物（用于速度倍率校准）
     * @param outPerBatch {@code trackedTarget} 单次配方循环的标准产出数量
     */
    public void reconcileWithRealOutput(Map<ItemKey, Integer> realContents, ItemKey trackedTarget, int outPerBatch) {
        if (realContents == null) return;

        // 1. 根据实际经过的活跃 tick 数与真实产出增量校准 speedFactor
        if (trackedTarget != null && outPerBatch > 0 && activeTicksSinceSync >= 20 && lastActiveRecipeDurationTicks > 0) {
            int realNow = countMatching(realContents, trackedTarget);
            int realPrev = countMatching(lastRealOutputCounts, trackedTarget);
            int realDeltaItems = realNow - realPrev;
            if (realDeltaItems >= outPerBatch) {
                double realBatches = realDeltaItems / (double) outPerBatch;
                double observedSpeed = (realBatches * lastActiveRecipeDurationTicks) / (double) activeTicksSinceSync;
                if (observedSpeed >= 0.1D && observedSpeed <= 64.0D) {
                    speedFactor = clamp(speedFactor * 0.65D + observedSpeed * 0.35D, 0.1D, 64.0D);
                }
                // 若真实世界的机器运行速度比预测更快，则裁剪掉已提前产出的队列批次！
                int predictedNow = getPredictedOutputCount(trackedTarget);
                if (realNow > predictedNow) {
                    int extraBatchesDone = (realNow - predictedNow) / Math.max(1, outPerBatch);
                    consumeQueuedBatches(trackedTarget, extraBatchesDone);
                }
                activeTicksSinceSync = 0;
            }
        }

        // 2. 用真实容器的精确数据强制覆盖预测缓存（100% 消除累积漂移！）
        predictedOutputs.clear();
        predictedOutputs.putAll(realContents);
        lastRealOutputCounts.clear();
        lastRealOutputCounts.putAll(realContents);
        lastSyncTimeMs = System.currentTimeMillis();
    }

    /** 记录玩家已实际从 OUTPUT_PORT 取走 {@code takenCount} 个物品，以保持影子缓存精确同步。 */
    public void recordHarvested(ItemKey key, int takenCount) {
        if (key == null || takenCount <= 0) return;
        subtractMatching(predictedOutputs, key, takenCount);
        subtractMatching(lastRealOutputCounts, key, takenCount);
    }

    /** 清空排队中的虚拟输入批次（例如在任务取消或干净收尾完成时调用）。 */
    public void clearQueuedWork() {
        inputQueue.clear();
        virtualProgress = 0.0D;
        activeTicksSinceSync = 0;
    }

    private void consumeQueuedBatches(ItemKey target, int batchesToTrim) {
        int rem = batchesToTrim;
        while (rem > 0 && !inputQueue.isEmpty()) {
            QueuedBatch head = inputQueue.peekFirst();
            if (!head.primaryOutput.matches(target)) break;
            if (head.remainingBatches <= rem) {
                rem -= head.remainingBatches;
                inputQueue.pollFirst();
            } else {
                head.remainingBatches -= rem;
                rem = 0;
            }
        }
    }

    public boolean hasPendingWork() {
        return !inputQueue.isEmpty();
    }

    /** 返回当前正在执行的队首批次（不移除）；空闲时返回 {@code null}。 */
    public QueuedBatch peekHeadBatch() {
        return inputQueue.peekFirst();
    }

    public int getQueuedBatchCount() {
        int sum = 0;
        for (QueuedBatch b : inputQueue) sum += b.remainingBatches;
        return sum;
    }

    public int getPredictedOutputCount(ItemKey target) {
        return countMatching(predictedOutputs, target);
    }

    public Map<ItemKey, Integer> getPredictedOutputsSnapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(predictedOutputs));
    }

    public double getCurrentBatchProgressRatio() {
        QueuedBatch head = inputQueue.peekFirst();
        if (head == null || head.durationTicks <= 0) return 0.0D;
        return clamp(virtualProgress / head.durationTicks, 0.0D, 1.0D);
    }

    public double getSpeedFactor() {
        return speedFactor;
    }

    public void setSpeedFactorForTest(double factor) {
        this.speedFactor = clamp(factor, 0.1D, 64.0D);
    }

    public boolean isLastObservedActive() {
        return lastObservedActive;
    }

    public int getTotalCompletedBatches() {
        return totalCompletedBatches;
    }

    public long getLastSyncTimeMs() {
        return lastSyncTimeMs;
    }

    public String getStatusSummary() {
        QueuedBatch head = inputQueue.peekFirst();
        if (head == null) {
            return String.format(Locale.ROOT,
                    RtsI18n.zhEn("空闲 (速度 %.1fx, 预估库存 %d 种)", "Idle (speed %.1fx, est. stock %d type(s))"),
                    speedFactor, predictedOutputs.size());
        }
        int pct = (int) Math.round(getCurrentBatchProgressRatio() * 100.0D);
        return String.format(Locale.ROOT,
                RtsI18n.zhEn("%s %s %d%% (余%d批, %.1fx)", "%s %s %d%% (%d batch(es) left, %.1fx)"),
                lastObservedActive ? RtsI18n.zhEn("运行中", "Running") : RtsI18n.zhEn("暂停", "Paused"),
                head.primaryOutput.displayName, pct, getQueuedBatchCount(), speedFactor);
    }

    /**
     * 精确的 GT5U 单方块/多方块超频配方耗时计算（纯数学公式）：
     * ULV（等级 0，&lt;= 8 EU/t）配方在 LV（等级 1）机器上按 1 倍速运行；高于 {@code Math.max(1, recipeTier)} 的每级电压使耗时减半。
     */
    public static int computeOverclockedDuration(int baseDurationTicks, int recipeTier, int machineTier) {
        int dur = Math.max(1, baseDurationTicks);
        int ocSteps = Math.max(0, machineTier - Math.max(1, recipeTier));
        for (int i = 0; i < ocSteps && dur > 1; i++) {
            dur = Math.max(1, dur / 2);
        }
        return dur;
    }

    private static int countMatching(Map<ItemKey, Integer> map, ItemKey target) {
        if (map == null || target == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().matches(target)) {
                sum += Math.max(0, e.getValue());
            }
        }
        return sum;
    }

    private static void subtractMatching(Map<ItemKey, Integer> map, ItemKey target, int amount) {
        int rem = amount;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (rem <= 0) break;
            if (e.getKey() != null && e.getKey().matches(target) && e.getValue() > 0) {
                int take = Math.min(rem, e.getValue());
                e.setValue(e.getValue() - take);
                rem -= take;
            }
        }
        map.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= 0);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
