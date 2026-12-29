package com.rtsforeman.legacy.features.mining.seedcracker;

import java.util.Arrays;
import java.util.function.IntConsumer;

/**
 * 批量查找满足 ((first + k * step) mod 2^31) % bound == target 的 k。
 * 每次搜索只建一份只读索引，供各个低位分支共用。
 */
final class CrtStepIndex {
    static final int SIZE = 4096;
    private static final long MODULUS = 1L << 31;

    private final int bound;
    private final int wrap;
    private final long[][] buckets;

    CrtStepIndex(int bound, int step) {
        this.bound = bound;
        wrap = (int) (MODULUS % bound);
        buckets = new long[bound][];
        int[] sizes = new int[bound];
        for (int k = 0; k < SIZE; k++) sizes[(k * step & Integer.MAX_VALUE) % bound]++;
        for (int i = 0; i < bound; i++) buckets[i] = new long[sizes[i]];
        for (int k = 0; k < SIZE; k++) {
            int delta = k * step & Integer.MAX_VALUE;
            int r = delta % bound;
            // 高 32 位保存增量，低 32 位保存步号。排序后可以在回绕边界直接停止。
            buckets[r][--sizes[r]] = ((long) delta << 32) | k;
        }
        for (long[] bucket : buckets) Arrays.sort(bucket);
    }

    /** 返回当前分块中的相对步号，顺序不保证。尾块可能不足 SIZE 步。 */
    void forEachHit(int first, int target, int count, IntConsumer visit) {
        if (target < 0 || target >= bound) return;
        int residue = target - first % bound;
        if (residue < 0) residue += bound;
        long threshold = MODULUS - first;
        // first + delta 未回绕，直接取目标余数对应的前半段。
        for (long entry : buckets[residue]) {
            if ((entry >>> 32) >= threshold) break;
            int k = (int) entry;
            if (k < count) visit.accept(k);
        }
        // 回绕后会减去 2^31，因此原增量的余数要补回 2^31 % bound。
        residue += wrap;
        if (residue >= bound) residue -= bound;
        long[] tail = buckets[residue];
        for (int i = tail.length - 1; i >= 0; i--) {
            long entry = tail[i];
            if ((entry >>> 32) < threshold) break;
            int k = (int) entry;
            if (k < count) visit.accept(k);
        }
    }
}
