package com.gtnhrts.navigation.pathing;

/**
 * 供 A* 寻路器使用的纯线程安全世界视图抽象接口。
 * 与 Minecraft 运行时解耦，以便在无头 JUnit 测试中对寻路逻辑进行严格验证。
 */
public interface IWorldView extends com.gtnhrts.navigation.api.Goal.StopView {
    @Override
    default boolean isDoorway(int x, int y, int z) {
        return isDoorOrGate(x,y,z) || isDoorOrGate(x,y+1,z);
    }

    @Override
    default boolean blocksSight(int x, int y, int z) {
        return !canWalkThrough(x,y,z) && !isDoorOrGate(x,y,z);
    }

    boolean isLoaded(int x, int z);

    /** 已加载区块的高度图只用来选巡航高度，实际能否通过仍由碰撞与禁飞区决定。 */
    default int surfaceHeight(int x, int z) { return 0; }

    @Override
    default boolean isSafeGround(int x, int y, int z) {
        return y >= 1 && y <= 253 && isLoaded(x,z) && canWalkOn(x,y-1,z)
                && !isFarmland(x,y-1,z) && !isClimbable(x,y-1,z) && !isWater(x,y-1,z)
                && !isFlightHazard(x,y-1,z) && FlightPlan.clearBody(this,x,y,z);
    }

    /** 能确认是普通整块地面时，允许沿任意角度直跑。 */
    default boolean isPlainFloor(int x, int y, int z) { return false; }

    default boolean isStair(int x, int y, int z) { return false; }

    default boolean isBottomSlab(int x, int y, int z) {
        return false;
    }

    default boolean isSoulSand(int x, int y, int z) { return false; }
    default boolean isStillWater(int x, int y, int z) { return isWater(x, y, z); }
    default boolean canPlaceAgainst(int x, int y, int z) { return canWalkOn(x, y, z); }

    /** 若玩家可站立在该方块顶部（实心方块、半砖、楼梯等），返回 true。 */
    boolean canWalkOn(int x, int y, int z);

    /** 若玩家身体无需破坏即可占据该方块空间（空气、火把、草、敞开的门、水、梯子），返回 true。 */
    boolean canWalkThrough(int x, int y, int z);

    /** 可穿行，但按下降键潜行便会恢复碰撞的方块。 */
    default boolean requiresUpright(int x, int y, int z) { return false; }

    /** 若该方块是水（可安全游泳或缓冲摔落），返回 true。 */
    boolean isWater(int x, int y, int z);

    /** 若该方块可攀爬（梯子或藤蔓），返回 true。 */
    boolean isClimbable(int x, int y, int z);

    /** 若该方块是可穿过或可打开的门/栅栏门，返回 true。 */
    boolean isDoorOrGate(int x, int y, int z);

    /** 判断从相邻格 {@code (fromX, fromY, fromZ)} 迈入目标空间 {@code (x, y, z)} 时，该格是否可直接穿过或由同侧红石机关开门穿过（FIX-066）。 */
    default boolean canTraverseFrom(int fromX, int fromY, int fromZ, int x, int y, int z) {
        return canWalkThrough(x, y, z) || isDoorOrGate(x, y, z);
    }

    /** 判断从相邻格 {@code (fromX, fromY, fromZ)} 迈入时，{@code (x, y, z)} 是否属于可由该侧开启并穿过的门或栅栏门（FIX-066）。 */
    default boolean isDoorOrGateFrom(int fromX, int fromY, int fromZ, int x, int y, int z) {
        return isDoorOrGate(x, y, z);
    }

    /** 若触碰或站立在该方块内/上会造成伤害或困住玩家（岩浆、火焰、仙人掌、蜘蛛网），返回 true。 */
    boolean isDangerous(int x, int y, int z);

    /** 需要在空中额外留出横向余量的危险源。 */
    default boolean isFlightHazard(int x, int y, int z) { return isDangerous(x, y, z); }

    /** 可按整格边界判断接触的管线。蒸汽喷口、岩浆等不能当成窄道。 */
    default boolean isFlightConduit(int x, int y, int z) { return false; }
    default double bodyHeight() { return 1.8; }
    default boolean holdsAltitude() { return false; }

    /** 若该方块是可能砸落到玩家身上的重力方块（沙子、沙砾），返回 true。 */
    boolean isFallingBlock(int x, int y, int z);

    default boolean permitsPathBreak(int x, int y, int z) { return true; }

    /**
     * 使用最佳可用工具挖掘该方块所需的 tick 数；若不可破坏、禁止挖掘或紧邻液体，则返回 {@link ActionCosts#COST_INF}。
     */
    double getBreakCostTicks(int x, int y, int z);

    /** 是否允许在 (x, y, z) 处放置临时垫脚方块。 */
    boolean canPlaceAt(int x, int y, int z);

    /** 当前上下文中是否允许在寻路期间挖掘方块。 */
    boolean allowBreak();

    /** 当前上下文中是否允许在寻路期间放置方块。 */
    boolean allowPlace();

    /** 是否允许疾跑。 */
    boolean allowSprint();

    /** 无水缓冲时的最大安全跌落高度。 */
    int maxFallHeight();

    /** 放置一个垫脚方块的惩罚 tick 代价。 */
    double placeBlockPenalty();

    // --- GTNH 机动性扩展（第 7 项：电梯、喷气背包/直升机背包/创造飞行、量子套） ---

    /** 若 (x, y, z) 处的方块是 OpenBlocks 电梯，返回 true。 */
    default boolean isElevatorBlock(int x, int y, int z) {
        return false;
    }

    /** 返回 (x, elevY, z) 上方或下方同色 OpenBlocks 电梯的 Y 坐标，若不存在则返回 -1。 */
    default int findMatchingElevatorY(int x, int elevY, int z, boolean up) {
        return -1;
    }

    /** 若玩家穿戴有电/有燃料的喷气背包、直升机背包、重力胸甲或拥有创造飞行能力，返回 true。 */
    default boolean canFlyOrJetpack() {
        return false;
    }

    /** 若玩家拥有 >= 1.0 的自动跨步高度（量子靴 / 旅行者之靴），返回 true。 */
    default boolean hasStepAssist() {
        return false;
    }

    default double flightSpeedMultiplier() { return 1; }

    /** 来自量子护腿或加速效果的移动速度倍率（1.0 为正常速度）。 */
    default double movementSpeedMultiplier() {
        return 1.0D;
    }

    /** 若 (x, y, z) 处是绝不能跳跃或跌落踩踏的耕地（防踩踏保护），返回 true。 */
    default boolean isFarmland(int x, int y, int z) {
        return false;
    }
}
