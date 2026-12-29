package com.gtnhrts.production.lines;

/**
 * 面向黑盒产线与被动产线的纯 Java 四级零手动定时器自适应收割策略：
 * <ol>
 *   <li>{@link Tier#CLIENT_SYNCED_DIRECT}：StorageDrawers / JABBA 木桶 / GT 超级箱与量子箱/储罐 ——
 *       直接读取客户端原生同步的精确增量，在产物到达前实现 <b>0 次开箱</b>。</li>
 *   <li>{@link Tier#FINDIT_PROBE}：当安装了 FindIt 且普通箱子满足 {@code baseline == 0}、距离 &le; 16 格时 ——
 *       定期发送静默 {@code FindIt (Y)} 高亮探测，仅在确认高亮命中后才走过去开箱。</li>
 *   <li>{@link Tier#BACKOFF_EMA}：非零基线或距离 &gt; 16 格的普通箱子 ——
 *       在学习到的滑动 EMA 周期时长附近开始探测，并采用带上限的指数退避。</li>
 *   <li>{@link Tier#AE2_ADAPTIVE}：绑定到 {@code AE2} 的输出端口 ——
 *       结合学习到的周期与带上限指数退避，在原地通过无线终端检查库存增量。</li>
 * </ol>
 */
public final class AdaptiveHarvestTracker {
    public enum Tier {
        CLIENT_SYNCED_DIRECT,
        FINDIT_PROBE,
        BACKOFF_EMA,
        AE2_ADAPTIVE
    }

    public static final double FINDIT_MAX_DIST_SQ = 16.0D * 16.0D;
    public static final int FINDIT_PROBE_INTERVAL_TICKS = 40; // 2s
    public static final int MIN_BACKOFF_TICKS = 50;           // 2.5s
    public static final int MAX_BACKOFF_TICKS = 400;          // 20s

    private final Tier tier;
    private final double learnedCycleTicks;
    private int consecutiveEmptyProbes;
    private int ticksUntilNextProbe;
    private int totalElapsedTicks;
    private long observedTick = Long.MIN_VALUE;
    private boolean probeDue;

    public AdaptiveHarvestTracker(Tier tier, double learnedCycleTicks) {
        this.tier = tier;
        this.learnedCycleTicks = Math.max(20.0D, learnedCycleTicks);
        this.ticksUntilNextProbe = computeInitialDelayTicks(tier, this.learnedCycleTicks);
    }

    /** 根据实时输出端口能力选择最优的零手动定时器收割层级。 */
    public static Tier selectTier(boolean isAe2Output, boolean isClientSyncedStorage,
                                  int baselineTargetCount, double distSqToOutput, boolean findItAvailable) {
        if (isAe2Output) {
            return Tier.AE2_ADAPTIVE;
        }
        if (isClientSyncedStorage) {
            return Tier.CLIENT_SYNCED_DIRECT;
        }
        if (baselineTargetCount <= 0 && distSqToOutput <= FINDIT_MAX_DIST_SQ && findItAvailable) {
            return Tier.FINDIT_PROBE;
        }
        return Tier.BACKOFF_EMA;
    }

    public static int computeInitialDelayTicks(Tier tier, double learnedCycleTicks) {
        switch (tier) {
            case CLIENT_SYNCED_DIRECT:
                return 5; // 每 0.25 秒轮询一次客户端同步的 TileEntity 内存（零发包、零开箱！）
            case FINDIT_PROBE:
                return 25; // 1.25 秒后发出首次静默 FindIt 探测脉冲
            case AE2_ADAPTIVE:
                return clampInt((int) Math.round(learnedCycleTicks * 0.75D), 60, MAX_BACKOFF_TICKS);
            case BACKOFF_EMA:
            default:
                return clampInt((int) Math.round(learnedCycleTicks * 0.70D), MIN_BACKOFF_TICKS, MAX_BACKOFF_TICKS);
        }
    }

    public Tier getTier() {
        return tier;
    }

    public int getTotalElapsedTicks() {
        return totalElapsedTicks;
    }

    public int getConsecutiveEmptyProbes() {
        return consecutiveEmptyProbes;
    }

    public int getTicksUntilNextProbe() {
        return ticksUntilNextProbe;
    }

    /** Idle observation and dispatch may ask about the same production tick. Advance only once. */
    public boolean tickAndShouldProbe(long jobTick) {
        if (observedTick != jobTick) {
            observedTick = jobTick;
            probeDue = tickAndShouldProbe();
        }
        return probeDue && ticksUntilNextProbe == 0;
    }

    /** 推进 1 个客户端 tick；在应当触发探测/检查的那个精确 tick 返回 {@code true}。 */
    public boolean tickAndShouldProbe() {
        totalElapsedTicks++;
        if (ticksUntilNextProbe > 0) {
            ticksUntilNextProbe--;
            return false;
        }
        return true;
    }

    /** 在一次空探测后调度下一次探测间隔（带上限的指数退避）。 */
    public void recordEmptyProbe() {
        consecutiveEmptyProbes++;
        switch (tier) {
            case CLIENT_SYNCED_DIRECT:
                ticksUntilNextProbe = 5;
                break;
            case FINDIT_PROBE:
                ticksUntilNextProbe = FINDIT_PROBE_INTERVAL_TICKS;
                break;
            case AE2_ADAPTIVE: {
                double base = Math.max(80.0D, learnedCycleTicks * 0.45D);
                int next = (int) Math.round(base * Math.pow(1.55D, Math.min(5, consecutiveEmptyProbes - 1)));
                ticksUntilNextProbe = clampInt(next, 60, MAX_BACKOFF_TICKS);
                break;
            }
            case BACKOFF_EMA:
            default: {
                double base = Math.max(60.0D, learnedCycleTicks * 0.40D);
                int next = (int) Math.round(base * Math.pow(1.60D, Math.min(5, consecutiveEmptyProbes - 1)));
                ticksUntilNextProbe = clampInt(next, MIN_BACKOFF_TICKS, MAX_BACKOFF_TICKS);
                break;
            }
        }
    }

    /** 在收集到部分产物后立即重置退避间隔，以便迅速收割后续剩余批次。 */
    public void recordPartialProgress() {
        consecutiveEmptyProbes = 0;
        ticksUntilNextProbe = (tier == Tier.CLIENT_SYNCED_DIRECT) ? 5
                : (tier == Tier.FINDIT_PROBE ? FINDIT_PROBE_INTERVAL_TICKS : MIN_BACKOFF_TICKS);
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
