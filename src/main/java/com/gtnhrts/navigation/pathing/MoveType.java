package com.gtnhrts.navigation.pathing;

/**
 * A* 节点扩展阶段评估的核心移动原语枚举。
 */
public enum MoveType {
    TRAVERSE_NORTH(0, 0, -1, false),
    TRAVERSE_SOUTH(0, 0, 1, false),
    TRAVERSE_EAST(1, 0, 0, false),
    TRAVERSE_WEST(-1, 0, 0, false),

    DIAGONAL_NE(1, 0, -1, false),
    DIAGONAL_NW(-1, 0, -1, false),
    DIAGONAL_SE(1, 0, 1, false),
    DIAGONAL_SW(-1, 0, 1, false),

    ASCEND_NORTH(0, 1, -1, false),
    ASCEND_SOUTH(0, 1, 1, false),
    ASCEND_EAST(1, 1, 0, false),
    ASCEND_WEST(-1, 1, 0, false),

    DESCEND_NORTH(0, -1, -1, true),
    DESCEND_SOUTH(0, -1, 1, true),
    DESCEND_EAST(1, -1, 0, true),
    DESCEND_WEST(-1, -1, 0, true),

    PILLAR_UP(0, 1, 0, false),
    DOWNWARD(0, -1, 0, false),

    ELEVATOR_UP(0, 1, 0, true),
    ELEVATOR_DOWN(0, -1, 0, true),
    FLIGHT_UP(0, 1, 0, false),
    FLIGHT_DOWN(0, -1, 0, false),
    SWIM_UP(0, 1, 0, false);

    public final int dx;
    public final int dy;
    public final int dz;
    public final boolean dynamicY;

    MoveType(int dx, int dy, int dz, boolean dynamicY) {
        this.dx = dx;
        this.dy = dy;
        this.dz = dz;
        this.dynamicY = dynamicY;
    }

    public static final class MoveResult {
        public int x;
        public int y;
        public int z;
        public double cost;

        public void reset() {
            x = 0;
            y = 0;
            z = 0;
            cost = ActionCosts.COST_INF;
        }
    }

    public void evaluate(IWorldView world, int x, int y, int z, MoveResult out) {
        out.reset();
        // 悬停中走下台阶或跳崖不会自然掉到路径预计的楼层，执行器就会在下层目标上方绕圈。
        // 飞行路线改用逐格升降。需要挖穿楼板时仍允许原有的垂直开挖。
        if (dy != 0 && world.canFlyOrJetpack() && this != FLIGHT_UP && this != FLIGHT_DOWN
                && this != ELEVATOR_UP && this != ELEVATOR_DOWN
                && !(this == DOWNWARD && world.allowBreak() && !world.canWalkThrough(x, y - 1, z))) return;
        switch (this) {
            case TRAVERSE_NORTH:
            case TRAVERSE_SOUTH:
            case TRAVERSE_EAST:
            case TRAVERSE_WEST:
                evalTraverse(world, x, y, z, dx, dz, out);
                break;
            case DIAGONAL_NE:
            case DIAGONAL_NW:
            case DIAGONAL_SE:
            case DIAGONAL_SW:
                evalDiagonal(world, x, y, z, dx, dz, out);
                break;
            case ASCEND_NORTH:
            case ASCEND_SOUTH:
            case ASCEND_EAST:
            case ASCEND_WEST:
                StairMovement.ascendCost(world, x, y, z, dx, dz, out);
                break;
            case DESCEND_NORTH:
            case DESCEND_SOUTH:
            case DESCEND_EAST:
            case DESCEND_WEST:
                StairMovement.descendCost(world, x, y, z, dx, dz, out);
                break;
            case PILLAR_UP:
                evalPillarUp(world, x, y, z, out);
                break;
            case SWIM_UP:
                // 脚下仍须有水，不能靠游泳爬上空气格、凿顶或在水里垫方块。
                if (y < 254 && world.isLoaded(x, z) && world.isWater(x, y, z) && world.isWater(x, y + 1, z)
                        && world.canWalkThrough(x, y + 1, z) && world.canWalkThrough(x, y + 2, z)
                        && !world.isDangerous(x, y + 1, z) && !world.isDangerous(x, y + 2, z)) {
                    out.x = x;
                    out.y = y + 1;
                    out.z = z;
                    out.cost = ActionCosts.WALK_ONE_IN_WATER_COST;
                }
                break;
            case DOWNWARD:
                evalDownward(world, x, y, z, out);
                break;
            case ELEVATOR_UP:
                evalElevator(world, x, y, z, true, out);
                break;
            case ELEVATOR_DOWN:
                evalElevator(world, x, y, z, false, out);
                break;
            case FLIGHT_UP:
                evalFlightVertical(world, x, y, z, 1, out);
                break;
            case FLIGHT_DOWN:
                evalFlightVertical(world, x, y, z, -1, out);
                break;
            default:
                break;
        }
    }

    private static double clearCost(IWorldView world, int x, int y, int z) {
        if (world.isDangerous(x, y, z)) {
            return ActionCosts.COST_INF;
        }
        if (world.canWalkThrough(x, y, z) || world.isDoorOrGate(x, y, z)) {
            return 0.0;
        }
        if (!world.allowBreak()) {
            return ActionCosts.COST_INF;
        }
        // 除非确认安全，否则避免在重力下落方块正下方挖掘
        if (world.isFallingBlock(x, y + 1, z)) {
            return ActionCosts.COST_INF;
        }
        return world.getBreakCostTicks(x, y, z);
    }

    private static void evalTraverse(IWorldView world, int x, int y, int z, int dx, int dz, MoveResult out) {
        int nx = x + dx;
        int nz = z + dz;
        if (!world.isLoaded(nx, nz)) return;

        // 从相邻列先开头部，再开脚部（按进入方向校验单侧压力板/按钮防爆门通行性，FIX-066）。
        double breakHead = StairMovement.miningFrom(world, x, y, z, nx, y + 1, nz, true);
        if (breakHead >= ActionCosts.COST_INF) return;
        double breakFeet = StairMovement.miningFrom(world, x, y, z, nx, y, nz, false);
        if (breakFeet >= ActionCosts.COST_INF) return;

        double speedDiv = Math.max(0.5D, world.movementSpeedMultiplier());
        double baseCost = (world.isWater(x, y, z) || world.isWater(nx, y, nz))
                ? ActionCosts.WALK_ONE_IN_WATER_COST
                : ((world.allowSprint() ? ActionCosts.SPRINT_ONE_BLOCK_COST : ActionCosts.WALK_ONE_BLOCK_COST) / speedDiv);
        // 优先浮出水面再横游。头顶有遮挡时仍可横移到能上浮的位置。
        if (world.isWater(nx, y + 1, nz)) baseCost += ActionCosts.WALK_ONE_IN_WATER_COST;

        if (world.canWalkOn(nx, y - 1, nz)) {
            if (world.isDangerous(nx, y - 1, nz)) return;
            double doorPenalty = (world.isDoorOrGateFrom(x, y, z, nx, y, nz)
                    || world.isDoorOrGateFrom(x, y, z, nx, y + 1, nz)) ? 2.5 : 0.0;
            // 防踩踏保护：强烈优先绕走耕地边缘，而非直接横穿已耕作的农田
            double farmlandPenalty = world.isFarmland(nx, y - 1, nz) ? 6.0 : 0.0;
            out.x = nx;
            out.y = y;
            out.z = nz;
            out.cost = baseCost + breakHead + breakFeet + doorPenalty + farmlandPenalty;
            return;
        }

        // 利用喷气背包 / 直升机背包 / 重力胸甲水平飞越空中沟壑！
        if (world.canFlyOrJetpack() && !world.isDangerous(nx, y - 1, nz)) {
            out.x = nx;
            out.y = y;
            out.z = nz;
            out.cost = (ActionCosts.SPRINT_ONE_BLOCK_COST * 1.15D) / speedDiv + breakHead + breakFeet;
            return;
        }

        // 沿水面横向游动
        if (world.isWater(nx, y, nz) && !world.isDangerous(nx, y - 1, nz)) {
            out.x = nx;
            out.y = y;
            out.z = nz;
            out.cost = baseCost + breakHead + breakFeet;
            return;
        }

        // 若允许放置方块，则潜行搭桥跨越空隙
        if (world.allowPlace() && world.canPlaceAt(nx, y - 1, nz) && !world.isDangerous(nx, y - 1, nz)) {
            out.x = nx;
            out.y = y;
            out.z = nz;
            out.cost = ActionCosts.SNEAK_ONE_BLOCK_COST + world.placeBlockPenalty() + breakHead + breakFeet;
        }
    }

    private static void evalDiagonal(IWorldView world, int x, int y, int z, int dx, int dz, MoveResult out) {
        int nx = x + dx;
        int nz = z + dz;
        if (!world.isLoaded(nx, nz) || !world.isLoaded(x + dx, z) || !world.isLoaded(x, z + dz)) return;
        if (world.isDangerous(nx, y - 1, nz)) return;
        boolean supported = world.canWalkOn(nx, y - 1, nz);
        if (!supported && !world.canFlyOrJetpack()) return;
        if (!world.canWalkThrough(nx, y, nz) || !world.canWalkThrough(nx, y + 1, nz)) return;
        if (world.isDangerous(nx, y, nz) || world.isDangerous(nx, y + 1, nz)) return;
        // [FIX-066]：严禁以对角斜切方式进出或擦过任何门/栅栏门格，强制走正交轴线踩准门前压力板正中心再直穿门洞！
        if (MobilityMath.RedstoneDoorPolicy.shouldForbidDiagonalNearDoor(
                world.isDoorOrGate(x, y, z) || world.isDoorOrGate(x, y + 1, z),
                world.isDoorOrGate(nx, y, nz) || world.isDoorOrGate(nx, y + 1, nz),
                world.isDoorOrGate(x + dx, y, z) || world.isDoorOrGate(x + dx, y + 1, z),
                world.isDoorOrGate(x, y, z + dz) || world.isDoorOrGate(x, y + 1, z + dz))) {
            return;
        }

        // 防止对角移动穿模蹭过两侧实心方块或危险方块
        boolean sideA = world.canWalkThrough(x + dx, y, z) && world.canWalkThrough(x + dx, y + 1, z)
                && !world.isDangerous(x + dx, y, z) && !world.isDangerous(x + dx, y + 1, z)
                && !world.isDangerous(x + dx, y - 1, z);
        boolean sideB = world.canWalkThrough(x, y, z + dz) && world.canWalkThrough(x, y + 1, z + dz)
                && !world.isDangerous(x, y, z + dz) && !world.isDangerous(x, y + 1, z + dz)
                && !world.isDangerous(x, y - 1, z + dz);
        if (!sideA || !sideB) return;

        double speedDiv = Math.max(0.5D, world.movementSpeedMultiplier());
        double step;
        double farmlandPenalty = 0.0;
        if (supported) {
            step = (world.isWater(x, y, z) || world.isWater(nx, y, nz))
                    ? ActionCosts.WALK_ONE_IN_WATER_COST
                    : ((world.allowSprint() ? ActionCosts.SPRINT_ONE_BLOCK_COST : ActionCosts.WALK_ONE_BLOCK_COST) / speedDiv);
            farmlandPenalty = world.isFarmland(nx, y - 1, nz) ? 6.0 : 0.0;
        } else {
            step = (ActionCosts.SPRINT_ONE_BLOCK_COST * 1.15D) / speedDiv;
        }

        out.x = nx;
        out.y = y;
        out.z = nz;
        out.cost = step * ActionCosts.SQRT_2 + farmlandPenalty;
    }

    private static void evalPillarUp(IWorldView world, int x, int y, int z, MoveResult out) {
        if (y >= 254 || world.isWater(x, y, z)) return;
        // 沿梯子或藤蔓垂直向上攀爬
        if (world.isClimbable(x, y, z) || world.isClimbable(x, y + 1, z)) {
            if (!world.isDangerous(x, y + 2, z) && world.canWalkThrough(x, y + 2, z)) {
                out.x = x;
                out.y = y + 1;
                out.z = z;
                out.cost = ActionCosts.LADDER_UP_ONE_COST;
                return;
            }
        }
        // 用垫脚方块垂直垫高上行
        if (world.allowPlace() && world.canWalkOn(x, y - 1, z) && world.canPlaceAt(x, y, z)) {
            double clearHead = clearCost(world, x, y + 2, z);
            if (clearHead >= ActionCosts.COST_INF) return;
            out.x = x;
            out.y = y + 1;
            out.z = z;
            out.cost = ActionCosts.JUMP_ONE_BLOCK_COST + world.placeBlockPenalty() + clearHead + 4.0;
        }
    }

    private static void evalDownward(IWorldView world, int x, int y, int z, MoveResult out) {
        if (y <= 1) return;
        // 沿梯子或藤蔓向下攀爬
        if (world.isClimbable(x, y - 1, z) && !world.isDangerous(x, y - 1, z)) {
            out.x = x;
            out.y = y - 1;
            out.z = z;
            out.cost = ActionCosts.LADDER_DOWN_ONE_COST;
            return;
        }
        // 仅当允许挖掘且 y-1 下方有实心底板时，才允许垂直向下挖脚下方块
        if (world.allowBreak() && world.canWalkOn(x, y - 2, z) && !world.isDangerous(x, y - 2, z)) {
            double breakBelow = clearCost(world, x, y - 1, z);
            if (breakBelow >= ActionCosts.COST_INF) return;
            // 强烈优先选择可行走的 3 格高阶梯下行（DESCEND_*），而非在脚下挖 1x1 垂直深井，
            // 除非水平方向已被完全困死，否则既便于原路返回也能保持舒适的镜头俯仰角！
            double straightDownPitPenalty = world.canWalkThrough(x, y - 1, z)
                    ? 0.0
                    : Math.max(45.0, breakBelow * 2.5);
            out.x = x;
            out.y = y - 1;
            out.z = z;
            out.cost = breakBelow + ActionCosts.FALL_ONE_BLOCK_COST + 1.0 + straightDownPitPenalty;
        }
    }

    private static void evalElevator(IWorldView world, int x, int y, int z, boolean up, MoveResult out) {
        if (!world.isElevatorBlock(x, y - 1, z)) return;
        int targetElevY = world.findMatchingElevatorY(x, y - 1, z, up);
        if (targetElevY < 1 || targetElevY >= 253) return;
        int landY = targetElevY + 1;
        if (!world.canWalkThrough(x, landY, z) || !world.canWalkThrough(x, landY + 1, z)) return;
        if (world.isDangerous(x, landY, z) || world.isDangerous(x, landY + 1, z)) return;
        out.x = x;
        out.y = landY;
        out.z = z;
        out.cost = 4.5D;
    }

    private static void evalFlightVertical(IWorldView world, int x, int y, int z, int dy, MoveResult out) {
        if (!world.canFlyOrJetpack()) return;
        int ny = y + dy;
        if (ny < 2 || ny > 253) return;
        if (dy > 0) {
            if (!world.canWalkThrough(x, ny + 1, z) || world.isDangerous(x, ny + 1, z)) return;
        } else {
            if (!world.canWalkThrough(x, ny, z) || world.isDangerous(x, ny, z)) return;
        }
        out.x = x;
        out.y = ny;
        out.z = z;
        out.cost = dy > 0 ? 4.2D : 3.2D;
    }
}
