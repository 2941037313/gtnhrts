package com.rtsforeman.legacy.features.mining.seedcracker;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongPredicate;

/** 明确区分矿脉所需的低 48 位和世界种子。候选排序只决定检查顺序。 */
public record SeedResolution(Kind kind, Long seed) {
    public enum Kind { WORLD, ORE_ONLY, AMBIGUOUS, NO_MATCH, CANCELLED }

    static final int MAX_CANDIDATES = 32;

    static SeedResolution resolve(List<Long> candidates, LongPredicate biomeCheck, AtomicBoolean cancelled) {
        if (cancelled.get()) return new SeedResolution(Kind.CANCELLED, null);
        if (candidates.isEmpty()) return new SeedResolution(Kind.NO_MATCH, null);
        // 求解器多取一个值作为截断标记。遗漏的候选可能也通过群系验证。
        if (candidates.size() > MAX_CANDIDATES) return new SeedResolution(Kind.AMBIGUOUS, null);
        if (biomeCheck == null) {
            return candidates.size() == 1
                    ? new SeedResolution(Kind.ORE_ONLY, candidates.get(0))
                    : new SeedResolution(Kind.AMBIGUOUS, null);
        }

        Long match = null;
        for (long lower : candidates) {
            // 一个低位值也可能对应多个完整种子。找到第二个解就能确定还需要更多样本。
            List<Long> matches = GtnhSeedCrackerMath.lift48To64(lower, biomeCheck, cancelled, 2);
            if (cancelled.get()) return new SeedResolution(Kind.CANCELLED, null);
            if (matches.size() > 1 || (match != null && !matches.isEmpty())) {
                return new SeedResolution(Kind.AMBIGUOUS, null);
            }
            if (!matches.isEmpty()) match = matches.get(0);
        }
        return match == null ? new SeedResolution(Kind.NO_MATCH, null) : new SeedResolution(Kind.WORLD, match);
    }
}
