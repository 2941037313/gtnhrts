package com.gtnhrts.projection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 零 Minecraft 依赖的纯几何、调度、镜头旋转与布局数学工具类，
 * 由 RTS 建造模式 Ctrl+鼠标旋转、虚影投影建造调度、Baritone GoalPlaceBlock 触及判定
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

    /** 供 Baritone {@code GoalPlaceBlock} 使用的纯触及距离与防重叠判定（Bug #12：允许站在地面触及 dy=-4..2 范围）。 */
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

    /** 用于确定性自底向上且感知支撑面建造排序的投影候选记录。 */
    public static final class BuildCandidate {
        public final int index;
        public final int y;
        public final boolean hasSupport;
        public final boolean inInventory;
        public final double distSq;
        public final boolean inPlaceReady;

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory, double distSq) {
            this(index, y, hasSupport, inInventory, distSq, false);
        }

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory,
                              double distSq, boolean inPlaceReady) {
            this.index = index;
            this.y = y;
            this.hasSupport = hasSupport;
            this.inInventory = inInventory;
            this.distSq = distSq;
            this.inPlaceReady = inPlaceReady;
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
        if (a.y != b.y) return a.y < b.y;
        if (a.inInventory != b.inInventory) return a.inInventory;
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
        REGION_WHITELIST_GREEN,
        REGION_BLACKLIST_RED,
        REGION_PASSIVE_ORANGE,
        REGION_LINE_PURPLE,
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
                if ("blacklist".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_BLACKLIST_RED;
                if ("passive".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_PASSIVE_ORANGE;
                if ("line".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_LINE_PURPLE;
                return ToolPreviewKind.REGION_WHITELIST_GREEN;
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
            case REGION_WHITELIST_GREEN: return new float[]{ 0.15F, 0.92F, 0.45F };
            case REGION_BLACKLIST_RED:   return new float[]{ 0.96F, 0.20F, 0.22F };
            case REGION_PASSIVE_ORANGE:  return new float[]{ 0.98F, 0.42F, 0.14F };
            case REGION_LINE_PURPLE:     return new float[]{ 0.56F, 0.38F, 1.00F };
            case WRENCH_GOLD:            return new float[]{ 1.00F, 0.82F, 0.24F };
            case NAV_BLUE:               return new float[]{ 0.38F, 0.78F, 1.00F };
            case NONE:
            default:                     return new float[]{ 0.00F, 0.00F, 0.00F };
        }
    }
}
