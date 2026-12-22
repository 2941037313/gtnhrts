package com.gtnhrts.navigation;

import com.gtnhrts.navigation.pathing.ActionCosts;
import com.gtnhrts.navigation.pathing.IWorldView;

/** 有限厂房。禁止搭桥、破墙、飞行，电梯间和楼板可分别配置。 */
public class FactoryWorld implements IWorldView {
    final int upper;
    final boolean elevator;

    public FactoryWorld(int upper, boolean elevator) {
        this.upper = upper;
        this.elevator = elevator;
    }
    protected boolean solid(int x, int y, int z) { return y == 85 || y == upper - 1; }
    public boolean isLoaded(int x,int z) { return x >= -3 && x <= 9 && Math.abs(z) <= 4; }
    public boolean canWalkOn(int x,int y,int z) { return solid(x,y,z); }
    public boolean canWalkThrough(int x,int y,int z) { return !solid(x,y,z); }
    public boolean isDangerous(int x,int y,int z) { return false; }
    public boolean isWater(int x,int y,int z) { return false; }
    public boolean isClimbable(int x,int y,int z) { return false; }
    public boolean isDoorOrGate(int x,int y,int z) { return false; }
    public boolean isFallingBlock(int x,int y,int z) { return false; }
    public boolean canPlaceAt(int x,int y,int z) { return false; }
    public boolean allowPlace() { return false; }
    public boolean allowBreak() { return false; }
    public boolean allowSprint() { return true; }
    public int maxFallHeight() { return 3; }
    public double placeBlockPenalty() { return 20; }
    public double getBreakCostTicks(int x,int y,int z) { return ActionCosts.COST_INF; }
    public boolean isElevatorBlock(int x,int y,int z) {
        return elevator && x == 4 && z == 0 && (y == 85 || y == upper - 1);
    }
    public int findMatchingElevatorY(int x,int y,int z,boolean up) {
        if (!isElevatorBlock(x,y,z)) return -1;
        if (up && y == 85) return upper - 1;
        if (!up && y == upper - 1) return 85;
        return -1;
    }
}
