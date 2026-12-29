package com.rtsforeman.legacy.building.topdown.server.service.mining;

import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Predicate;

/**
 * 多方块挖掘共享的目标锁定与队列消费规则。
 *
 * <p>此类仅负责确定性的目标筛选与出队顺序；刻意不涉及工具借用租约、耐久保护、
 * 掉落物拾取、历史记录、网络同步或会话重置——这些副作用均保留在
 * {@link RtsUltimineProcessor} 中处理。</p>
 */
public final class RtsMiningTargetQueue {

    private RtsMiningTargetQueue() {
    }

    /**
     * 按服务端接收顺序锁定显式传入的待破坏目标，同时应用调用方提供的访问权限与可破坏性过滤规则。
     */
    public static Deque<BlockPos> collectExplicitDestroyTargets(
            List<BlockPos> positions,
            Predicate<BlockPos> canAccessTarget,
            Predicate<BlockPos> acceptsTarget) {
        if (positions == null || positions.isEmpty() || canAccessTarget == null || acceptsTarget == null) {
            return new ArrayDeque<BlockPos>();
        }
        LinkedHashSet<BlockPos> unique = new LinkedHashSet<BlockPos>();
        int maxTargets = RtsMiningValidator.areaDestroyMaxTargets();
        for (BlockPos raw : positions) {
            if (raw == null || unique.size() >= maxTargets) {
                continue;
            }
            BlockPos pos = raw.toImmutable();
            if (!canAccessTarget.test(pos)) {
                continue;
            }
            if (!acceptsTarget.test(pos)) {
                continue;
            }
            unique.add(pos);
        }
        return new ArrayDeque<BlockPos>(unique);
    }

    /** 当本服务端 tick 允许继续处理队列中的下一个目标时返回 true。 */
    public static boolean canProcessAnotherTargetThisTick(int processedThisTick, Deque<BlockPos> targets) {
        return processedThisTick < RtsMiningValidator.ultimineBlocksPerTick()
                && targets != null
                && !targets.isEmpty();
    }

    /** 移除并返回队列中的下一个已锁定目标坐标。 */
    public static BlockPos pollNextTarget(Deque<BlockPos> targets) {
        return targets == null || targets.isEmpty() ? null : targets.removeFirst();
    }
}
