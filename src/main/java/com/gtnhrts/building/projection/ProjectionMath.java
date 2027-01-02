package com.gtnhrts.building.projection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 零 Minecraft 依赖的纯几何、调度、镜头旋转与布局数学工具类，
 * 由 RTS 建造模式 Ctrl+鼠标旋转、虚影投影建造调度、GoalPlaceBlock 触及判定
 * 以及 GTNH Planner 整条产线阵列排布共同复用。
 */
public final class ProjectionMath {
    /**
     * 按住 Ctrl + 移动鼠标旋转镜头时的原始硬件鼠标增量缩放系数。
     * 与 CameraSensitivitySettings 默认旋转灵敏度 5.0 及 CameraMotionSolver 的 ROTATE_GAIN_X=0.24 协同标定，
     * 使默认转速约为 0.12 度/原始计数（比原版 Minecraft 的 0.15 度/计数略柔和，适配 800–1600+ DPI 鼠标）。
     */
    public static final float CTRL_MOUSE_RAW_SCALE = 0.10F;

    public enum Facing {
        UNKNOWN(0, 0),
        NORTH(0, -1),
        EAST(1, 0),
        SOUTH(0, 1),
        WEST(-1, 0);

        public final int dx;
        public final int dz;

        Facing(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }
    }

    private static final Facing[] CLOCKWISE = { Facing.NORTH, Facing.EAST, Facing.SOUTH, Facing.WEST };

    private ProjectionMath() {}

    /**
     * 按住 Ctrl + 移动鼠标时与帧率无关的原始鼠标增量转镜头旋转输入计算。
     * LWJGL 的 {@code Mouse.getDY()} 向上为正，而屏幕俯仰角向下为正，因此对 Y 分量取反。
     */
    public static float[] computeCtrlMouseRotationDelta(int rawDx, int rawDy, float sensitivityScale) {
        float scale = sensitivityScale * CTRL_MOUSE_RAW_SCALE;
        return new float[]{ rawDx * scale, -rawDy * scale };
    }

    /**
     * 将 RTS 建造模式下相对于镜头偏航角的 90 度旋转步数（0..3）
     * 转换为机器正面应当朝向的水平方向。
     */
    public static Facing facingFromRotateSteps(int rotateSteps, float cameraYawDeg) {
        int baseIdx = Math.floorMod(Math.round(cameraYawDeg / 90.0F), 4);
        int idx = Math.floorMod(baseIdx + rotateSteps, 4);
        return CLOCKWISE[idx];
    }

    /**
     * 返回放置朝向敏感方块（例如正面默认朝向放置玩家的格雷科技机器）时，
     * 能使其正面朝向 {@code desiredFacing} 所需的 Minecraft 玩家偏航角（度）。
     */
    public static float playerYawForMachineFacing(Facing desiredFacing) {
        if (desiredFacing == null) return 0.0F;
        switch (desiredFacing) {
            case NORTH: return 0.0F;
            case EAST:  return 90.0F;
            case SOUTH: return 180.0F;
            case WEST:  return -90.0F;
            default:    return 0.0F;
        }
    }

    public static Facing rotateClockwise(Facing dir, int quarterTurns) {
        int base = 0; // 若 dir 为 null 或 UNKNOWN，默认朝北（NORTH）
        if (dir != null && dir != Facing.UNKNOWN) {
            for (int i = 0; i < CLOCKWISE.length; i++) {
                if (CLOCKWISE[i] == dir) {
                    base = i;
                    break;
                }
            }
        }
        return CLOCKWISE[Math.floorMod(base + quarterTurns, 4)];
    }

    /** 零 MC 依赖的几何保护判定（Bug #90）：校验眼部与命中点是否准确击中 AE2 终端面板表面，而非正中央的玻璃线缆。 */
    public static boolean isValidAe2TerminalPanelHit(double eyeX, double eyeY, double eyeZ,
                                                     int bx, int by, int bz,
                                                     double hitX, double hitY, double hitZ,
                                                     int sideHit, int faceNx, int faceNy, int faceNz, int faceOrdinal) {
        double eyeDot = (eyeX - (bx + 0.5)) * faceNx + (eyeY - (by + 0.5)) * faceNy + (eyeZ - (bz + 0.5)) * faceNz;
        if (eyeDot <= 0.25) return false;
        double lx = hitX - bx;
        double ly = hitY - by;
        double lz = hitZ - bz;
        double hitDot = (lx - 0.5) * faceNx + (ly - 0.5) * faceNy + (lz - 0.5) * faceNz;
        return hitDot >= 0.25 || (sideHit == faceOrdinal && hitDot >= 0.20);
    }

    /** 供导航系统 {@code GoalPlaceBlock} 使用的纯触及距离与防重叠判定（Bug #12：允许站在地面触及 dy=-4..2 范围）。 */
    public static boolean isInPlaceGoal(int targetX, int targetY, int targetZ,
                                        int prefDx, int prefDz,
                                        int px, int py, int pz) {
        int dx = px - targetX;
        int dy = py - targetY;
        int dz = pz - targetZ;
        // 玩家脚部或头部必须严格处于目标方块碰撞箱之外
        if (dx == 0 && dz == 0 && (dy == 0 || dy == -1)) {
            return false;
        }
        if (dy < -4 || dy > 2) {
            return false;
        }
        // 眼部到目标中心的距离检查（玩家眼高 py + 1.62；原版触及约 4.5 格，留出余量取 4.0 格 -> 平方 16.0）
        double eyeDy = (py + 1.62) - (targetY + 0.5);
        double eyeDistSq = dx * dx + eyeDy * eyeDy + dz * dz;
        if (eyeDistSq < 0.75 || eyeDistSq > 16.0) {
            return false;
        }
        if (prefDx != 0 || prefDz != 0) {
            int dot = dx * prefDx + dz * prefDz;
            if (dot <= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 纯无头检查：在玩家当前站姿下能否直接原地放置目标方块
     * （要求玩家 0.6x1.8 AABB 不与 {@code target} 重叠、视线无遮挡且在触及距离内）。
     */
    public static boolean canPlaceImmediatelyInPlace(double playerX, double playerFeetY, double playerZ,
                                                     double eyeHeight,
                                                     int targetX, int targetY, int targetZ,
                                                     double hitX, double hitY, double hitZ,
                                                     double maxReach,
                                                     boolean hasUnobstructedLos) {
        if (!hasUnobstructedLos || maxReach <= 0.0) {
            return false;
        }
        // 玩家 0.6 x 1.8 的 AABB 碰撞箱绝不能与目标格 [target, target + 1] 相交
        boolean overlapsX = (playerX + 0.3D > targetX) && (playerX - 0.3D < targetX + 1.0D);
        boolean overlapsY = (playerFeetY + 1.8D > targetY) && (playerFeetY < targetY + 1.0D);
        boolean overlapsZ = (playerZ + 0.3D > targetZ) && (playerZ - 0.3D < targetZ + 1.0D);
        if (overlapsX && overlapsY && overlapsZ) {
            return false;
        }
        double eyeY = playerFeetY + eyeHeight;
        double dx = hitX - playerX;
        double dy = hitY - eyeY;
        double dz = hitZ - playerZ;
        return (dx * dx + dy * dy + dz * dz) <= maxReach * maxReach;
    }

    /**
     * 零 Minecraft 依赖的多方块空腔防自封（Anti-Entombment）与由内向外建造窗口策略（[FIX-006]）。
     *
     * <p>解决空心 {@code 3x3x3} / {@code 3x4x3} / {@code 5x4x5} 多方块（焦炉、砖高炉、工业高炉、真空冷冻机、热解炉、蒸馏塔等）
     * 逐层虚影投影建造时的两大核心几何问题：</p>
     * <ol>
     *   <li><b>未来实心障碍逃生路径校验</b>：将当前世界实心方块与所有待建虚影投影统一视为未来不可穿过障碍，
     *       通过有界三维可行走 BFS 检验候选站位点 {@code (sx, sy, sz)} 是否仍保有通向投影包围盒外部的合法生存走位出口；
     *       彻底禁止将空心中心（如 {@code (312, 5, -279)}）或无门封闭腔体选为放置站位。</li>
     *   <li><b>同层由内向外 + 顶盖观察窗延迟封口</b>：同层优先放置水平内部方块（如底层中心 {@code (312, 4, -279)}），
     *       并对悬于空心腔体上方的顶盖中心块（如 {@code (312, 6, -279)}）自动暂缓一侧正交外墙立柱作为地面视线观察窗，
     *       待顶盖中心从外部地面零搭架放置完成后再封上该立柱。</li>
     * </ol>
     */
    public static final class EnclosureSafetyPolicy {
        /** 逃生可行走 BFS 最大展开节点上限：达到该阈值说明已连通开阔外部空间，必非封闭空腔。 */
        private static final int MAX_ESCAPE_BFS_NODES = 512;
        /** 四个水平正交方向偏移（北、南、西、东）。 */
        private static final int[][] CARDINAL_XZ = {
                {0, -1}, {0, 1}, {-1, 0}, {1, 0}
        };

        private EnclosureSafetyPolicy() {}

        /** 将三维方块整数坐标无损打包为 64 位长整型（X/Z 各 26 位有符号，Y 12 位有符号）。 */
        public static long packPos(int x, int y, int z) {
            return (((long) x & 0x3FFFFFFL) << 38)
                    | (((long) z & 0x3FFFFFFL) << 12)
                    | ((long) y & 0xFFFL);
        }

        /** 从 64 位打包值还原带符号扩展的 26 位整数 X 坐标。 */
        public static int unpackX(long packed) {
            int raw = (int) (packed >>> 38);
            return (raw << 6) >> 6;
        }

        /** 从 64 位打包值还原带符号扩展的 26 位整数 Z 坐标。 */
        public static int unpackZ(long packed) {
            int raw = (int) ((packed >>> 12) & 0x3FFFFFFL);
            return (raw << 6) >> 6;
        }

        /** 从 64 位打包值还原带符号扩展的 12 位整数 Y 坐标。 */
        public static int unpackY(long packed) {
            int raw = (int) (packed & 0xFFFL);
            return (raw << 20) >> 20;
        }

        /** 供无头测试与客户端世界视图统一接入的未来世界障碍/落脚面查询接口。 */
        public interface FutureObstacleQuery {
            /** 当 {@code (x, y, z)} 当前不可通行或属于待建虚影投影时返回 {@code true}。 */
            boolean isFutureSolid(int x, int y, int z);

            /** 当 {@code (x, y, z)} 在未来世界中可作为玩家脚下支撑面时返回 {@code true}。 */
            boolean isFutureFloor(int x, int y, int z);
        }

        /** 露天平台上方允许垂直飞出。将来要封顶的井和已经有顶的房间仍要找水平出口。 */
        public static boolean openAbove(int x, int feet, int z, int top, FutureObstacleQuery world) {
            if (top >= 254) return false;
            int until = Math.max(feet + 2, top + 2);
            for (int y = feet; y <= until; y++) if (world.isFutureSolid(x, y, z)) return false;
            return true;
        }

        /** 仅查询当前真实世界是否已存在实心不可替换方块。 */
        public interface CurrentSolidQuery {
            boolean isCurrentlySolid(int x, int y, int z);
        }

        /** 统计候选站位 {@code (sx, sy, sz)} 四个水平正交方向在未来世界（含待建投影）中被封死的方向数（0..4）。 */
        public static int countFutureBlockedHorizontalExits(int sx, int sy, int sz, FutureObstacleQuery world) {
            if (world == null) return 0;
            int blocked = 0;
            for (int[] d : CARDINAL_XZ) {
                int nx = sx + d[0];
                int nz = sz + d[1];
                boolean flatOpen = !world.isFutureSolid(nx, sy, nz)
                        && !world.isFutureSolid(nx, sy + 1, nz);
                boolean stepUpOpen = !world.isFutureSolid(sx, sy + 2, sz)
                        && world.isFutureFloor(nx, sy, nz)
                        && !world.isFutureSolid(nx, sy + 1, nz)
                        && !world.isFutureSolid(nx, sy + 2, nz);
                if (!flatOpen && !stepUpOpen) {
                    blocked++;
                }
            }
            return blocked;
        }

        /**
         * 校验玩家站在 {@code (sx, sy, sz)} 时，在所有待建虚影投影全部落成后的未来世界中，
         * 是否仍能不挖方块、不垫方块徒步走出投影水平包围盒 {@code [minProjX..maxProjX] x [minProjZ..maxProjZ]}。
         */
        public static boolean hasWalkableEscapeToExterior(int sx, int sy, int sz,
                                                          int minProjX, int minProjZ,
                                                          int maxProjX, int maxProjZ,
                                                          FutureObstacleQuery world) {
            if (world == null || minProjX > maxProjX || minProjZ > maxProjZ) {
                return true;
            }
            if (sx < minProjX || sx > maxProjX || sz < minProjZ || sz > maxProjZ) {
                return !world.isFutureSolid(sx, sy, sz) && !world.isFutureSolid(sx, sy + 1, sz);
            }

            java.util.Set<Long> visited = new java.util.HashSet<>(64);
            java.util.ArrayDeque<Long> queue = new java.util.ArrayDeque<>(32);
            long startKey = packPos(sx, sy, sz);
            visited.add(startKey);
            queue.add(startKey);

            while (!queue.isEmpty()) {
                if (visited.size() >= MAX_ESCAPE_BFS_NODES) {
                    return true; // 已连通足够广阔的开放地面，绝非封闭空腔陷阱
                }
                long cur = queue.poll();
                int cx = unpackX(cur);
                int cy = unpackY(cur);
                int cz = unpackZ(cur);

                for (int[] d : CARDINAL_XZ) {
                    int nx = cx + d[0];
                    int nz = cz + d[1];

                    // 1. 平走或安全下落（最多 3 格落差）
                    if (!world.isFutureSolid(nx, cy, nz) && !world.isFutureSolid(nx, cy + 1, nz)) {
                        int landY = Integer.MIN_VALUE;
                        if (world.isFutureFloor(nx, cy - 1, nz)) {
                            landY = cy;
                        } else {
                            for (int drop = 1; drop <= 3; drop++) {
                                int ty = cy - drop;
                                if (ty < 1 || world.isFutureSolid(nx, ty, nz)) {
                                    break;
                                }
                                if (world.isFutureFloor(nx, ty - 1, nz)) {
                                    landY = ty;
                                    break;
                                }
                            }
                        }
                        if (landY != Integer.MIN_VALUE) {
                            if (nx < minProjX || nx > maxProjX || nz < minProjZ || nz > maxProjZ) {
                                return true;
                            }
                            long nk = packPos(nx, landY, nz);
                            if (visited.add(nk)) {
                                queue.add(nk);
                            }
                        }
                    }

                    // 2. 合法 1 格跳上台阶（需头顶 cy+2 与目标上方 ny+1 均无阻挡）
                    int upY = cy + 1;
                    if (!world.isFutureSolid(cx, cy + 2, cz)
                            && world.isFutureFloor(nx, cy, nz)
                            && !world.isFutureSolid(nx, upY, nz)
                            && !world.isFutureSolid(nx, upY + 1, nz)) {
                        if (nx < minProjX || nx > maxProjX || nz < minProjZ || nz > maxProjZ) {
                            return true;
                        }
                        long uk = packPos(nx, upY, nz);
                        if (visited.add(uk)) {
                            queue.add(uk);
                        }
                    }
                }
            }
            return false;
        }

        /** 统计同一水平层 {@code y} 上已被世界实心方块或待建投影占据的正交邻居数（0..4），用于同层由内向外排序。 */
        public static int countOccupiedHorizontalNeighbors(int x, int y, int z,
                                                           java.util.Set<Long> pendingPacked,
                                                           CurrentSolidQuery currentWorld) {
            int count = 0;
            for (int[] d : CARDINAL_XZ) {
                int nx = x + d[0];
                int nz = z + d[1];
                boolean occ = (pendingPacked != null && pendingPacked.contains(packPos(nx, y, nz)))
                        || (currentWorld != null && currentWorld.isCurrentlySolid(nx, y, nz));
                if (occ) {
                    count++;
                }
            }
            return count;
        }

        /**
         * 识别所有悬于空心腔体上方的内部顶盖投影（例如 {@code 3x3x3} 焦炉的顶盖中心 {@code (312, 6, -279)}），
         * 并为每个内部顶盖挑选一列尚未放置的正交外墙窗口 {@code (rx+dx, ry-1, rz+dz)} 与 {@code (rx+dx, ry, rz+dz)} 暂缓放置，
         * 使玩家始终能从外部地面透过该窗口直接放置内部顶盖，随后再封口外墙。
         */
        public static java.util.Set<Long> computeDeferredAccessWindowPositions(java.util.Set<Long> pendingPacked,
                                                                               CurrentSolidQuery currentWorld,
                                                                               int playerFeetX,
                                                                               int playerFeetZ) {
            if (pendingPacked == null || pendingPacked.size() < 3) {
                return Collections.emptySet();
            }
            java.util.Set<Long> interiorCaps = new java.util.LinkedHashSet<>();
            for (Long keyObj : pendingPacked) {
                if (keyObj == null) continue;
                long key = keyObj.longValue();
                int rx = unpackX(key);
                int ry = unpackY(key);
                int rz = unpackZ(key);

                // 下方必须是空心腔体（既非当前世界实心方块，也非待建投影）
                long belowKey = packPos(rx, ry - 1, rz);
                if (pendingPacked.contains(belowKey)
                        || (currentWorld != null && currentWorld.isCurrentlySolid(rx, ry - 1, rz))) {
                    continue;
                }
                // 顶盖层自身及下方空腔层在四个水平正交方向必须全部被待建投影或实心块包围，确认为真正的封闭内部顶盖
                if (countOccupiedHorizontalNeighbors(rx, ry, rz, pendingPacked, currentWorld) < 4) {
                    continue;
                }
                if (countOccupiedHorizontalNeighbors(rx, ry - 1, rz, pendingPacked, currentWorld) < 4) {
                    continue;
                }
                interiorCaps.add(key);
            }
            if (interiorCaps.isEmpty()) {
                return Collections.emptySet();
            }

            java.util.Set<Long> deferred = new java.util.HashSet<>();
            for (Long capObj : interiorCaps) {
                long capKey = capObj.longValue();
                int rx = unpackX(capKey);
                int ry = unpackY(capKey);
                int rz = unpackZ(capKey);

                int bestDirIdx = -1;
                double bestDistSq = Double.POSITIVE_INFINITY;
                for (int di = 0; di < CARDINAL_XZ.length; di++) {
                    int dx = CARDINAL_XZ[di][0];
                    int dz = CARDINAL_XZ[di][1];
                    int wx = rx + dx;
                    int wz = rz + dz;
                    long lowerWinKey = packPos(wx, ry - 1, wz);
                    // 仅可暂缓尚未放置到世界中的待建下层窗口块，且绝不把另一块内部顶盖当作窗口
                    if (!pendingPacked.contains(lowerWinKey) || interiorCaps.contains(lowerWinKey)) {
                        continue;
                    }
                    // 窗口外侧一格必须通透，确保玩家能站在外侧地面透过窗口看到内部顶盖支撑面
                    int outX = rx + dx * 2;
                    int outZ = rz + dz * 2;
                    if (pendingPacked.contains(packPos(outX, ry - 1, outZ))
                            || (currentWorld != null && currentWorld.isCurrentlySolid(outX, ry - 1, outZ))) {
                        continue;
                    }
                    // 确保其余至少一个正交方向仍具备支撑能力，使内部顶盖 R 能获得水平依附面
                    boolean hasOtherSupportSide = false;
                    for (int si = 0; si < CARDINAL_XZ.length; si++) {
                        if (si == di) continue;
                        int sx = rx + CARDINAL_XZ[si][0];
                        int sz = rz + CARDINAL_XZ[si][1];
                        long sideRoof = packPos(sx, ry, sz);
                        long sideWall = packPos(sx, ry - 1, sz);
                        if (deferred.contains(sideRoof) || deferred.contains(sideWall)) {
                            continue;
                        }
                        boolean roofPresent = pendingPacked.contains(sideRoof)
                                || (currentWorld != null && currentWorld.isCurrentlySolid(sx, ry, sz));
                        boolean wallPresent = pendingPacked.contains(sideWall)
                                || (currentWorld != null && currentWorld.isCurrentlySolid(sx, ry - 1, sz));
                        if (roofPresent && wallPresent) {
                            hasOtherSupportSide = true;
                            break;
                        }
                    }
                    if (!hasOtherSupportSide) {
                        continue;
                    }
                    double dSq = (double) (outX - playerFeetX) * (outX - playerFeetX)
                            + (double) (outZ - playerFeetZ) * (outZ - playerFeetZ);
                    if (dSq < bestDistSq) {
                        bestDistSq = dSq;
                        bestDirIdx = di;
                    }
                }

                if (bestDirIdx >= 0) {
                    // 将距玩家最近一侧的下层外墙块（及同列待建上层檐口块）标记为暂缓封口观察窗
                    int wx = rx + CARDINAL_XZ[bestDirIdx][0];
                    int wz = rz + CARDINAL_XZ[bestDirIdx][1];
                    long lowK = packPos(wx, ry - 1, wz);
                    long highK = packPos(wx, ry, wz);
                    deferred.add(lowK);
                    if (pendingPacked.contains(highK) && !interiorCaps.contains(highK)) {
                        deferred.add(highK);
                    }
                }
            }
            return deferred;
        }
    }

    /** 用于确定性自底向上、由内向外且感知支撑面与防封口窗口的投影候选记录。 */
    public static final class BuildCandidate {
        public final int index;
        public final int y;
        public final boolean hasSupport;
        public final boolean inInventory;
        public final double distSq;
        public final boolean inPlaceReady;
        /** 是否为保留空心多方块内部顶盖放置视线而暂缓封口的外墙窗口投影。 */
        public final boolean deferredForInteriorAccess;
        /** 同层四向正交被包围度（0..4），驱动同高度由内向外施工。 */
        public final int interiorPriority;

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory, double distSq) {
            this(index, y, hasSupport, inInventory, distSq, false, false, 0);
        }

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory,
                              double distSq, boolean inPlaceReady) {
            this(index, y, hasSupport, inInventory, distSq, inPlaceReady, false, 0);
        }

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory,
                              double distSq, boolean inPlaceReady,
                              boolean deferredForInteriorAccess, int interiorPriority) {
            this.index = index;
            this.y = y;
            this.hasSupport = hasSupport;
            this.inInventory = inInventory;
            this.distSq = distSq;
            this.inPlaceReady = inPlaceReady;
            this.deferredForInteriorAccess = deferredForInteriorAccess;
            this.interiorPriority = interiorPriority;
        }
    }

    public static int selectNextCandidateIndex(List<BuildCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return -1;
        BuildCandidate best = null;
        for (BuildCandidate c : candidates) {
            if (best == null || isBetter(c, best)) {
                best = c;
            }
        }
        return best != null ? best.index : -1;
    }

    private static boolean isBetter(BuildCandidate a, BuildCandidate b) {
        if (a.hasSupport != b.hasSupport) return a.hasSupport;
        // 暂缓封口的观察窗立柱严格排在所有非暂缓投影之后，确保空心腔体上方的内部顶盖先从窗口外部放置完毕
        if (a.deferredForInteriorAccess != b.deferredForInteriorAccess) return !a.deferredForInteriorAccess;
        if (a.y != b.y) return a.y < b.y;
        if (a.inInventory != b.inInventory) return a.inInventory;
        // 同一水平层且背包均就绪时，优先放置四向邻居包围数更高的内部核心块（由内向外施工）
        if (a.interiorPriority != b.interiorPriority) return a.interiorPriority > b.interiorPriority;
        if (a.inPlaceReady != b.inPlaceReady) return a.inPlaceReady;
        return a.distSq < b.distSq;
    }

    /** 标准平板法（Slab Method）射线与 AABB 相交检测；命中时返回距离 t >= 0，未命中返回 -1。 */
    public static double intersectAabb(double ox, double oy, double oz,
                                       double dx, double dy, double dz,
                                       double minX, double minY, double minZ,
                                       double maxX, double maxY, double maxZ) {
        double tmin = 0.0;
        double tmax = Double.MAX_VALUE;

        if (Math.abs(dx) < 1e-9) {
            if (ox < minX || ox > maxX) return -1.0;
        } else {
            double inv = 1.0 / dx;
            double t1 = (minX - ox) * inv;
            double t2 = (maxX - ox) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return -1.0;
        }

        if (Math.abs(dy) < 1e-9) {
            if (oy < minY || oy > maxY) return -1.0;
        } else {
            double inv = 1.0 / dy;
            double t1 = (minY - oy) * inv;
            double t2 = (maxY - oy) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return -1.0;
        }

        if (Math.abs(dz) < 1e-9) {
            if (oz < minZ || oz > maxZ) return -1.0;
        } else {
            double inv = 1.0 / dz;
            double t1 = (minZ - oz) * inv;
            double t2 = (maxZ - oz) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return -1.0;
        }

        return tmin >= 0.0 ? tmin : -1.0;
    }

    /** 与 {@code MultiblockStructureExtractor.PureMath.rotateOffset} 一致的零分配绕 Y 轴顺时针旋转 X 分量计算。 */
    public static int rotateOffsetX(int dx, int dz, int rotSteps) {
        switch (Math.floorMod(rotSteps, 4)) {
            case 1: return -dz;
            case 2: return -dx;
            case 3: return dz;
            default: return dx;
        }
    }

    /** 与 {@code MultiblockStructureExtractor.PureMath.rotateOffset} 一致的零分配绕 Y 轴顺时针旋转 Z 分量计算。 */
    public static int rotateOffsetZ(int dx, int dz, int rotSteps) {
        switch (Math.floorMod(rotSteps, 4)) {
            case 1: return dx;
            case 2: return -dz;
            case 3: return -dx;
            default: return dz;
        }
    }

    /** 供无头产线排布与机器汇总计算使用的纯节点数量条目。 */
    public static final class GridSlotOffset {
        public final int sourceIndex;
        public final int dx;
        public final int dy;
        public final int dz;

        public GridSlotOffset(int sourceIndex, int dx, int dy, int dz) {
            this.sourceIndex = sourceIndex;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }
    }

    /** 用于整条产线一键印章式放置的纯可旋转网格布局。 */
    public static List<GridSlotOffset> computeRotatedGridOffsets(int[] countsPerNode,
                                                                 int spacing,
                                                                 int maxColumns,
                                                                 int quarterTurns) {
        if (countsPerNode == null || countsPerNode.length == 0) return Collections.emptyList();
        int step = Math.max(1, spacing);
        int cols = Math.max(1, maxColumns);
        int rot = Math.floorMod(quarterTurns, 4);

        List<GridSlotOffset> result = new ArrayList<>();
        int slotIdx = 0;
        for (int nodeIdx = 0; nodeIdx < countsPerNode.length; nodeIdx++) {
            int copies = Math.max(1, Math.min(64, countsPerNode[nodeIdx]));
            for (int c = 0; c < copies; c++) {
                int col = slotIdx % cols;
                int row = slotIdx / cols;
                int localX = col * step;
                int localZ = row * (step + 1);
                int rx = rotateOffsetX(localX, localZ, rot);
                int rz = rotateOffsetZ(localX, localZ, rot);
                result.add(new GridSlotOffset(nodeIdx, rx, 0, rz));
                slotIdx++;
            }
        }
        return result;
    }

    /** 用于跨流程图节点合并相同机器数量的纯按键累加聚合辅助方法。 */
    public static Map<String, Integer> aggregateCountsByKey(List<String> keys, int[] counts) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (keys == null || counts == null) return map;
        int n = Math.min(keys.size(), counts.length);
        for (int i = 0; i < n; i++) {
            String k = keys.get(i);
            if (k == null) continue;
            map.merge(k, Math.max(1, counts[i]), Integer::sum);
        }
        return map;
    }

    private static final double[] EMPTY_SEGMENTS = new double[0];

    /**
     * 零分配重载方法：将单个朝向面指示箭头的 18 个顶点坐标直接写入 {@code out18}。
     *
     * @return 当 {@code (nx, ny, nz)} 为合法正交法线时返回 {@code 18}，否则返回 {@code 0}。
     */
    public static int computeFacingFaceArrowSegments(int bx, int by, int bz,
                                                     int nx, int ny, int nz,
                                                     double[] out18) {
        if (out18 == null || out18.length < 18 || Math.abs(nx) + Math.abs(ny) + Math.abs(nz) != 1) {
            return 0;
        }
        double rx;
        double ry;
        double rz;
        if (ny == 0) {
            rx = -nz;
            ry = 0.0D;
            rz = nx;
        } else {
            rx = 1.0D;
            ry = 0.0D;
            rz = 0.0D;
        }

        double baseX = bx + 0.5D + nx * 0.51D;
        double baseY = by + 0.5D + ny * 0.51D;
        double baseZ = bz + 0.5D + nz * 0.51D;
        double tipX = baseX + nx * 0.28D;
        double tipY = baseY + ny * 0.28D;
        double tipZ = baseZ + nz * 0.28D;
        double wing1X = baseX + nx * 0.11D + rx * 0.13D;
        double wing1Y = baseY + ny * 0.11D + ry * 0.13D;
        double wing1Z = baseZ + nz * 0.11D + rz * 0.13D;
        double wing2X = baseX + nx * 0.11D - rx * 0.13D;
        double wing2Y = baseY + ny * 0.11D - ry * 0.13D;
        double wing2Z = baseZ + nz * 0.11D - rz * 0.13D;

        // 箭杆主轴
        out18[0] = baseX; out18[1] = baseY; out18[2] = baseZ;
        out18[3] = tipX;  out18[4] = tipY;  out18[5] = tipZ;
        // 左侧箭翼
        out18[6] = tipX;   out18[7] = tipY;   out18[8] = tipZ;
        out18[9] = wing1X; out18[10] = wing1Y; out18[11] = wing1Z;
        // 右侧箭翼
        out18[12] = tipX;   out18[13] = tipY;   out18[14] = tipZ;
        out18[15] = wing2X; out18[16] = wing2Y; out18[17] = wing2Z;
        return 18;
    }

    /**
     * 仅在虚影方块的 {@code facing} 朝向面上绘制的唯一方向指示箭头纯几何坐标
     * （不再在顶面重复绘制辅助箭头）。
     */
    public static double[] computeFacingFaceArrowSegments(int bx, int by, int bz, int nx, int ny, int nz) {
        if (Math.abs(nx) + Math.abs(ny) + Math.abs(nz) != 1) {
            return EMPTY_SEGMENTS;
        }
        double[] out = new double[18];
        computeFacingFaceArrowSegments(bx, by, bz, nx, ny, nz, out);
        return out;
    }

    /** 各 Builder3D 工具对应的纯无头可测试 3D 世界悬停/框选预览视觉模式。 */
    public enum ToolPreviewKind {
        NONE,
        PLACEMENT_CYAN,
        DEMOLISH_RED,
        BLUEPRINT_CAPTURE_BLUE,
        CULLING_AMBER,
        REGION_RESTORE_GREEN,
        REGION_REMOVE_RED,
        REGION_PASSIVE_ORANGE,
        REGION_LINE_PURPLE,
        REGION_WORK_AREA,
        WRENCH_GOLD,
        NAV_BLUE
    }

    /**
     * 解析当前活动 3D 建造工具对应的精确 3D 预览视觉模式。
     * 严格保证：
     * <ul>
     *   <li>在 {@code SINGLE}/{@code BOX} 模式下若快捷栏为空（{@code placementPreviewAllowed == false}） -&gt; {@link ToolPreviewKind#NONE}</li>
     *   <li>{@code DEMOLISH} 拆除工具 -&gt; {@link ToolPreviewKind#DEMOLISH_RED}（绝不显示青色框或朝向箭头）</li>
     *   <li>非放置类工具（{@code BLUEPRINT}/{@code CULLING}/{@code REGION}/{@code WRENCH}/{@code NAV}） -&gt; 绝不返回 {@link ToolPreviewKind#PLACEMENT_CYAN}</li>
     * </ul>
     */
    public static ToolPreviewKind resolveToolPreviewKind(String toolName,
                                                         boolean placementPreviewAllowed,
                                                         boolean blueprintCaptureActive,
                                                         String regionColorKind) {
        if (toolName == null || toolName.isEmpty()) {
            return ToolPreviewKind.NONE;
        }
        switch (toolName) {
            case "SINGLE":
            case "BOX":
                return placementPreviewAllowed ? ToolPreviewKind.PLACEMENT_CYAN : ToolPreviewKind.NONE;
            case "DEMOLISH":
                return ToolPreviewKind.DEMOLISH_RED;
            case "BLUEPRINT":
                return blueprintCaptureActive ? ToolPreviewKind.BLUEPRINT_CAPTURE_BLUE : ToolPreviewKind.NONE;
            case "CULLING":
                return ToolPreviewKind.CULLING_AMBER;
            case "REGION": {
                if ("remove".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_REMOVE_RED;
                if ("passive".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_PASSIVE_ORANGE;
                if ("line".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_LINE_PURPLE;
                if ("workArea".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_WORK_AREA;
                return ToolPreviewKind.REGION_RESTORE_GREEN;
            }
            case "WRENCH":
                return ToolPreviewKind.WRENCH_GOLD;
            case "NAV":
                return ToolPreviewKind.NAV_BLUE;
            default:
                return ToolPreviewKind.NONE;
        }
    }

    /** 仅当应当绘制黄色朝向面指示箭头时返回 true。 */
    public static boolean shouldRenderFacingArrow(ToolPreviewKind kind) {
        return kind == ToolPreviewKind.PLACEMENT_CYAN;
    }

    /** 仅当应当在光标旁绘制 3D 悬浮方块图标时返回 true。 */
    public static boolean shouldRenderCursorBlockPreview(boolean placementPreviewAllowed, boolean hasSelectedBlock) {
        return placementPreviewAllowed && hasSelectedBlock;
    }

    /** 返回指定 {@link ToolPreviewKind} 对应的归一化 {@code [r, g, b]} 颜色数组。 */
    public static float[] previewRgb(ToolPreviewKind kind) {
        if (kind == null) return new float[]{ 0.35F, 0.92F, 1.00F };
        switch (kind) {
            case PLACEMENT_CYAN:         return new float[]{ 0.35F, 0.92F, 1.00F };
            case DEMOLISH_RED:           return new float[]{ 0.98F, 0.18F, 0.18F };
            case BLUEPRINT_CAPTURE_BLUE: return new float[]{ 0.18F, 0.72F, 1.00F };
            case CULLING_AMBER:          return new float[]{ 1.00F, 0.62F, 0.14F };
            case REGION_RESTORE_GREEN: return new float[]{ 0.15F, 0.92F, 0.45F };
            case REGION_REMOVE_RED:   return new float[]{ 0.96F, 0.20F, 0.22F };
            case REGION_PASSIVE_ORANGE:  return new float[]{ 0.98F, 0.42F, 0.14F };
            case REGION_LINE_PURPLE:     return new float[]{ 0.56F, 0.38F, 1.00F };
            case REGION_WORK_AREA:       return new float[]{ 0.27F, 0.61F, 1.00F };
            case WRENCH_GOLD:            return new float[]{ 1.00F, 0.82F, 0.24F };
            case NAV_BLUE:               return new float[]{ 0.38F, 0.78F, 1.00F };
            case NONE:
            default:                     return new float[]{ 0.00F, 0.00F, 0.00F };
        }
    }
}
