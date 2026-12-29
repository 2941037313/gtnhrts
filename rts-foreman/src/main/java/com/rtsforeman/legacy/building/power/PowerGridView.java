package com.rtsforeman.legacy.building.power;

/**
 * S4 P1：{@link MinecraftPowerGrid} 读取世界的只读抽象（把 Minecraft 依赖隔离在外，便于无头单测）。
 *
 * <p>只读：实现不得加载区块、不得改方块。未加载 / 高度外 / 查询失败一律返回 {@link Cell#UNLOADED}，
 * 由网格标成 {@code UNLOADED}（规划器会报 UNLOADED 而不是 NO_ROUTE）。</p>
 */
public interface PowerGridView {
    enum Cell {
        /** 区块未加载 / 高度外 / 查询失败：不可走，搜索碰到报 UNLOADED。 */
        UNLOADED,
        /** 空气：唯一可布线（OPEN）的格。 */
        AIR,
        /** 任意非空气、非线缆方块（机器/仓/控制器/管道/固体障碍）。 */
        DEVICE,
        /** 现有线缆，由本 mod 的 ticket 放置（P2 使用；P1 中与 OTHER_CABLE 一样按“已存在线缆”标邻接禁区）。 */
        OUR_CABLE,
        /** 其它网络 / 非本 ticket 的现有 GT 线缆。 */
        OTHER_CABLE,
        /**
         * S4 蒸汽：既有的 GT 流体管道（{@code MTEFluidPipe}，蒸汽网络或其它流体管网）。
         * 不可作为新管道格，且其 6-邻空气格是硬禁区（GT 流体会自动并网），见 {@link PowerGrid#HAZARD_FOREIGN_PIPE}。
         */
        OTHER_PIPE,
        /** 普通障碍方块（非 GT 机器、非线缆/流体管）。 */
        OBSTACLE
    }

    Cell cellAt(int x, int y, int z);

    /**
     * 该格方块的正面朝向（{@code ForgeDirection} ordinal 0..5；未知/无朝向返回 -1）。
     * 只用于给相邻 OPEN 格加软代价 {@link PowerGrid#COST_FRONT}，不影响可走性。
     */
    default int frontFacing(int x, int y, int z) {
        return -1;
    }
}
