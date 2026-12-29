package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.building.projection.MultiblockStructureExtractor.BlockSpec;
import com.rtsforeman.legacy.building.projection.MultiblockStructureExtractor.MultiblockBlueprint;
import com.rtsforeman.legacy.building.projection.MultiblockStructureExtractor.PureMath;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * S3：多方块蓝图（控制器在 (0,0,0)、控制器朝 NORTH）的旋转 / 锚点 / 整机包围盒纯逻辑。
 *
 * <ul>
 *   <li>{@code y0} 仍是「整平后地表」，结构最低层落 {@code y0+1} → 控制器 {@code y = y0+1-minY}
 *       （{@code minY} 可为负：如真空冷冻机控制器不在底层）。</li>
 *   <li>旋转数学直接复用 {@link PureMath#rotateOffset}/{@link PureMath#rotateFacing}：
 *       rot 0=NORTH、1=EAST、2=SOUTH、3=WEST（绕 +Y 顺时针 90°×rot）。</li>
 *   <li>整机包围盒按「实际方块旋转后的 min/max」计算，而不是假设蓝图为完整长方体。</li>
 * </ul>
 */
public final class MultiblockPlacement {
    private MultiblockPlacement() {
    }

    /** S3 v1：蓝图方块数 / 整机 AABB 体积上限（防止超大结构拖垮每 tick 的选址/校验）。 */
    public static final int MAX_BLOCKS = 4096;
    public static final int MAX_VOLUME = 32768;

    /** 旋转后相对控制器的 XZ 包围盒（dy 不变）。 */
    public static final class Bounds {
        public final int minDx, maxDx, minDz, maxDz;

        public Bounds(int minDx, int maxDx, int minDz, int maxDz) {
            this.minDx = minDx;
            this.maxDx = maxDx;
            this.minDz = minDz;
            this.maxDz = maxDz;
        }

        public int sizeX() {
            return maxDx - minDx + 1;
        }

        public int sizeZ() {
            return maxDz - minDz + 1;
        }

        @Override
        public String toString() {
            return "Bounds[" + minDx + ".." + maxDx + ", " + minDz + ".." + maxDz + "]";
        }
    }

    /** 水平朝向 → 旋转步数：NORTH=0, EAST=1, SOUTH=2, WEST=3；UNKNOWN/其它 → 0。 */
    public static int rotationFor(ForgeDirection facing) {
        if (facing == null) return 0;
        switch (facing) {
            case EAST:
                return 1;
            case SOUTH:
                return 2;
            case WEST:
                return 3;
            case NORTH:
            default:
                return 0;
        }
    }

    public static ForgeDirection facingForRotation(int rotation) {
        int ordinal = PureMath.rotateFacing(ForgeDirection.NORTH.ordinal(), rotation);
        ForgeDirection facing = ForgeDirection.getOrientation(ordinal);
        return facing == null ? ForgeDirection.NORTH : facing;
    }

    public static boolean isHorizontal(ForgeDirection facing) {
        return facing == ForgeDirection.NORTH || facing == ForgeDirection.EAST
                || facing == ForgeDirection.SOUTH || facing == ForgeDirection.WEST;
    }

    /** 旋转后相对控制器的位移 {@code [dx, dy, dz]}。 */
    public static int[] rotatedOffset(BlockSpec spec, int rotation) {
        return PureMath.rotateOffset(spec.dx, spec.dy, spec.dz, rotation);
    }

    /** 蓝图 spec 在世界里的位置（给定控制器坐标与旋转）。 */
    public static BlockPos3 worldPos(BlockPos3 controller, BlockSpec spec, int rotation) {
        int[] o = rotatedOffset(spec, rotation);
        return new BlockPos3(controller.x + o[0], controller.y + o[1], controller.z + o[2]);
    }

    /** 控制器锚点 y = 整平后地表 y0 + 1 - 蓝图最低层 dy（minY 可为负）。 */
    public static int controllerY(int y0, MultiblockBlueprint bp) {
        return y0 + 1 - (bp == null ? 0 : bp.minY);
    }

    /** 旋转后蓝图相对控制器在 XZ 上的最小/最大偏移（遍历实际方块）。 */
    public static Bounds rotatedBounds(MultiblockBlueprint bp, int rotation) {
        if (bp == null || bp.blocks == null || bp.blocks.isEmpty()) return new Bounds(0, 0, 0, 0);
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockSpec spec : bp.blocks) {
            int[] o = rotatedOffset(spec, rotation);
            if (o[0] < minX) minX = o[0];
            if (o[0] > maxX) maxX = o[0];
            if (o[2] < minZ) minZ = o[2];
            if (o[2] > maxZ) maxZ = o[2];
        }
        return new Bounds(minX, maxX, minZ, maxZ);
    }

    /** 给定控制器坐标 + 旋转，整座结构（含内部空腔）的世界 AABB。 */
    public static AreaBox footprint(BlockPos3 controller, MultiblockBlueprint bp, int rotation) {
        Bounds b = rotatedBounds(bp, rotation);
        int minY = controller.y + bp.minY;
        int maxY = controller.y + bp.maxY;
        return new AreaBox(controller.x + b.minDx, minY, controller.z + b.minDz,
                controller.x + b.maxDx, maxY, controller.z + b.maxDz);
    }

    /** 给定控制器坐标 + 控制器朝向，整座结构的世界 AABB。 */
    public static AreaBox footprintOf(BlockPos3 controller, MultiblockBlueprint bp, ForgeDirection facing) {
        return footprint(controller, bp, rotationFor(facing));
    }

    /** S3 v1 大小上限；null = OK，否则是可直接展示的失败原因。 */
    public static String sizeProblem(MultiblockBlueprint bp) {
        if (bp == null || bp.blocks == null || bp.blocks.isEmpty()) {
            return RtsI18n.zhEn("结构蓝图为空（无法提取该控制器的结构）",
                    "The structure blueprint is empty (cannot extract this controller's structure)");
        }
        if (bp.blocks.size() > MAX_BLOCKS) {
            return RtsI18n.zhEnf("结构过大：%d 个方块（上限 %d）", "Structure too large: %d blocks (limit %d)",
                    bp.blocks.size(), MAX_BLOCKS);
        }
        long volume = (long) bp.sizeX * (long) bp.sizeY * (long) bp.sizeZ;
        if (volume > MAX_VOLUME) {
            return RtsI18n.zhEnf("结构包围盒过大：%d×%d×%d（上限 %d 格）",
                    "Structure bounding box too large: %d×%d×%d (limit %d cells)",
                    bp.sizeX, bp.sizeY, bp.sizeZ, MAX_VOLUME);
        }
        return null;
    }
}
