package com.gtnhrts.lines;

/**
 * Pure-Java 4-Tier Zero-Manual-Timer Adaptive Harvest Policy for Black-Box &amp; Passive Production Lines:
 * <ol>
 *   <li>{@link Tier#CLIENT_SYNCED_DIRECT}: Storage Drawers / JABBA Barrels / GT Super &amp; Quantum Chests/Tanks —
 *       native client-synced exact delta with <b>0 chest opens</b> until output arrives.</li>
 *   <li>{@link Tier#FINDIT_PROBE}: Normal chest with {@code baseline == 0} and distance &le; 16 blocks when FindIt is installed —
 *       periodic silent {@code FindIt (Y)} highlight probe, opening the chest only upon positive highlight hit.</li>
 *   <li>{@link Tier#BACKOFF_EMA}: Normal chest with non-zero baseline or distance &gt; 16 blocks —
 *       starts probing near the learned sliding-EMA cycle duration with capped exponential backoff.</li>
 *   <li>{@link Tier#AE2_ADAPTIVE}: Output bound to {@code AE2} — in-place Wireless Terminal delta check
 *       using learned cycle / capped exponential backoff.</li>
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

    public AdaptiveHarvestTracker(Tier tier, double learnedCycleTicks) {
        this.tier = tier;
        this.learnedCycleTicks = Math.max(20.0D, learnedCycleTicks);
        this.ticksUntilNextProbe = computeInitialDelayTicks(tier, this.learnedCycleTicks);
    }

    /** Selects the optimal zero-manual-timer harvest tier from live port capabilities. */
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
                return 5; // Poll client-synced TE memory every 0.25s (zero packets, zero opens!)
            case FINDIT_PROBE:
                return 25; // First silent FindIt pulse after 1.25s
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

    /** Advances 1 client tick; returns {@code true} on the exact tick a probe/check should fire. */
    public boolean tickAndShouldProbe() {
        totalElapsedTicks++;
        if (ticksUntilNextProbe > 0) {
            ticksUntilNextProbe--;
            return false;
        }
        return true;
    }

    /** Schedules the next probe interval after an empty probe (capped exponential backoff). */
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

    /** Resets backoff immediately after collecting partial output so remaining batches harvest snappily. */
    public void recordPartialProgress() {
        consecutiveEmptyProbes = 0;
        ticksUntilNextProbe = (tier == Tier.CLIENT_SYNCED_DIRECT) ? 5
                : (tier == Tier.FINDIT_PROBE ? FINDIT_PROBE_INTERVAL_TICKS : MIN_BACKOFF_TICKS);
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
