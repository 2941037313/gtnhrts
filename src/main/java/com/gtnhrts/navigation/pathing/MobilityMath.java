package com.gtnhrts.navigation.pathing;

import com.gtnhrts.world.BlockPos3;

/**
 * 纯 Java（无任何 Minecraft 导入）的机动性分类与高速转向数学工具类，由
 * {@code GtnhMobilityInspector}、{@code PathExecutor} 以及无头 JUnit 5 测试共同复用。
 */
public final class MobilityMath {
    public static final double BASE_WAYPOINT_ARRIVAL_RADIUS = 0.24;

    public static final class ChestFlightState {
        public final boolean canFly;
        public final boolean creativeLike;
        public final boolean isCopter;
        public final boolean hoverMode;

        public ChestFlightState(boolean canFly, boolean creativeLike, boolean isCopter, boolean hoverMode) {
            this.canFly = canFly;
            this.creativeLike = creativeLike;
            this.isCopter = isCopter;
            this.hoverMode = hoverMode;
        }
    }

    public interface ElevatorColumnView {
        boolean isElevator(int y);
        int getMeta(int y);
        boolean isPassableHeadspace(int y);
        boolean isSolidObstruction(int y);
    }

    public static final int MAX_ELEVATOR_RANGE = 20;
    public static final int MAX_ELEVATOR_SOLID_BLOCKS = 4;

    private MobilityMath() {}

    /**
     * 从 {@code elevY} 沿垂直方向（{@code up ? +1 : -1}）最多扫描 20 格的纯 Java OpenBlocks 电梯目标查找：
     * 强制要求中间阻隔的实心方块数 {@code <= 4}，且目标上方 {@code ty + 1} 与 {@code ty + 2} 具备玩家站立净空。
     */
    public static int findMatchingElevatorY(int elevY, boolean up, ElevatorColumnView column) {
        if (column == null || elevY < 0 || elevY > 255 || !column.isElevator(elevY)) {
            return -1;
        }
        int baseMeta = column.getMeta(elevY);
        int dir = up ? 1 : -1;
        int solidBetween = 0;
        for (int dist = 1; dist <= MAX_ELEVATOR_RANGE; dist++) {
            int ty = elevY + dir * dist;
            if (ty < 1 || ty > 253) {
                break;
            }
            if (column.isElevator(ty)) {
                if (dist >= 2
                        && column.getMeta(ty) == baseMeta
                        && column.isPassableHeadspace(ty + 1)
                        && column.isPassableHeadspace(ty + 2)) {
                    return ty;
                }
                solidBetween++;
                if (solidBetween > MAX_ELEVATOR_SOLID_BLOCKS) {
                    break;
                }
                continue;
            }
            if (column.isSolidObstruction(ty)) {
                solidBetween++;
                if (solidBetween > MAX_ELEVATOR_SOLID_BLOCKS) {
                    break;
                }
            }
        }
        return -1;
    }

    /**
     * 对 GTNH 2.9.0 各模组的胸甲/背戴飞行装备进行分类（Adventure Backpack 直升机背包、
     * GraviSuite 高级喷气背包/高级纳米胸甲/重力胸甲、IC2 量子套/纳米套/喷气背包）。
     */
    public static ChestFlightState classifyFlightDescriptor(String combinedLower,
                                                            boolean hasNbt,
                                                            boolean nbtIsFlyActive,
                                                            boolean nbtHoverActive,
                                                            boolean nbtIc2Jetpack,
                                                            boolean nbtIc2Hover,
                                                            int copterStatus,
                                                            int copterFuel,
                                                            double electricCharge,
                                                            boolean inWater,
                                                            boolean creativeMode) {
        return classifyFlightDescriptorInternal(combinedLower, hasNbt, nbtIsFlyActive, nbtHoverActive,
                nbtIc2Jetpack, nbtIc2Hover, copterStatus, copterFuel, electricCharge, inWater, creativeMode, null);
    }

    /**
     * 接收实时 {@code allowFlying} 能力状态的重载方法，确保类创造飞行胸甲装备
     * （{@code hoverharness}、{@code thaumostatic}、{@code angelring}、{@code wings}）在关闭或耗尽灵气/魔力/GP 时绝不误报飞行或免摔能力。
     */
    public static ChestFlightState classifyFlightDescriptor(String combinedLower,
                                                            boolean hasNbt,
                                                            boolean nbtIsFlyActive,
                                                            boolean nbtHoverActive,
                                                            boolean nbtIc2Jetpack,
                                                            boolean nbtIc2Hover,
                                                            int copterStatus,
                                                            int copterFuel,
                                                            double electricCharge,
                                                            boolean inWater,
                                                            boolean creativeMode,
                                                            boolean allowFlying) {
        return classifyFlightDescriptorInternal(combinedLower, hasNbt, nbtIsFlyActive, nbtHoverActive,
                nbtIc2Jetpack, nbtIc2Hover, copterStatus, copterFuel, electricCharge, inWater, creativeMode,
                Boolean.valueOf(allowFlying));
    }

    private static ChestFlightState classifyFlightDescriptorInternal(String combinedLower,
                                                                     boolean hasNbt,
                                                                     boolean nbtIsFlyActive,
                                                                     boolean nbtHoverActive,
                                                                     boolean nbtIc2Jetpack,
                                                                     boolean nbtIc2Hover,
                                                                     int copterStatus,
                                                                     int copterFuel,
                                                                     double electricCharge,
                                                                     boolean inWater,
                                                                     boolean creativeMode,
                                                                     Boolean allowFlyingState) {
        if (combinedLower == null || combinedLower.isEmpty()) {
            return new ChestFlightState(false, false, false, false);
        }
        // Adventure Backpack 直升机背包（CopterPack）与燃煤/蒸汽喷气背包
        if (combinedLower.contains("copter") || combinedLower.contains("helicopter")) {
            boolean active = !inWater && copterStatus != 0 && (copterFuel > 0 || creativeMode);
            return new ChestFlightState(active, false, true, copterStatus == 2);
        }
        if (combinedLower.contains("coaljetpack")) {
            boolean active = !inWater && copterStatus != 0 && (copterFuel > 0 || creativeMode);
            return new ChestFlightState(active, false, false, false);
        }
        // EMT 翅膀（羽毛/神秘/纳米/量子翅膀）仅支持跳跃滑翔，不具备垂直悬停飞行能力！
        if (combinedLower.contains("emt.item.armor.wings")
                || combinedLower.contains("featherwing")
                || combinedLower.contains("thaumiumreinforcedwing")
                || combinedLower.contains("nanowing")
                || combinedLower.contains("quantumwing")) {
            return new ChestFlightState(false, false, false, false);
        }
        // GraviSuite 重力胸甲（仅当 isFlyActive && EU >= 500 时赋予创造飞行；绝不能轻信 !hasNbt！）
        if (combinedLower.contains("gravichest") || combinedLower.contains("gravi_chest")) {
            boolean charged = creativeMode || electricCharge >= 500.0D;
            boolean active = charged && nbtIsFlyActive;
            return new ChestFlightState(active, true, false, nbtHoverActive);
        }
        // GraviSuite 高级喷气背包 / 高级纳米胸甲（继承自 ItemAdvancedJetPack，基于推力的飞行）
        if (combinedLower.contains("advnano") || combinedLower.contains("nanochest")
                || combinedLower.contains("advjetpack") || combinedLower.contains("advancedjetpack")
                || combinedLower.contains("advancednanochestplate")) {
            boolean charged = creativeMode || electricCharge >= 500.0D;
            boolean active = charged && nbtIsFlyActive;
            return new ChestFlightState(active, false, false, nbtHoverActive);
        }
        // GalaxySpace 宇航服喷气胸甲/喷气背包（需要真实电量 >= 100；绝不能轻信 !hasNbt！）
        if (combinedLower.contains("spacesuitjetplate") || combinedLower.contains("spacesuit_jetplate")
                || (combinedLower.contains("galaxyspace") && combinedLower.contains("jetpack"))) {
            boolean charged = creativeMode || electricCharge >= 100.0D;
            return new ChestFlightState(charged, false, false, false);
        }
        // IC2 量子胸甲（内置喷气背包，受 NBT "jetpack" 开关与 EU 电量共同控制）
        if (combinedLower.contains("quantum") && (combinedLower.contains("chest") || combinedLower.contains("body"))) {
            boolean charged = creativeMode || electricCharge >= 500.0D;
            boolean active = charged && nbtIc2Jetpack;
            return new ChestFlightState(active, false, false, nbtIc2Hover);
        }
        // 基础版 IC2 纳米胸甲没有飞行功能（只有上方的 GraviSuite 高级纳米胸甲才有！）
        if (combinedLower.contains("itemarmornano") && !combinedLower.contains("adv")) {
            return new ChestFlightState(false, false, false, false);
        }
        // IC2 / SimplyJetpacks / 通用喷气背包：对于 0 EU 未充电（!hasNbt）的物品绝不能宣称具备飞行或免摔能力！
        if (combinedLower.contains("jetpack")) {
            boolean isFluidJetpack = !combinedLower.contains("electric")
                    && (combinedLower.contains("biogas")
                            || combinedLower.contains("fuel")
                            || combinedLower.endsWith("itemarmorjetpack")
                            || combinedLower.contains(":itemarmorjetpack "));
            boolean charged = creativeMode || (isFluidJetpack ? copterFuel > 0 : electricCharge >= 200.0D);
            return new ChestFlightState(charged, false, false, nbtIc2Hover || nbtHoverActive);
        }
        // 类创造飞行物品（神秘悬浮甲、天使指环、翅膀）：提供实时 allowFlying 时受其门控约束！
        if (combinedLower.contains("hoverharness")
                || combinedLower.contains("thaumostatic")
                || combinedLower.contains("angelring")
                || combinedLower.contains("wings")) {
            boolean active = (allowFlyingState == null) ? true : (creativeMode || allowFlyingState.booleanValue());
            return new ChestFlightState(active, active, false, false);
        }
        return new ChestFlightState(false, false, false, false);
    }

    /**
     * 根据水平速度动态缩放路径点到达判定半径，防止高速护甲（如 0.65–0.90 格/tick 的量子护腿）
     * 在中间节点冲过头并来回震荡，同时在最终目标节点保持紧凑精准对准。
     */
    public static double computeArrivalRadius(double horizSpeed, boolean hasSpeedLeggings, boolean isFinalNode) {
        double speedScaled = Math.max(BASE_WAYPOINT_ARRIVAL_RADIUS, horizSpeed * 0.95 + 0.14);
        if (hasSpeedLeggings && !isFinalNode) {
            speedScaled = Math.max(speedScaled, 0.42);
        }
        double cap = isFinalNode ? 0.36 : 0.68;
        return Math.min(cap, speedScaled);
    }

    /**
     * 穿戴高速装备时，在急转弯（&gt;= 90&deg;）及终点制动段限制疾跑；
     * 而在直线正交段、对角线段及平缓的 45&deg; 八方向过渡段保持连续疾跑。
     */
    public static boolean shouldSprintSegment(PathResult path, int index, boolean hasSpeedLeggings) {
        if (path == null || index < 0 || index >= path.length() - 1) return false;
        BlockPos3 src = path.positions.get(index);
        BlockPos3 dst = path.positions.get(index + 1);
        if (dst.y != src.y) return false;
        int dirX = Integer.compare(dst.x, src.x);
        int dirZ = Integer.compare(dst.z, src.z);
        if (dirX == 0 && dirZ == 0) return false;
        if (!hasSpeedLeggings) {
            return true;
        }
        if (index + 3 >= path.length()) {
            return false;
        }
        int prevDx = dirX;
        int prevDz = dirZ;
        for (int k = index + 1; k <= index + 2; k++) {
            BlockPos3 a = path.positions.get(k);
            BlockPos3 b = path.positions.get(k + 1);
            if (b.y != a.y) return false;
            int stepDx = Integer.compare(b.x, a.x);
            int stepDz = Integer.compare(b.z, a.z);
            if (stepDx == 0 && stepDz == 0) return false;
            // 允许 0 度共线与 45 度八方向平缓过渡（dot > 0）；对 >= 90 度的急转弯（dot <= 0）限制疾跑
            if (prevDx * stepDx + prevDz * stepDz <= 0 || dirX * stepDx + dirZ * stepDz <= 0) {
                return false;
            }
            prevDx = stepDx;
            prevDz = stepDz;
        }
        return true;
    }

    /**
     * 若 {@code vertexIndex} 是存在高度变化或水平朝向转折 &gt;= 90&deg;（{@code dirA · dirB <= 0}）的内部路径顶点，则返回 true；
     * 此类顶点要求严格居中对齐，确保 0.30m 宽的玩家肩部不会刮碰转角柱。
     */
    public static boolean isSharpTurnAtVertex(PathResult path, int vertexIndex) {
        if (path == null || vertexIndex <= 0 || vertexIndex >= path.length() - 1) {
            return false;
        }
        BlockPos3 prev = path.positions.get(vertexIndex - 1);
        BlockPos3 cur = path.positions.get(vertexIndex);
        BlockPos3 next = path.positions.get(vertexIndex + 1);
        if (cur.y != prev.y || next.y != cur.y) {
            return true;
        }
        int dx1 = Integer.compare(cur.x, prev.x);
        int dz1 = Integer.compare(cur.z, prev.z);
        int dx2 = Integer.compare(next.x, cur.x);
        int dz2 = Integer.compare(next.z, cur.z);
        return (dx1 * dx2 + dz1 * dz2) <= 0;
    }

    /**
     * 计算步进段 {@code index -> index + 1} 的路径点到达半径，将 &gt;= 90&deg; 急转弯顶点的半径钳制在
     * {@link #BASE_WAYPOINT_ARRIVAL_RADIUS}（{@code <= 0.24m}）以内，防止高速移动时撞上墙角柱。
     */
    public static double computeSegmentArrivalRadius(PathResult path, int index, double horizSpeed, boolean hasSpeedLeggings) {
        boolean isFinalNode = (path == null) || (index + 1 >= path.length() - 1);
        double rad = computeArrivalRadius(horizSpeed, hasSpeedLeggings, isFinalNode);
        if (!isFinalNode && isSharpTurnAtVertex(path, index + 1)) {
            return Math.min(rad, BASE_WAYPOINT_ARRIVAL_RADIUS);
        }
        return rad;
    }

    /**
     * 返回从 {@code index} 出发允许前瞻跳过的最远路径下标（{@code <= index + 3}），
     * 且绝不跨越高度台阶或跳过 &gt;= 90&deg; 的急转弯顶点。
     */
    public static int maxSafeLookAheadIndex(PathResult path, int index) {
        if (path == null || index < 0 || index >= path.length() - 1) {
            return Math.max(0, index);
        }
        int maxIdx = index;
        int limit = Math.min(path.length() - 1, index + 3);
        for (int v = index + 1; v <= limit; v++) {
            if (path.positions.get(v).y != path.positions.get(v - 1).y) {
                break;
            }
            maxIdx = v;
            if (v < path.length() - 1 && isSharpTurnAtVertex(path, v)) {
                break;
            }
        }
        return maxIdx;
    }

    /**
     * 计算前瞻推进过程中可提前认领 {@code candidateIndex} 的水平判定半径，
     * 在急转弯处保持 {@code <= 0.24m} 的紧凑对齐，在终点节点保持 {@code <= 0.36m}。
     */
    public static double computeLookAheadRadiusForNode(PathResult path,
                                                       int currentIndex,
                                                       int candidateIndex,
                                                       double horizSpeed,
                                                       boolean hasSpeedLeggings) {
        if (path == null || candidateIndex >= path.length() - 1) {
            return computeArrivalRadius(horizSpeed, hasSpeedLeggings, true);
        }
        if (isSharpTurnAtVertex(path, candidateIndex)) {
            return BASE_WAYPOINT_ARRIVAL_RADIUS;
        }
        if (candidateIndex <= currentIndex + 1) {
            return computeSegmentArrivalRadius(path, currentIndex, horizSpeed, hasSpeedLeggings);
        }
        return Math.max(0.40D, computeArrivalRadius(horizSpeed, hasSpeedLeggings, false) + 0.12D);
    }

    /**
     * 将原始 {@code boundingBox.minY} 转换为支撑面上方的逻辑可行走空气格 Y 坐标，
     * 对落地的下半砖/灵魂沙/箱子（{@code frac >= 0.48}）通过 {@code floor(feetY + 0.52)} 向上取整，
     * 确保 A* 绝不会把起点 {@code start} 放在实心下半砖内部！
     */
    public static int computeFeetBlockY(double feetY, boolean onGround) {
        double frac = feetY - Math.floor(feetY);
        if (onGround && frac >= 0.48D) {
            return (int) Math.floor(feetY + 0.52D);
        }
        return (int) Math.floor(feetY + 0.05D);
    }

    /**
     * 半砖高度已由 computeFeetBlockY 换算；同一脚底位置只能属于一层。
     */
    public static boolean isYMatchedForStep(double feetY, int feetBlockY, int dstY) {
        return feetBlockY == dstY;
    }

    /**
     * 供 {@code PathExecutor} 使用的纯跳跃判定逻辑：在真正的上行台阶（{@code dstY > srcY}）或深凹陷处起跳，
     * 但在下半砖（{@code feetY = dstY - 0.50, dstY == srcY}）或平地 2 格高墙前绝不乱跳！
     */
    public static boolean needsGroundJump(double rise, double stepHeight, boolean stairs,
                                          boolean collided, double horizontalDistanceSq) {
        // 楼梯迎坡面由原版自动迈步，从高的一侧撞上时才需要主动跳。
        return rise > stepHeight + 0.02D && (!stairs || collided)
                && (horizontalDistanceSq < 1.35D * 1.35D || collided);
    }

    public static boolean shouldJumpForStep(int srcY,
                                            int dstY,
                                            double feetY,
                                            boolean onGround,
                                            boolean inWater,
                                            boolean onLadder,
                                            boolean hasStepAssist,
                                            boolean nearFarmland,
                                            boolean isCollidedHorizontally,
                                            double horizDistSq) {
        boolean needAscend = ((dstY > srcY && dstY > feetY + 0.1D) || (dstY - feetY > 0.58D)) && !nearFarmland;
        if (needAscend) {
            if (onLadder || inWater) {
                return true;
            }
            return !hasStepAssist && onGround && (horizDistSq < 1.35D * 1.35D || isCollidedHorizontally);
        }
        return inWater;
    }

    /**
     * 供 {@code WalkAndOpenAction.WALKING} 使用的提前取消保护：防止疾跑刚踏入外圈 {@code 4.49m} 临界边缘时过早取消导航系统
     * （否则额外 1 tick 的惯性滑行又会滑出 {@code 4.50m} 触及范围）。
     */
    public static boolean canEarlyCancelWalkForOpen(double hitDistSq, double maxReach, double horizSpeed) {
        double safeMarginReach = Math.max(3.0D, maxReach - 0.35D);
        if (hitDistSq <= safeMarginReach * safeMarginReach) {
            return true;
        }
        double lowSpeedReach = Math.max(3.0D, maxReach - 0.08D);
        return horizSpeed <= 0.10D && hitDistSq <= lowSpeedReach * lowSpeedReach;
    }

    /** 仅影响已通过交互射线检查的候选位置。 */
    public static double flightVantageAdjustment(BlockPos3 candidate, BlockPos3 target, BlockPos3 feet,
                                                 boolean supported, boolean preferFlight) {
        if (supported) return 0;
        if (!preferFlight) return 6;
        // 飞行时以视线高度对准仓室。抵消沿地面选点的楼层代价，同时保留下一站可见性的奖励。
        return -Math.abs(candidate.y - feet.y) * 5.0 - 24.0 + 3.0 * Math.abs(candidate.y + 1 - target.y);
    }

    /** 奖励无需再迈步即可同时触及目标和下一站的共享视线位置。 */
    public static double scoreVantageCandidate(BlockPos3 cand,
                                               BlockPos3 target,
                                               BlockPos3 playerFeet,
                                               int exits,
                                               int termFaceDx,
                                               int termFaceDz,
                                               boolean hasTermFace,
                                               BlockPos3 nextTargetHint,
                                               boolean hasSharedLosToNext) {
        int dx = cand.x - target.x;
        int dy = cand.y - target.y;
        int dz = cand.z - target.z;
        boolean standingOnTarget = (cand.x == target.x && cand.z == target.z && cand.y == target.y + 1);
        double elevPenalty = (standingOnTarget ? 120.0D : 0.0D)
                + ((cand.y > target.y && playerFeet != null && cand.y != playerFeet.y) ? 10.0D : 0.0D)
                + (playerFeet != null ? Math.abs(cand.y - playerFeet.y) * 5.0D : 0.0D)
                + (exits == 0 ? 40.0D : (exits == 1 ? 3.0D : 0.0D));
        double faceBonus = 0.0D;
        if (hasTermFace) {
            int fx = target.x + termFaceDx;
            int fz = target.z + termFaceDz;
            if (cand.x == fx && cand.z == fz && cand.y == target.y) {
                faceBonus = -12.0D;
            } else if (dx * termFaceDx + dz * termFaceDz > 0) {
                faceBonus = -4.0D;
            }
        }
        double nextBonus = 0.0D;
        if (nextTargetHint != null && !nextTargetHint.equals(target)) {
            if (hasSharedLosToNext) {
                nextBonus -= 28.0D;
            }
            double distNext = Math.sqrt(Math.min(cand.distSq(nextTargetHint), 256.0D));
            nextBonus += distNext * 0.65D;
        }
        double playerDistTerm = playerFeet != null ? cand.distSq(playerFeet) * 0.12D : 0.0D;
        return (dx * dx + dy * dy + dz * dz) * 1.5D + playerDistTerm + elevPenalty + faceBonus + nextBonus;
    }

    /**
     * 在 {@code bestScore + 18.0} 分差范围内挑选第一梯队的视线站位（最多 {@code maxGoals} 个），
     * 供首轮尝试的 {@code Goals.composite(losGoals)} 使用，使 A* 优先锁定共享视线甜点位，
     * 并在存在平地站位时避开高处孤立的机器顶面。
     */
    public static java.util.List<BlockPos3> selectPrimaryCompositeVantages(java.util.List<BlockPos3> sortedCandidates,
                                                                           java.util.List<Double> sortedScores,
                                                                           int maxGoals) {
        if (sortedCandidates == null || sortedCandidates.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        int cap = Math.max(1, Math.min(maxGoals, sortedCandidates.size()));
        double bestScore = (sortedScores != null && !sortedScores.isEmpty()) ? sortedScores.get(0) : 0.0D;
        double cutoff = bestScore + 18.0D;
        java.util.List<BlockPos3> out = new java.util.ArrayList<>(cap);
        for (int i = 0; i < sortedCandidates.size() && out.size() < cap; i++) {
            double sc = (sortedScores != null && i < sortedScores.size()) ? sortedScores.get(i) : bestScore;
            if (i == 0 || sc <= cutoff) {
                out.add(sortedCandidates.get(i));
            }
        }
        return out;
    }

    /**
     * 将回绕偏航角 {@code targetWrappedYaw}（{@code [-180, 180]}）展开到围绕 {@code referenceContinuousYaw} 的最近连续分支上，
     * 使 Minecraft 1.7.10 {@code EntityRenderer} 中的插值 {@code prevRotationYaw + (rotationYaw - prevRotationYaw) * partialTicks}
     * 在跨越正北（{@code &plusmn;180&deg;}）时绝不会发生 360&deg; 甩头旋转。
     */
    public static float unwrapYawRelativeTo(float referenceContinuousYaw, float targetWrappedYaw) {
        float delta = (targetWrappedYaw - referenceContinuousYaw) % 360.0F;
        if (delta <= -180.0F) {
            delta += 360.0F;
        } else if (delta > 180.0F) {
            delta -= 360.0F;
        }
        return referenceContinuousYaw + delta;
    }

    /**
     * 行走期间用于平滑第一人称镜头旋转的阻尼连续角度步进（与精确物理移动偏航角 {@code overrideMoveYaw} 解耦），
     * 消除 20Hz 帧间顿挫以及 {@code deadbandDeg} 死区内的微小抖动。
     */
    public static float smoothWalkAngleStep(float currentContinuousAngle,
                                            float targetWrappedAngle,
                                            float blendFactor,
                                            float maxStepDeg,
                                            float deadbandDeg) {
        float unwrappedTarget = unwrapYawRelativeTo(currentContinuousAngle, targetWrappedAngle);
        float diff = unwrappedTarget - currentContinuousAngle;
        if (Math.abs(diff) <= deadbandDeg) {
            return currentContinuousAngle;
        }
        float step = diff * blendFactor;
        if (step > maxStepDeg) step = maxStepDeg;
        else if (step < -maxStepDeg) step = -maxStepDeg;
        return currentContinuousAngle + step;
    }

    /**
     * 沿 {@code path} 计算稳定的多节点前瞻视觉角度 {@code [yaw, pitch]}，使玩家镜头平顺望向走廊或对角线前方，
     * 而不会因脚下 0.25m 处的近距节点而左右猛甩 &plusmn;35&deg;。
     */
    public static float[] computeSmoothVisualLookAhead(PathResult path,
                                                       int index,
                                                       double playerX,
                                                       double feetY,
                                                       double playerZ) {
        if (path == null || path.positions == null || path.positions.isEmpty()) {
            return new float[] { 0.0F, 0.0F };
        }
        int lastIdx = path.positions.size() - 1;
        int maxIdx = Math.min(lastIdx, index + 4);
        double sumX = 0.0D;
        double sumY = 0.0D;
        double sumZ = 0.0D;
        double totalWeight = 0.0D;
        for (int i = Math.min(lastIdx, index + 1); i <= maxIdx; i++) {
            BlockPos3 p = path.positions.get(i);
            double px = p.x + 0.5D;
            double pz = p.z + 0.5D;
            double d = Math.hypot(px - playerX, pz - playerZ);
            // 对前方 1.2..4.0m 处的节点赋予最高权重，防止脚下（<0.4m）节点猛拽镜头
            double w = (i == lastIdx) ? Math.max(0.6D, d) : Math.max(0.15D, Math.min(2.5D, d));
            sumX += px * w;
            sumY += p.y * w;
            sumZ += pz * w;
            totalWeight += w;
        }
        double lookX = sumX / Math.max(1e-4D, totalWeight);
        double lookY = sumY / Math.max(1e-4D, totalWeight);
        double lookZ = sumZ / Math.max(1e-4D, totalWeight);
        double dx = lookX - playerX;
        double dz = lookZ - playerZ;
        double dy = lookY - feetY;
        double horiz = Math.hypot(dx, dz);
        float yaw = (horiz > 0.05D) ? (float) Math.toDegrees(Math.atan2(-dx, dz)) : 0.0F;
        float rawPitch = (horiz > 0.2D) ? (float) (-Math.toDegrees(Math.atan2(dy, horiz))) : 0.0F;
        float gentlePitch = Math.max(-14.0F, Math.min(14.0F, rawPitch * 0.30F));
        return new float[] { yaw, gentlePitch };
    }

    /**
     * 纯 Java 可无头测试的铁门 / IC2 防爆合金门（{@code BlockIC2Door}）红石机关识别与单双侧方向性通行策略（FIX-066）：
     * <ul>
     *   <li>同时识别门脚紧邻压力板、门框直连或附着墙体强充能的按钮（{@code BUTTON}）与拉杆（{@code LEVER}）；</li>
     *   <li>严格按进入方向 {@code (fromX, fromZ) -> (doorX, doorZ)} 校验当前一侧是否存在可踩踏压力板或未隔墙的可触及按钮/拉杆，
     *       杜绝仅外侧有压力板而内侧既无踏板又未点按钮时角色直接撞击闭合防爆门死锁；</li>
     *   <li>触发优先级固定为「脚下压力板（0 点击自动关门） &gt; 同侧按钮（脉冲自动回弹保超净间 10000 洁净度） &gt; 同侧拉杆」。</li>
     * </ul>
     */
    public static final class RedstoneDoorPolicy {
        /** 压力板碰撞垫有效范围仅 [0.0625..0.9375]，进门前必须将站位收敛至方块正中心 0.18m 半径内再穿门。 */
        public static final double PRESSURE_PLATE_CENTER_RADIUS = 0.18D;
        /** MC 1.7.10 门扇闭合时的薄门板厚度（3/16 = 0.1875 格）。 */
        public static final double DOOR_SLAB_THICKNESS = 0.1875D;
        /** 穿门后在出口完整格中心 (exitX+0.5, exitZ+0.5) 的出清判定半径（0.5 - 0.18 - 玩家半宽 0.30 = 0.02m 安全余量，确保碰撞箱 100% 脱离门框）。 */
        public static final double DOORWAY_EXIT_CLEAR_RADIUS = 0.18D;

        public enum TriggerKind {
            NONE,
            PRESSURE_PLATE,
            BUTTON,
            LEVER
        }

        private RedstoneDoorPolicy() {}

        /** 判断对角斜切移动 {@code (x,z) -> (x+dx, z+dz)} 是否涉及任何门或栅栏门格；凡穿门进出严禁对角切角，必须走正交轴线！ */
        public static boolean shouldForbidDiagonalNearDoor(boolean startIsDoor,
                                                           boolean destIsDoor,
                                                           boolean sideAIsDoor,
                                                           boolean sideBIsDoor) {
            return startIsDoor || destIsDoor || sideAIsDoor || sideBIsDoor;
        }

        /** 判断角色站在进门侧压力板格准备迈入尚未打开的铁门/防爆门时，是否应先向踏板正中心微调并驻留等待门扇打开后再直行穿门。 */
        public static boolean shouldHoldOnPlateUntilDoorOpens(boolean doorCurrentlyOpen,
                                                              boolean hasPlateOnApproachTile,
                                                              int waitedTicksOnPlate,
                                                              int maxPlateWaitTicks) {
            return !doorCurrentlyOpen && hasPlateOnApproachTile && waitedTicksOnPlate < maxPlateWaitTicks;
        }

        /**
         * 根据 MC 1.7.10 {@code BlockDoor.func_150011_b} 下半门元数据低 2 位朝向（{@code lowerDoorMeta & 3}）与精确坐标，
         * 判定实体当前处于闭合 {@code 0.1875} 薄门板的哪一侧（返回指向实体所在无遮挡侧的正交单位向量 {@code {sideX, sideZ}}）。
         * <p>
         * 典型夹心死区场景：门位于 {@code (360, 4, -278)} 且 {@code lowerDoorMeta & 3 == 0}（薄门板贴西侧 {@code x ∈ [360.0, 360.1875]}），
         * 当玩家站在门方块格内 {@code posX = 360.4875} 时，其碰撞箱 {@code [360.1875, 360.7875]} 实际位于薄门板东侧 {@code {+1, 0}}，
         * 此时仅允许退后重踩东侧 {@code (361, 4, -278)} 压力板或点击东侧按钮开门，严禁隔门去寻路西侧 {@code (359)} 机关！
         */
        public static int[] resolvePlayerSideOfClosedDoor(int doorX, int doorZ, int lowerDoorMeta,
                                                          double entityX, double entityZ) {
            int facing = lowerDoorMeta & 3;
            double halfSlab = DOOR_SLAB_THICKNESS * 0.5D; // 0.09375D
            switch (facing) {
                case 0: // 闭合薄门板贴西边缘 x ∈ [0.0, 0.1875]
                    return (entityX < doorX + halfSlab) ? new int[]{-1, 0} : new int[]{1, 0};
                case 1: // 闭合薄门板贴北边缘 z ∈ [0.0, 0.1875]
                    return (entityZ < doorZ + halfSlab) ? new int[]{0, -1} : new int[]{0, 1};
                case 2: // 闭合薄门板贴东边缘 x ∈ [0.8125, 1.0]
                    return (entityX <= doorX + 1.0D - halfSlab) ? new int[]{-1, 0} : new int[]{1, 0};
                case 3: // 闭合薄门板贴南边缘 z ∈ [0.8125, 1.0]
                default:
                    return (entityZ <= doorZ + 1.0D - halfSlab) ? new int[]{0, -1} : new int[]{0, 1};
            }
        }

        /** 判断从精确位置 {@code (playerX, playerZ)} 迈向目标格 {@code (targetX, targetZ)} 是否需要横穿当前闭合的 {@code 0.1875} 薄门板。 */
        public static boolean doesStepCrossClosedDoorSlab(int doorX, int doorZ, int lowerDoorMeta,
                                                          double playerX, double playerZ,
                                                          int targetX, int targetZ) {
            int[] playerSide = resolvePlayerSideOfClosedDoor(doorX, doorZ, lowerDoorMeta, playerX, playerZ);
            int[] targetSide = resolvePlayerSideOfClosedDoor(
                    doorX, doorZ, lowerDoorMeta, targetX + 0.5D, targetZ + 0.5D);
            return playerSide[0] != targetSide[0] || playerSide[1] != targetSide[1];
        }

        /** 根据 MC 1.7.10 按钮/拉杆的低 3 位元数据解析其附着并强充能的实体墙面/地板/天花板方块坐标。 */
        public static int[] resolveAttachedAnchorBlock(int tx, int ty, int tz, TriggerKind kind, int meta) {
            int orient = meta & 7;
            if (kind == TriggerKind.BUTTON) {
                switch (orient) {
                    case 1: return new int[]{tx - 1, ty, tz};
                    case 2: return new int[]{tx + 1, ty, tz};
                    case 3: return new int[]{tx, ty, tz - 1};
                    case 4: return new int[]{tx, ty, tz + 1};
                    default: return new int[]{tx, ty, tz};
                }
            }
            if (kind == TriggerKind.LEVER) {
                switch (orient) {
                    case 1: return new int[]{tx - 1, ty, tz};
                    case 2: return new int[]{tx + 1, ty, tz};
                    case 3: return new int[]{tx, ty, tz - 1};
                    case 4: return new int[]{tx, ty, tz + 1};
                    case 5:
                    case 6: return new int[]{tx, ty - 1, tz};
                    case 0:
                    case 7: return new int[]{tx, ty + 1, tz};
                    default: return new int[]{tx, ty, tz};
                }
            }
            return new int[]{tx, ty, tz};
        }

        /** 判断位于 {@code (tx, ty, tz)} 的红石机关在激活时能否在红石拓扑上充能打开双格门 {@code (doorX, doorBaseY..doorBaseY+1, doorZ)}。 */
        public static boolean canTriggerPowerDoor(int doorX, int doorBaseY, int doorZ,
                                                  int tx, int ty, int tz,
                                                  TriggerKind kind, int meta) {
            if (kind == null || kind == TriggerKind.NONE) {
                return false;
            }
            if (kind == TriggerKind.PRESSURE_PLATE) {
                return ty == doorBaseY && (Math.abs(tx - doorX) + Math.abs(tz - doorZ) == 1);
            }
            if (isSixAdjacentToDoor(doorX, doorBaseY, doorZ, tx, ty, tz)) {
                return true;
            }
            int[] anchor = resolveAttachedAnchorBlock(tx, ty, tz, kind, meta);
            return isSixAdjacentToDoor(doorX, doorBaseY, doorZ, anchor[0], anchor[1], anchor[2]);
        }

        private static boolean isSixAdjacentToDoor(int doorX, int doorBaseY, int doorZ, int x, int y, int z) {
            int horiz = Math.abs(x - doorX) + Math.abs(z - doorZ);
            int dy0 = Math.abs(y - doorBaseY);
            int dy1 = Math.abs(y - (doorBaseY + 1));
            return (horiz + dy0 == 1) || (horiz + dy1 == 1);
        }

        /**
         * 判断玩家从本侧立足格 {@code (fromX, fromY, fromZ)} 迈向闭合铁门/防爆门 {@code (doorX, doorBaseY, doorZ)} 时，
         * 能否在门尚未打开前直接踩到或无隔墙触及位于 {@code (tx, ty, tz)} 的红石机关。
         */
        public static boolean isTriggerAccessibleFromApproachSide(int doorX, int doorBaseY, int doorZ,
                                                                  int fromX, int fromY, int fromZ,
                                                                  int tx, int ty, int tz,
                                                                  TriggerKind kind, int meta) {
            if (!canTriggerPowerDoor(doorX, doorBaseY, doorZ, tx, ty, tz, kind, meta)) {
                return false;
            }
            int stepOx = fromX - doorX;
            int stepOz = fromZ - doorZ;
            if (kind == TriggerKind.PRESSURE_PLATE) {
                if (stepOx == 0 && stepOz == 0) {
                    return false;
                }
                return tx == fromX && tz == fromZ && Math.abs(fromY - doorBaseY) <= 1;
            }
            if (Math.abs(stepOx) + Math.abs(stepOz) == 1) {
                int sideDot = (tx - doorX) * stepOx + (tz - doorZ) * stepOz;
                return sideDot > 0 || (sideDot == 0 && tx == fromX && tz == fromZ);
            }
            return Math.abs(tx - fromX) <= 1 && Math.abs(tz - fromZ) <= 1 && Math.abs(ty - fromY) <= 2;
        }

        /** 计算同侧候选红石开门机关的优先级评分（越低越优先：压力板 &lt; 脉冲按钮 &lt; 常驻拉杆）。 */
        public static int triggerPriorityScore(TriggerKind kind, double distSqToSrc) {
            if (kind == TriggerKind.PRESSURE_PLATE) {
                return 0;
            }
            int distPenalty = (int) Math.round(Math.max(0.0D, distSqToSrc) * 10.0D);
            if (kind == TriggerKind.BUTTON) {
                return 100 + distPenalty;
            }
            if (kind == TriggerKind.LEVER) {
                return 500 + distPenalty;
            }
            return Integer.MAX_VALUE;
        }
    }
}
