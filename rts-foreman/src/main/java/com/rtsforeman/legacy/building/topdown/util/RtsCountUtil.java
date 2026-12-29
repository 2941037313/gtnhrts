package com.rtsforeman.legacy.building.topdown.util;

import java.util.Map;

/**
 * 供存储汇总、最近使用条目与 UI 载荷总数共享的物品数量归一化工具。
 * 仅当算术运算真正发生上溢饱和时，数量才会变为 {@code Long.MAX_VALUE}；
 * 正常的大型存储网络均应保持精确的有限数值。
 */
public final class RtsCountUtil {
    private RtsCountUtil() {
    }

    public static void mergeCount(Map<String, Long> counts, String key, long amount) {
        if (counts == null || key == null || key.trim().isEmpty()) {
            return;
        }
        long sanitized = sanitizeCount(amount);
        if (sanitized <= 0L) {
            return;
        }
        counts.merge(key, sanitized, RtsCountUtil::saturatedAdd);
    }

    public static long saturatedAdd(long a, long b) {
        long left = sanitizeCount(a);
        long right = sanitizeCount(b);
        if (left == Long.MAX_VALUE || right == Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        if (Long.MAX_VALUE - left < right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    public static long sanitizeCount(long value) {
        return value <= 0L ? 0L : value;
    }
}
