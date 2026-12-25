package com.gtnhrts.rts.autocore.production.shared;

/**
 * Pure C05 capacity/backoff arithmetic. Parallel machines are reduced to a divisor of the
 * whole batch count; a batch is never split. If no multi-machine divisor fits, one machine
 * feeds serially. Shared energy does not use this serialization path.
 */
public final class SharedCapacity {
    public static final int MAX_CONCURRENT_MACHINES = 32;
    public static final long RETRY_BACKOFF_TICKS = 60L;
    public static final long MACHINE_WAIT_TIMEOUT_TICKS = 2400L;

    public enum Mode { PARALLEL, SINGLE_FEED, SERIAL }

    /** Result of whole-batch admission; batchesPerMachine * machines == totalBatches. */
    public record Admission(Mode mode, int machines, int totalBatches, int batchesPerMachine, int capacity,
            String reasonCode) {
        public Admission {
            if (mode == null || machines < 0 || totalBatches < 0 || batchesPerMachine < 0 || capacity <= 0) {
                throw new IllegalArgumentException("invalid admission");
            }
            if (machines > MAX_CONCURRENT_MACHINES || (long) machines * batchesPerMachine != totalBatches) {
                throw new IllegalArgumentException("admission must conserve whole batches");
            }
            if (reasonCode == null) {
                throw new IllegalArgumentException("reasonCode required");
            }
        }

        public boolean needsSingleFeed() {
            return mode != Mode.PARALLEL;
        }

        public boolean serial() {
            return mode == Mode.SERIAL;
        }
    }

    private SharedCapacity() {
    }

    /**
     * Reduces requested concurrency to min(requested, capacity, 32), then to the largest
     * divisor of totalBatches not exceeding that number. No fractional batch is allocated.
     */
    public static Admission admit(int totalBatches, int requestedMachines, int capacity) {
        if (totalBatches < 0) {
            throw new IllegalArgumentException("totalBatches must be >= 0");
        }
        if (requestedMachines <= 0) {
            throw new IllegalArgumentException("requestedMachines must be > 0");
        }
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be > 0");
        }
        if (totalBatches == 0) {
            return new Admission(Mode.PARALLEL, 0, 0, 0, capacity, "");
        }
        int admitted = Math.min(MAX_CONCURRENT_MACHINES, Math.min(requestedMachines, capacity));
        int chosen = 1;
        for (int machines = admitted; machines >= 1; machines--) {
            if (totalBatches % machines == 0) {
                chosen = machines;
                break;
            }
        }
        Mode mode;
        if (chosen == requestedMachines && chosen <= capacity) {
            mode = Mode.PARALLEL;
        } else if (chosen == 1) {
            mode = Mode.SERIAL;
        } else {
            mode = Mode.SINGLE_FEED;
        }
        return new Admission(mode, chosen, totalBatches, totalBatches / chosen, capacity,
                mode == Mode.PARALLEL ? "" : "RTS-EXEC-006");
    }

    public static boolean needsSingleFeed(int totalBatches, int requestedMachines, int capacity) {
        return admit(totalBatches, requestedMachines, capacity).needsSingleFeed();
    }

    /** Earliest retry tick after a busy/conflict observation (saturating). */
    public static long retryAtTick(long observedTick) {
        if (observedTick < 0) {
            throw new IllegalArgumentException("observedTick must be >= 0");
        }
        return observedTick > Long.MAX_VALUE - RETRY_BACKOFF_TICKS ? Long.MAX_VALUE
                : observedTick + RETRY_BACKOFF_TICKS;
    }

    /**
     * Wait timeout uses an explicit wait-start tick, never PortClaim.acquiredTick. A caller
     * that restarts waiting after a backoff/recovery starts a new wait window.
     */
    public static boolean machineWaitTimedOut(long waitStartedTick, long nowTick) {
        if (waitStartedTick < 0 || nowTick < waitStartedTick) {
            throw new IllegalArgumentException("invalid wait interval");
        }
        return nowTick - waitStartedTick >= MACHINE_WAIT_TIMEOUT_TICKS;
    }
}
