package com.rtsforeman.legacy.building.placement;

import com.rtsforeman.legacy.world.BlockPos3;

/**
 * 「站在哪里放这个目标」的结果：站位 + 从当前位置走过去要几步（真实步行代价，不是欧氏）。
 * walkCost 必须是 0..（INF 表示不可达，但不可达用 null 表示，不留 INF 对象）。
 */
public final class StandChoice {
    /** 玩家脚所在的格子。 */
    public final BlockPos3 stand;
    /** 从出发位置走到 stand 的步行代价（步数；越小越好）。 */
    public final int walkCost;
    /** stand 到目标块的距离（tie-break，越小越好）。 */
    public final int reachCost;

    public StandChoice(BlockPos3 stand, int walkCost, int reachCost) {
        this.stand = stand;
        this.walkCost = Math.max(0, walkCost);
        this.reachCost = Math.max(0, reachCost);
    }

    @Override
    public String toString() {
        return stand + " walk=" + walkCost + " reach=" + reachCost;
    }
}
