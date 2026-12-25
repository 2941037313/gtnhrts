package com.gtnhrts.world;

/** 水平范围按玩家所在区块对齐。算术右移在负坐标也与 Minecraft 的区块编号一致。 */
public enum WorkRange {
    THREE(3), FIVE(5), SEVEN(7), NINE(9);

    public static final WorkRange DEFAULT = NINE;
    public final int side;

    WorkRange(int side) {
        this.side = side;
    }

    public static WorkRange fromSaved(int side) {
        for (var range : values()) if (range.side == side) return range;
        return DEFAULT;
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
