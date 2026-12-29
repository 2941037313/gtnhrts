package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Objects;

/**
 * 玩家指定的矩形 2D+Y CropsNH 农田区域（「杂交位置我自己定」）。
 *
 * <p>坐标高度约定：
 * <ul>
 *   <li>{@code y}：作物架与玩家站立脚部所在的 Y 层（{@code y..y+1} 空间会被清理为空气）。</li>
 *   <li>{@code y - 1}：土壤层（{@code minecraft:farmland} 耕地 + 最优湿润水坑）。</li>
 *   <li>{@code y - 2}：可选的底块环境层（如特殊 CropsNH 矿石/魔法作物所需的铁块、矿石或沙子）。</li>
 * </ul>
 * 自动农田建造器与 {@link CropsNhAutoController} 严格仅在玩家划定的边界内部作业，
 * 绝不修改或挖掘区域外的任何方块。</p>
 */
public final class CropsFarmZone {
    public final String id;
    public final String name;
    public final int minX;
    public final int maxX;
    /** 作物架 / 玩家脚部所在的 Y 层；土壤 / 耕地 / 水源位于 {@code y - 1}。 */
    public final int y;
    public final int minZ;
    public final int maxZ;
    /** 每格耕地下方 {@code y - 2} 处所需的可选底块（普通作物为 null）。 */
    public final ItemKey underSoilBlock;

    public CropsFarmZone(String id, String name, int x1, int z1, int x2, int z2, int cropY, ItemKey underSoilBlock) {
        this.id = Objects.requireNonNull(id, "id").trim();
        this.name = (name == null || name.trim().isEmpty()) ? this.id : name.trim();
        this.minX = Math.min(x1, x2);
        this.maxX = Math.max(x1, x2);
        this.y = cropY;
        this.minZ = Math.min(z1, z2);
        this.maxZ = Math.max(z1, z2);
        this.underSoilBlock = underSoilBlock;
    }

    /** 便捷工厂方法：以 {@code center} 为中心创建奇数边长（如 3x3、5x5、7x7、9x9）的正方形农田区域。 */
    public static CropsFarmZone centeredSquare(String id, String name, BlockPos3 center, int halfRadius, ItemKey underSoilBlock) {
        int r = Math.max(1, halfRadius);
        return new CropsFarmZone(id, name,
                center.x - r, center.z - r,
                center.x + r, center.z + r,
                center.y, underSoilBlock);
    }

    public int widthX() {
        return maxX - minX + 1;
    }

    public int lengthZ() {
        return maxZ - minZ + 1;
    }

    public int area() {
        return widthX() * lengthZ();
    }

    public int soilY() {
        return y - 1;
    }

    public int underSoilY() {
        return y - 2;
    }

    /** 合法的 CropsNH 杂交农田区域要求占地至少 3x3 且高度 Y >= 3。 */
    public boolean isValid() {
        return !id.isEmpty() && widthX() >= 3 && lengthZ() >= 3 && y >= 3 && y <= 250;
    }

    public BlockPos3 centerPos() {
        return new BlockPos3((minX + maxX) / 2, y, (minZ + maxZ) / 2);
    }

    public boolean containsXZ(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    public boolean containsCropPos(BlockPos3 pos) {
        return pos != null && pos.y == y && containsXZ(pos.x, pos.z);
    }

    public boolean containsSoilPos(BlockPos3 pos) {
        return pos != null && pos.y == soilY() && containsXZ(pos.x, pos.z);
    }

    @Override
    public String toString() {
        return name + " [" + minX + ".." + maxX + ", y=" + y + ", " + minZ + ".." + maxZ + "]"
                + " (" + widthX() + "x" + lengthZ() + ")"
                + (underSoilBlock != null ? (" under=" + underSoilBlock.canonicalKey()) : "");
    }
}
