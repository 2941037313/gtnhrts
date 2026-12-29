package com.rtsforeman.legacy.building.topdown.client.screen.shape;

import com.rtsforeman.legacy.building.topdown.client.screen.interaction.InteractionTypes;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;

import java.util.List;

/**
 * 被动形状相关数据记录的容器类。
 * <p>
 * 聚合在各组件之间传递的不可变数据载体：
 * <ul>
 *   <li>{@link GhostPreview} —— 形状放置期间作为世界内半透明预览显示的方块坐标列表</li>
 *   <li>{@link HistoryBatch} —— 单次形状放置操作的撤销记录</li>
 * </ul>
 * <p>
 * 这些记录仅承载数据，不包含任何行为逻辑。
 */
public final class ShapeDataRecords {

    /**
     * 形状建造的幽灵预览数据。
     * <p>
     * 保存需渲染为半透明预览的世界方块坐标列表，以及表示形状是否已定义完毕、
     * 等待玩家点击确认放置的状态标志。
     *
     * @param blocks       待高亮预览的方块坐标列表
     * @param readyConfirm 当形状已完整定义、等待确认点击放置时为 {@code true}
     */
    public static final class GhostPreview {
        private final List<BlockPos> blocks;
        private final boolean readyConfirm;
        private final boolean destructive;
        private final List<BlockPos> emptyBlocks;
        private final boolean chainDestroyPreview;
        private final boolean confirmedWorkArea;

        /** 空预览哨兵对象——无预览方块且未就绪。 */
        public static final GhostPreview EMPTY = new GhostPreview(java.util.Collections.emptyList(), false, false, java.util.Collections.emptyList(), false, false);

        public GhostPreview(List<BlockPos> blocks, boolean readyConfirm) {
            this(blocks, readyConfirm, false, java.util.Collections.emptyList(), false, false);
        }

        public GhostPreview(List<BlockPos> blocks, boolean readyConfirm, boolean destructive) {
            this(blocks, readyConfirm, destructive, java.util.Collections.emptyList(), false, false);
        }

        public GhostPreview(List<BlockPos> blocks, boolean readyConfirm, boolean destructive, List<BlockPos> emptyBlocks) {
            this(blocks, readyConfirm, destructive, emptyBlocks, false, false);
        }

        public GhostPreview(List<BlockPos> blocks, boolean readyConfirm, boolean destructive, List<BlockPos> emptyBlocks,
                boolean chainDestroyPreview) {
            this(blocks, readyConfirm, destructive, emptyBlocks, chainDestroyPreview, false);
        }

        public GhostPreview(List<BlockPos> blocks, boolean readyConfirm, boolean destructive,
                List<BlockPos> emptyBlocks, boolean chainDestroyPreview, boolean confirmedWorkArea) {
            this.blocks = blocks == null ? java.util.Collections.<BlockPos>emptyList() :
                    java.util.Collections.unmodifiableList(new java.util.ArrayList<BlockPos>(blocks));
            this.readyConfirm = readyConfirm;
            this.destructive = destructive;
            this.emptyBlocks = emptyBlocks == null ? java.util.Collections.<BlockPos>emptyList() :
                    java.util.Collections.unmodifiableList(new java.util.ArrayList<BlockPos>(emptyBlocks));
            this.chainDestroyPreview = chainDestroyPreview;
            this.confirmedWorkArea = confirmedWorkArea;
        }

        public List<BlockPos> blocks() { return this.blocks; }
        public boolean readyConfirm() { return this.readyConfirm; }
        public boolean destructive() { return this.destructive; }
        public List<BlockPos> emptyBlocks() { return this.emptyBlocks; }
        public boolean chainDestroyPreview() { return this.chainDestroyPreview; }
        public boolean confirmedWorkArea() { return this.confirmedWorkArea; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof GhostPreview)) return false;
            GhostPreview that = (GhostPreview) other;
            return this.readyConfirm == that.readyConfirm && this.destructive == that.destructive
                    && this.chainDestroyPreview == that.chainDestroyPreview
                    && this.confirmedWorkArea == that.confirmedWorkArea
                    && java.util.Objects.equals(this.blocks, that.blocks)
                    && java.util.Objects.equals(this.emptyBlocks, that.emptyBlocks);
        }
        @Override public int hashCode() { return java.util.Objects.hash(this.blocks, this.readyConfirm,
                this.destructive, this.emptyBlocks, this.chainDestroyPreview, this.confirmedWorkArea); }
    }

    /**
     * 用于形状撤销的历史记录批次。
     * <p>
     * 记录单次形状放置或拆除批次，以便通过 Ctrl+Z 逆向回滚；
     * 保存操作类型、物品/工具标识、目标朝向面以及所有受影响的方块坐标。
     *
     * @param replayKind    重放类型（置顶物品、工具栏槽位或破坏）
     * @param itemId        物品注册名（工具槽放置或破坏时为空字符串）
     * @param toolSlot      使用的快捷栏槽位（0-8，置顶物品时为 -1）
     * @param face          所有坐标放置或点击时所针对的方块面
     * @param positions     受影响的方块坐标列表
     * @param isDestructive 记录破坏操作时为 {@code true}（撤销即重新放置）；
     *                      记录放置操作时为 {@code false}（撤销即拆除）
     * @param blockStates   与 {@code positions} 一一对应的完整方块状态字符串（如 "minecraft:stone"），
     *                      未知方块时为空字符串
     */
    public static final class HistoryBatch {
        private final InteractionTypes.PlacementReplayKind replayKind;
        private final String itemId;
        private final int toolSlot;
        private final EnumFacing face;
        private final List<BlockPos> positions;
        private final boolean destructive;
        private final List<String> blockStates;

        public HistoryBatch(InteractionTypes.PlacementReplayKind replayKind, String itemId,
                int toolSlot, EnumFacing face, List<BlockPos> positions, boolean isDestructive,
                List<String> blockStates) {
            this.replayKind = replayKind;
            this.itemId = itemId;
            this.toolSlot = toolSlot;
            this.face = face;
            this.positions = positions;
            this.destructive = isDestructive;
            this.blockStates = blockStates;
        }

        public InteractionTypes.PlacementReplayKind replayKind() { return this.replayKind; }
        public String itemId() { return this.itemId; }
        public int toolSlot() { return this.toolSlot; }
        public EnumFacing face() { return this.face; }
        public List<BlockPos> positions() { return this.positions; }
        public boolean isDestructive() { return this.destructive; }
        public List<String> blockStates() { return this.blockStates; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof HistoryBatch)) return false;
            HistoryBatch that = (HistoryBatch) other;
            return this.toolSlot == that.toolSlot && this.destructive == that.destructive
                    && this.replayKind == that.replayKind && this.face == that.face
                    && java.util.Objects.equals(this.itemId, that.itemId)
                    && java.util.Objects.equals(this.positions, that.positions)
                    && java.util.Objects.equals(this.blockStates, that.blockStates);
        }
        @Override public int hashCode() { return java.util.Objects.hash(this.replayKind, this.itemId,
                this.toolSlot, this.face, this.positions, this.destructive, this.blockStates); }
    }

    private ShapeDataRecords() {}
}
