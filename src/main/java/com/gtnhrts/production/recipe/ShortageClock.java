package com.gtnhrts.production.recipe;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.function.LongSupplier;

/** 单次缺料比较和补料复算共用的计时器。调用方仍限制搜索节点数、分叉数和取消操作。 */
final class ShortageClock {
    private static final LongSupplier CPU = threadClock();
    private final LongSupplier wall;
    private final LongSupplier cpu;
    private final long startWall, startCpu;
    private final long wallLimitMs;

    ShortageClock(long wallLimitMs) {
        this(wallLimitMs, System::nanoTime, CPU);
    }

    ShortageClock(long wallLimitMs, LongSupplier wall, LongSupplier cpu) {
        this.wallLimitMs = wallLimitMs;
        this.wall = wall;
        this.cpu = cpu;
        startWall = wall.getAsLong();
        startCpu = cpu.getAsLong();
    }

    private static LongSupplier threadClock() {
        try {
            ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            if (bean.isCurrentThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled())
                return bean::getCurrentThreadCpuTime;
        } catch (LinkageError | RuntimeException ignored) {
            // 精简运行时或 JVM 禁用了线程计时，保持单调时钟限时。
        }
        return () -> -1L;
    }

    long elapsedMillis() {
        long real = (wall.getAsLong() - startWall) / 1_000_000L;
        if (real >= wallLimitMs || startCpu < 0) return real;
        // 并行负载下，被调度器挂起的时间不应让廉价路线失去比较机会。
        long now = cpu.getAsLong();
        if (now < startCpu) return real;
        return Math.min(real, (now - startCpu) / 1_000_000L);
    }

    long replayDeadline(long allowanceMs) {
        return Math.min(wallLimitMs, elapsedMillis() + allowanceMs);
    }
}
