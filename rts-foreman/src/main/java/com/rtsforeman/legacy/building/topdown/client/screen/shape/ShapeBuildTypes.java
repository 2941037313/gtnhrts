package com.rtsforeman.legacy.building.topdown.client.screen.shape;

import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.BuildShape;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;

/**
 * 多步点击形状建造管线（直线、矩形、墙体、圆形、长方体）所用的数据类型容器。
 * <p>
 * 聚合了形状建造流程中紧密协作的三个类型：
 * <ul>
 *   <li>{@link Phase} —— 当前交互阶段枚举</li>
 *   <li>{@link Input} —— 用于几何计算的不可变输入参数</li>
 *   <li>{@link Session} —— 包含阶段与高度拖拽基准的完整会话状态</li>
 * </ul>
 * <p>
 * 此处所有类型均与 {@link ShapeGeometryUtil} 紧密配合使用。
 */
public final class ShapeBuildTypes {

    /**
     * 形状建造交互阶段。
     * <p>
     * 表示玩家通过连续点击定义几何形状时所处的当前阶段：
     * <ul>
     *   <li>{@link #NEED_SECOND_POINT} —— 已放置第一个锚点，等待点击第二个锚点</li>
     *   <li>{@link #NEED_THIRD_POINT} —— 已放置第二个锚点，等待鼠标拖拽高度输入（仅立方体模式）</li>
     *   <li>{@link #READY_CONFIRM} —— 所有锚点均已确定，等待最终确认放置</li>
     * </ul>
     */
    public enum Phase {
        NEED_SECOND_POINT,
        NEED_THIRD_POINT,
        READY_CONFIRM
    }

    /**
     * 形状建造输入参数（不可变）。
     * <p>
     * 包含计算一个形状全部方块坐标所需的参数：形状类型、参考平面朝向、
     * 放置朝向、两个锚点坐标，以及仅用于 {@code BOX} 形状的可选高度偏移量。
     *
     * @param shape           形状类型（LINE、SQUARE、WALL、CIRCLE、BOX）
     * @param planeFace       形状所在的参考平面法向
     * @param placementFace   方块放置所朝向的面
     * @param pointA          第一锚点（起始角点）
     * @param pointB          第二锚点（对角点 / 终点）
     * @param boxHeightOffset 以方块为单位的高度偏移量（仅 BOX 使用，其余形状为 0）
     */
    public static final class Input {
        private final BuildShape shape;
        private final EnumFacing planeFace;
        private final EnumFacing placementFace;
        private final BlockPos pointA;
        private final BlockPos pointB;
        private final int boxHeightOffset;
        private final boolean connectedLine;

        public Input(BuildShape shape, EnumFacing planeFace, EnumFacing placementFace,
                BlockPos pointA, BlockPos pointB, int boxHeightOffset, boolean connectedLine) {
            this.shape = shape;
            this.planeFace = planeFace;
            this.placementFace = placementFace;
            this.pointA = pointA;
            this.pointB = pointB;
            this.boxHeightOffset = boxHeightOffset;
            this.connectedLine = connectedLine;
        }

        public BuildShape shape() { return this.shape; }
        public EnumFacing planeFace() { return this.planeFace; }
        public EnumFacing placementFace() { return this.placementFace; }
        public BlockPos pointA() { return this.pointA; }
        public BlockPos pointB() { return this.pointB; }
        public int boxHeightOffset() { return this.boxHeightOffset; }
        public boolean connectedLine() { return this.connectedLine; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Input)) return false;
            Input that = (Input) other;
            return this.boxHeightOffset == that.boxHeightOffset && this.connectedLine == that.connectedLine
                    && java.util.Objects.equals(this.shape, that.shape)
                    && java.util.Objects.equals(this.planeFace, that.planeFace)
                    && java.util.Objects.equals(this.placementFace, that.placementFace)
                    && java.util.Objects.equals(this.pointA, that.pointA)
                    && java.util.Objects.equals(this.pointB, that.pointB);
        }

        @Override public int hashCode() {
            return java.util.Objects.hash(this.shape, this.planeFace, this.placementFace,
                    this.pointA, this.pointB, this.boxHeightOffset, this.connectedLine);
        }
    }

    /**
     * 形状建造会话状态（不可变，在 Input 概念基础上扩展）。
     * <p>
     * 跟踪一次正在进行的交互式形状建造完整状态，
     * 额外维护当前 {@link Phase}、高度偏移值以及用于鼠标拖拽调节高度的屏幕 Y 基准坐标。
     *
     * @param shape               形状类型
     * @param planeFace           参考平面朝向
     * @param placementFace       放置朝向
     * @param pointA              第一锚点
     * @param pointB              第二锚点（未放置前为 {@code null}）
     * @param phase               当前交互阶段
     * @param boxHeightOffset     以方块为单位的高度偏移量（仅 BOX 使用）
     * @param boxHeightMouseBaseY 开始拖拽高度时的屏幕 Y 坐标基准
     */
    public static final class Session {
        private final BuildShape shape;
        private final EnumFacing planeFace;
        private final EnumFacing placementFace;
        private final BlockPos pointA;
        private final BlockPos pointB;
        private final Phase phase;
        private final int boxHeightOffset;
        private final double boxHeightMouseBaseY;

        public Session(BuildShape shape, EnumFacing planeFace, EnumFacing placementFace,
                BlockPos pointA, BlockPos pointB, Phase phase, int boxHeightOffset,
                double boxHeightMouseBaseY) {
            this.shape = shape;
            this.planeFace = planeFace;
            this.placementFace = placementFace;
            this.pointA = pointA;
            this.pointB = pointB;
            this.phase = phase;
            this.boxHeightOffset = boxHeightOffset;
            this.boxHeightMouseBaseY = boxHeightMouseBaseY;
        }

        public BuildShape shape() { return this.shape; }
        public EnumFacing planeFace() { return this.planeFace; }
        public EnumFacing placementFace() { return this.placementFace; }
        public BlockPos pointA() { return this.pointA; }
        public BlockPos pointB() { return this.pointB; }
        public Phase phase() { return this.phase; }
        public int boxHeightOffset() { return this.boxHeightOffset; }
        public double boxHeightMouseBaseY() { return this.boxHeightMouseBaseY; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Session)) return false;
            Session that = (Session) other;
            return this.boxHeightOffset == that.boxHeightOffset
                    && Double.compare(this.boxHeightMouseBaseY, that.boxHeightMouseBaseY) == 0
                    && this.shape == that.shape && this.planeFace == that.planeFace
                    && this.placementFace == that.placementFace && this.phase == that.phase
                    && java.util.Objects.equals(this.pointA, that.pointA)
                    && java.util.Objects.equals(this.pointB, that.pointB);
        }

        @Override public int hashCode() {
            return java.util.Objects.hash(this.shape, this.planeFace, this.placementFace, this.pointA,
                    this.pointB, this.phase, this.boxHeightOffset, this.boxHeightMouseBaseY);
        }
    }



    private ShapeBuildTypes() {}
}
