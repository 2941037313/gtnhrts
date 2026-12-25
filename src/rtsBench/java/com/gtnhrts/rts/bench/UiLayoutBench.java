package com.gtnhrts.rts.bench;

import java.util.*;

/**
 * B7 synthetic headless UI layout/hit workload. No production layout or Minecraft widget is
 * available on the pure classpath at this baseline; this harness only measures its own fixed
 * deterministic geometry (and never claims a client frame rate).
 */
public final class UiLayoutBench {
    private UiLayoutBench() { }
    private record Rect(int x, int y, int w, int h, int kind) { }
    public static BenchmarkResult b7(int warmup, int measure, String env) {
        final int tasks = 500, queue = 100, stock = 10_000, craftNodes = 256;
        AtomicBox box = new AtomicBox();
        Runnable workload = () -> {
            List<Rect> rects = new ArrayList<>(tasks + queue + stock + craftNodes);
            for (int i = 0; i < tasks; i++) rects.add(new Rect(0, i * 24, 360, 22, 1));
            for (int i = 0; i < queue; i++) rects.add(new Rect(380, i * 22, 300, 20, 2));
            for (int i = 0; i < stock; i++) {
                int x = i % 100, y = i / 100;
                rects.add(new Rect(700 + x * 18, y * 18, 16, 16, 3));
            }
            for (int i = 0; i < craftNodes; i++) {
                int depth = Integer.numberOfTrailingZeros(Integer.highestOneBit(i + 1));
                int lane = i - ((1 << depth) - 1);
                rects.add(new Rect(2600 + depth * 200, lane * 30, 160, 24, 4));
            }
            // Deterministic hit probes over every region, including misses.
            int hits = 0;
            for (int p = 0; p < 400; p++) {
                int x = (p * 37) % 3300, y = (p * 53) % 1200;
                for (Rect r : rects) if (x >= r.x() && x < r.x() + r.w() && y >= r.y() && y < r.y() + r.h()) hits++;
            }
            if (rects.size() != 10_856 || hits == 0) throw new AssertionError("B7 synthetic layout/hit self-check failed");
            box.value = hits;
        };
        return BenchmarkResult.measure(BenchmarkScenario.B7, warmup, measure, 10_856L, 0L,
                "HARNESS-ONLY synthetic layout/hit geometry: tasks=500 queue=100 stock=10,000 craftNodes=256; no P104/UI widget layout/hit implementation benchmarked, no viewport/frame or client FPS claim", workload, workload);
    }
    private static final class AtomicBox { long value; }
}
