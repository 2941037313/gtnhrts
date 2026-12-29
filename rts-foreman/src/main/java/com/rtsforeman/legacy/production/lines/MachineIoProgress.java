package com.rtsforeman.legacy.production.lines;

/**
 * 单机外置箱的等待策略。管道不一定会同步机器状态，预估完工只影响开箱时机。
 * 用订单运行的 tick 计时，机器在转、确实投进原料或收到成品时刷新进度。
 */
public final class MachineIoProgress {
    private final long idleLimit;
    private long now;
    private long lastProgress;
    private boolean active;
    private boolean stopped;

    public MachineIoProgress(long startTick, long estimatedTicks, long transportedItems) {
        now = lastProgress = startTick;
        // 给两端的漏斗按每件 8 tick 留出运输时间，并允许机器降速和管道缓存。
        idleLimit = Math.max(6000L, 1200L + 2L * Math.max(0L, estimatedTicks)
                + 8L * Math.max(0L, transportedItems));
    }

    public void observe(long tick, boolean running) {
        now = tick;
        if (running) lastProgress = tick;
        if (active && !running) stopped = true;
        active = running;
    }

    public void recordTransfer() {
        lastProgress = now;
        stopped = false;
    }

    /** 暂停期间玩家无法验货，恢复后给管道一次完整的运输机会。 */
    public void resume() {
        lastProgress = now;
        stopped = true;
    }

    /** 一次开箱没货时逐渐降低频率。即便没有机器遥测，仍会继续补料和验货。 */
    public boolean shouldVisit(long sinceVisit, int emptyVisits, boolean needsFeed, boolean predictedReady) {
        if (stopped && sinceVisit >= 15) return true;
        int backoff = 1 << Math.min(4, Math.max(0, emptyVisits));
        if (needsFeed) return sinceVisit >= Math.min(100, 20 * backoff);
        int delay = predictedReady ? 20 : active ? 200 : 60;
        return sinceVisit >= Math.min(300, delay * backoff);
    }

    /** 只在这趟确实检查过端口、且收发均无进展时判断停滞。 */
    public boolean stalledAfterEmptyVisit() {
        stopped = false;
        return !active && now - lastProgress >= idleLimit;
    }

    /**
     * 一次开箱只取首次读到的新增量。运输途中又到的货留到下次开箱，避免追着漏斗逐件点击。
     * 多次分堆按背包累计增量结算。后一个同步包也可能包含上一次点击迟到的物品。
     */
    public static final class OutputWindow {
        private final int before;
        private final int limit;
        private int credited;

        public OutputWindow(int before, int limit) {
            this.before = before;
            this.limit = Math.max(0, limit);
        }

        public int remaining() {
            return limit - credited;
        }

        public int received(int now) {
            int increase = Math.min(remaining(), Math.max(0, now - before - credited));
            credited += increase;
            return increase;
        }
    }
}
