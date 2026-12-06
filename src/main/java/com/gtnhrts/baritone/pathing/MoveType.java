package com.gtnhrts.baritone.pathing;

/**
 * Core Baritone movement primitives evaluated during A* expansion.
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
    FLIGHT_DOWN(0, -1, 0, false);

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
                evalAscend(world, x, y, z, dx, dz, out);
                break;
            case DESCEND_NORTH:
            case DESCEND_SOUTH:
            case DESCEND_EAST:
            case DESCEND_WEST:
                evalDescendOrFall(world, x, y, z, dx, dz, out);
                break;
            case PILLAR_UP:
                evalPillarUp(world, x, y, z, out);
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
        // Avoid digging under falling blocks unless safe
        if (world.isFallingBlock(x, y + 1, z)) {
            return ActionCosts.COST_INF;
        }
        return world.getBreakCostTicks(x, y, z);
    }

    private static void evalTraverse(IWorldView world, int x, int y, int z, int dx, int dz, MoveResult out) {
        int nx = x + dx;
        int nz = z + dz;
        if (!world.isLoaded(nx, nz)) return;

        double breakHead = clearCost(world, nx, y + 1, nz);
        if (breakHead >= ActionCosts.COST_INF) return;
        double breakFeet = clearCost(world, nx, y, nz);
        if (breakFeet >= ActionCosts.COST_INF) return;

        double speedDiv = Math.max(0.5D, world.movementSpeedMultiplier());
        double baseCost = (world.isWater(x, y, z) || world.isWater(nx, y, nz))
                ? ActionCosts.WALK_ONE_IN_WATER_COST
                : ((world.allowSprint() ? ActionCosts.SPRINT_ONE_BLOCK_COST : ActionCosts.WALK_ONE_BLOCK_COST) / speedDiv);

        if (world.canWalkOn(nx, y - 1, nz)) {
            if (world.isDangerous(nx, y - 1, nz)) return;
            double doorPenalty = (world.isDoorOrGate(nx, y, nz) || world.isDoorOrGate(nx, y + 1, nz)) ? 2.0 : 0.0;
            // Anti-trample: strongly prefer walking around farmland borders rather than across tilled soil
            double farmlandPenalty = world.isFarmland(nx, y - 1, nz) ? 6.0 : 0.0;
            out.x = nx;
            out.y = y;
            out.z = nz;
            out.cost = baseCost + breakHead + breakFeet + doorPenalty + farmlandPenalty;
            return;
        }

        // Jetpack / Helicopter Pack / GraviChest horizontal flight across air gaps!
        if (world.canFlyOrJetpack() && !world.isDangerous(nx, y - 1, nz)) {
            out.x = nx;
            out.y = y;
            out.z = nz;
            out.cost = (ActionCosts.SPRINT_ONE_BLOCK_COST * 1.15D) / speedDiv + breakHead + breakFeet;
            return;
        }

        // Swimming across water surface
        if (world.isWater(nx, y, nz) && !world.isDangerous(nx, y - 1, nz)) {
            out.x = nx;
            out.y = y;
            out.z = nz;
            out.cost = ActionCosts.WALK_ONE_IN_WATER_COST + breakHead + breakFeet;
            return;
        }

        // Sneak-bridge across gap if placing allowed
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

        // Prevent corner clipping through two solid/dangerous corners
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

    private static void evalAscend(IWorldView world, int x, int y, int z, int dx, int dz, MoveResult out) {
        int nx = x + dx;
        int ny = y + 1;
        int nz = z + dz;
        if (ny >= 255 || !world.isLoaded(nx, nz)) return;

        // Anti-trample: never jump up onto tilled farmland from dry land (allow climbing out if swimming in a water pit)
        if (world.isFarmland(nx, y, nz) && !world.isWater(x, y, z)) return;

        // Must be supported under current feet or swimming/climbing
        if (!world.canWalkOn(x, y - 1, z) && !world.isWater(x, y, z) && !world.isClimbable(x, y, z)) {
            return;
        }

        // Headroom above current position before jumping
        double clearAbove = clearCost(world, x, y + 2, z);
        if (clearAbove >= ActionCosts.COST_INF) return;
        double clearDestFeet = clearCost(world, nx, ny, nz);
        if (clearDestFeet >= ActionCosts.COST_INF) return;
        double clearDestHead = clearCost(world, nx, ny + 1, nz);
        if (clearDestHead >= ActionCosts.COST_INF) return;

        double placeCost = 0.0;
        if (!world.canWalkOn(nx, y, nz)) {
            if (world.allowPlace() && world.canPlaceAt(nx, y, nz) && !world.isDangerous(nx, y, nz)) {
                placeCost = world.placeBlockPenalty();
            } else {
                return;
            }
        } else if (world.isDangerous(nx, y, nz)) {
            return;
        }

        double jumpCost = world.hasStepAssist() ? 0.5D : ActionCosts.JUMP_ONE_BLOCK_COST;
        double walkCost = ActionCosts.WALK_ONE_BLOCK_COST / Math.max(0.5D, world.movementSpeedMultiplier());
        out.x = nx;
        out.y = ny;
        out.z = nz;
        out.cost = walkCost + jumpCost
                + clearAbove + clearDestFeet + clearDestHead + placeCost;
    }

    private static void evalDescendOrFall(IWorldView world, int x, int y, int z, int dx, int dz, MoveResult out) {
        int nx = x + dx;
        int nz = z + dz;
        if (y <= 1 || !world.isLoaded(nx, nz)) return;

        // Space to step out horizontally at current Y and Y+1
        double clearOutHead = clearCost(world, nx, y + 1, nz);
        if (clearOutHead >= ActionCosts.COST_INF) return;
        double clearOutFeet = clearCost(world, nx, y, nz);
        if (clearOutFeet >= ActionCosts.COST_INF) return;

        // Staircase mine down 1 block when breaking is enabled and destination y-1 is solid stone with solid floor at y-2
        if (world.canWalkOn(nx, y - 1, nz)) {
            if (world.allowBreak() && y >= 3
                    && world.canWalkOn(nx, y - 2, nz)
                    && !world.isDangerous(nx, y - 2, nz)
                    && !world.isDangerous(nx, y - 1, nz)) {
                double breakStep = clearCost(world, nx, y - 1, nz);
                if (breakStep < ActionCosts.COST_INF) {
                    out.x = nx;
                    out.y = y - 1;
                    out.z = nz;
                    out.cost = ActionCosts.WALK_OFF_BLOCK_COST + ActionCosts.FALL_ONE_BLOCK_COST
                            + clearOutHead + clearOutFeet + breakStep + 1.5;
                }
            }
            return;
        }
        if (!world.canWalkThrough(nx, y - 1, nz) || world.isDangerous(nx, y - 1, nz)) {
            return;
        }

        int maxFall = Math.max(1, world.maxFallHeight());
        for (int drop = 1; drop <= maxFall + 20; drop++) {
            int landY = y - drop;
            if (landY < 1) return;
            if (world.isDangerous(nx, landY, nz)) return;

            // Landing in water breaks fall of any height
            if (world.isWater(nx, landY, nz)) {
                out.x = nx;
                out.y = landY;
                out.z = nz;
                out.cost = ActionCosts.WALK_OFF_BLOCK_COST + ActionCosts.FALL_N_BLOCKS_COST[Math.min(drop, 255)]
                        + ActionCosts.CENTER_AFTER_FALL_COST + clearOutHead + clearOutFeet;
                return;
            }

            if (drop > maxFall) {
                return;
            }

            if (world.canWalkOn(nx, landY - 1, nz)) {
                if (world.isDangerous(nx, landY - 1, nz)) return;
                // Anti-trample: NEVER drop down onto tilled farmland (even a 1-block fall turns it back to dirt)!
                if (world.isFarmland(nx, landY - 1, nz)) return;
                out.x = nx;
                out.y = landY;
                out.z = nz;
                out.cost = ActionCosts.WALK_OFF_BLOCK_COST + ActionCosts.FALL_N_BLOCKS_COST[drop]
                        + ActionCosts.CENTER_AFTER_FALL_COST + clearOutHead + clearOutFeet;
                return;
            }

            if (!world.canWalkThrough(nx, landY - 1, nz)) {
                return;
            }
        }
    }

    private static void evalPillarUp(IWorldView world, int x, int y, int z, MoveResult out) {
        if (y >= 254) return;
        // Climbing ladder/vine straight up
        if (world.isClimbable(x, y, z) || world.isClimbable(x, y + 1, z)) {
            if (!world.isDangerous(x, y + 2, z) && world.canWalkThrough(x, y + 2, z)) {
                out.x = x;
                out.y = y + 1;
                out.z = z;
                out.cost = ActionCosts.LADDER_UP_ONE_COST;
                return;
            }
        }
        // Pillaring up with scaffold block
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
        // Climbing down a ladder/vine
        if (world.isClimbable(x, y - 1, z) && !world.isDangerous(x, y - 1, z)) {
            out.x = x;
            out.y = y - 1;
            out.z = z;
            out.cost = ActionCosts.LADDER_DOWN_ONE_COST;
            return;
        }
        // Digging straight down only when breaking enabled and solid floor below y-1
        if (world.allowBreak() && world.canWalkOn(x, y - 2, z) && !world.isDangerous(x, y - 2, z)) {
            double breakBelow = clearCost(world, x, y - 1, z);
            if (breakBelow >= ActionCosts.COST_INF) return;
            // Strongly prefer walkable 3-block staircases (DESCEND_*) over 1x1 vertical pits underfoot
            // so the player can climb back up and keeps comfortable camera pitch unless boxed in horizontally!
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
