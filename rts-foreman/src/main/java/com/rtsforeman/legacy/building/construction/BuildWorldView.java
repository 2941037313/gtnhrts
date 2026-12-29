package com.rtsforeman.legacy.building.construction;

/**
 * 整平采样 / 选址所需的只读世界视图，把 Minecraft 世界依赖隔离在外，便于纯 Java 单测。
 *
 * <p>语义对齐现有投影/拆除链：{@link #isReplaceable} 包含空气（可直接放置）；{@link #isSolidSupport}
 * 沿用 {@code ProjectionManager} 的相邻支撑判定（非空气、非液体、非可替换）；{@link #isUnbreakable}
 * 对齐 {@code DemolitionManager.isDemolishableWorldBlock} 的不可破坏判定。</p>
 */
public interface BuildWorldView {

    /** 区块/坐标是否已加载且可查询；未加载的列整平采样一律跳过。 */
    boolean isLoaded(int x, int y, int z);

    boolean isAir(int x, int y, int z);

    boolean isLiquid(int x, int y, int z);

    /** 空气或可替换方块（草、花、雪层等），可直接放置设备；液体不算。 */
    boolean isReplaceable(int x, int y, int z);

    /** 非空气、非液体、可清除的覆盖物（可替换方块 + 植物/藤蔓/树叶/雪层）。 */
    boolean isClearableCover(int x, int y, int z);

    /** 实心支撑：非空气、非液体、不可替换（与投影链的支撑判定一致）。 */
    boolean isSolidSupport(int x, int y, int z);

    /** 不可安全破坏（基岩、工具无法破坏、世界高度外、未加载等）。 */
    boolean isUnbreakable(int x, int y, int z);

    boolean hasTileEntity(int x, int y, int z);

    /** 受保护/禁止改动：黑名单、专属产线、以及不满足机器工作区准入的位置。 */
    boolean isProtected(int x, int y, int z);

    /** 是否有玩家碰撞箱与 (x,y,z) 方块相交。 */
    boolean isPlayerAt(int x, int y, int z);
}
