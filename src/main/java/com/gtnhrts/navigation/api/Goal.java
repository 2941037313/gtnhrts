package com.gtnhrts.navigation.api;

import com.gtnhrts.world.BlockPos3;

/**
 * 寻路目标接口。
 */
public interface Goal {
    boolean isInGoal(int x, int y, int z);

    /** A* 用区块快照，客户端到站时用眼前的世界，二者采用相同的停靠规则。 */
    interface StopView {
        boolean isDoorway(int x, int y, int z);
        boolean blocksSight(int x, int y, int z);
        /** 以脚所在格为准，需要有干燥支撑和足够的身体空间。 */
        default boolean isSafeGround(int x, int y, int z) { return false; }
    }

    default boolean canStopAt(StopView world, int x, int y, int z) {
        return isInGoal(x, y, z) && (world == null || allowsStoppingInDoorwayAt(x, y, z)
                || !world.isDoorway(x, y, z));
    }

    default boolean canStopAt(StopView world, BlockPos3 feet) {
        return canStopAt(world, feet.x, feet.y, feet.z);
    }

    default boolean allowsStep(int fromY, int toY) { return true; }

    /** 包装了楼层等限制的目标也能给出行进方向。抵达仍按原目标逐项判断。 */
    default BlockPos3 approachFrom(BlockPos3 start) { return null; }

    /** 路线终点有地板时，仍须等角色真正落地才能报到达。 */
    default boolean requiresGround() { return false; }

    /** 寻路只验证候选落点，宣布到达还须核对角色是否已接触地面。 */
    default boolean canFinishAt(StopView world, BlockPos3 feet, boolean onGround) {
        return (!requiresGround() || onGround) && canStopAt(world, feet);
    }

    /** 只在能抵达终点时出发，不能用一段向目标靠近的路线代替。 */
    default boolean requiresCompletePath() { return false; }

    double heuristic(int x, int y, int z);

    default boolean isInGoal(BlockPos3 pos) {
        return isInGoal(pos.x, pos.y, pos.z);
    }

    /**
     * 是否允许以门或栅栏门方块格 {@code (x, y, z)} 作为寻路终点驻留（FIX-066）：
     * 仅精确单点/单列目标（{@code GoalBlock} / {@code GoalXZ}）允许；范围交互目标（{@code GoalNear}、
     * {@code GoalGetToBlock}、{@code GoalAdjacentBlock}、{@code GoalPlaceBlock}）一律禁止停在门洞半格内，
     * 防止超净间门持续敞开泄压或关门后形成 0.1875 薄门板夹心死锁。
     */
    default boolean allowsStoppingInDoorwayAt(int x, int y, int z) {
        return false;
    }
}
