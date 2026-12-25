package com.gtnhrts.rts.bench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Raw samples plus deterministic nearest-rank p50/p95 and max; no average-only report. */
public record BenchmarkResult(BenchmarkScenario scenario, int warmupRounds, List<Long> samplesNanos,
        long p50Nanos, long p95Nanos, long maxNanos, long minNanos, long nodesVisited,
        long memoryUsedBytes, boolean correctnessPassed, String notes) {
    public BenchmarkResult {
        Objects.requireNonNull(scenario, "scenario");
        Objects.requireNonNull(samplesNanos, "samplesNanos");
        Objects.requireNonNull(notes, "notes");
        if (warmupRounds < 3 || samplesNanos.size() < 10)
            throw new IllegalArgumentException("warmup >= 3 and at least 10 measured samples required");
        List<Long> copy = new ArrayList<>();
        for (Long sample : samplesNanos) {
            if (sample == null || sample < 0L) throw new IllegalArgumentException("non-negative sample required");
            copy.add(sample);
        }
        samplesNanos = Collections.unmodifiableList(copy);
        if (p50Nanos < 0L || p95Nanos < p50Nanos || maxNanos < p95Nanos || minNanos > p50Nanos || nodesVisited < 0L || memoryUsedBytes < 0L)
            throw new IllegalArgumentException("inconsistent benchmark summary");
        if (!correctnessPassed) throw new IllegalArgumentException("incorrect workload must not be reported as a benchmark result");
    }
    public int sampleCount() { return samplesNanos.size(); }
    public BenchmarkResult withMemoryUsedBytes(long bytes) {
        if (bytes < 0L) throw new IllegalArgumentException("memory bytes must be >= 0");
        return new BenchmarkResult(scenario, warmupRounds, samplesNanos, p50Nanos, p95Nanos, maxNanos, minNanos,
                nodesVisited, bytes, correctnessPassed, notes);
    }
    public static BenchmarkResult measure(BenchmarkScenario scenario, int warmupRounds, int measureRounds,
            long nodesVisited, long memoryUsedBytes, String notes, Runnable warmup, Runnable measured) {
        if (warmupRounds < 3 || measureRounds < 10) throw new IllegalArgumentException("warmup >= 3 and measure >= 10 required");
        Objects.requireNonNull(warmup, "warmup"); Objects.requireNonNull(measured, "measured");
        for (int i = 0; i < warmupRounds; i++) warmup.run();
        List<Long> samples = new ArrayList<>();
        for (int i = 0; i < measureRounds; i++) {
            long start = System.nanoTime();
            measured.run();
            samples.add(Math.max(0L, System.nanoTime() - start));
        }
        List<Long> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        long p50 = percentile(sorted, 50);
        long p95 = percentile(sorted, 95);
        long max = sorted.get(sorted.size() - 1);
        long min = sorted.get(0);
        return new BenchmarkResult(scenario, warmupRounds, samples, p50, p95, max, min, nodesVisited, memoryUsedBytes,
                true, notes);
    }
    public static long percentile(List<Long> sortedNanos, int percentile) {
        if (sortedNanos == null || sortedNanos.isEmpty() || percentile < 1 || percentile > 100)
            throw new IllegalArgumentException("1..100 percentile of non-empty samples required");
        int rank = (int) Math.ceil(percentile / 100.0 * sortedNanos.size());
        return sortedNanos.get(Math.max(0, rank - 1));
    }
}
