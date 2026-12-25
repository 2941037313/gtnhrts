package com.gtnhrts.world;

/** 水平范围按玩家所在区块对齐。算术右移在负坐标也与 Minecraft 的区块编号一致。 */
public enum WorkRange {
    THREE(3), FIVE(5), SEVEN(7);

    public final int side;

    WorkRange(int side) {
        this.side = side;
    }

    public static WorkRange fromSaved(int side) {
        return side == 7 ? SEVEN : side == 5 ? FIVE : THREE;
    }

    public boolean contains(BlockPos3 center, BlockPos3 pos) {
        return pos != null && (center == null || (Math.abs((pos.x >> 4) - (center.x >> 4)) <= side / 2
                && Math.abs((pos.z >> 4) - (center.z >> 4)) <= side / 2));
    }

    public int firstBlock(int coordinate) {
        return ((coordinate >> 4) - side / 2) << 4;
    }

    public int lastBlock(int coordinate) {
        return firstBlock(coordinate) + side * 16 - 1;
    }

    public String dimensions() {
        return side + "×" + side;
    }

    public String blockDimensions() {
        return side * 16 + "×" + side * 16;
    }
}
