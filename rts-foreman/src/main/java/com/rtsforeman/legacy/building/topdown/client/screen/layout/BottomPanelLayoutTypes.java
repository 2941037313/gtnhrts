package com.rtsforeman.legacy.building.topdown.client.screen.layout;

import java.util.Objects;

/**
 * 底部面板布局数据类型容器。
 * <p>
 * 聚合了共同定义底部面板几何尺寸与模式选择的面板布局参数和标签页枚举。
 */
public final class BottomPanelLayoutTypes {

    /**
     * 底部面板布局参数（不可变）。
     * <p>
     * 存储底部面板所有子区域预先计算的坐标与尺寸：排序按钮、分类面板、存储网格、
     * 合成面板、搜索框、翻页器、工具栏行及网格滚动区域。
     *
     * @param panelX        面板左边界 X
     * @param panelY        面板上边界 Y
     * @param panelW        面板宽度
     * @param panelH        面板高度
     * @param sortX         排序按钮 X
     * @param sortY         排序按钮 Y
     * @param craftDockX    合成停靠环左边界 X
     * @param craftDockY    合成停靠环上边界 Y
     * @param categoryX     分类面板 X
     * @param categoryY     分类面板 Y
     * @param categoryH     分类面板高度
     * @param storageX      存储区 X
     * @param storageY      存储区 Y
     * @param storageW      存储区宽度
     * @param craftPanelX   合成面板 X
     * @param mainStorageW  主存储区宽度
     * @param searchW       搜索框宽度
     * @param pagerX        翻页器 X
     * @param toolY         工具栏行 Y
     * @param gridY         存储网格 Y
     * @param gridH         存储网格高度
     * @param storageRows   可见存储行数
     * @param craftPanelY   合成面板 Y
     * @param craftPanelH   合成面板高度
     */
    public static final class BottomPanelLayout {
        private final int panelX, panelY, panelW, panelH;
        private final int sortX, sortY, craftDockX, craftDockY;
        private final int categoryX, categoryY, categoryH;
        private final int storageX, storageY, storageW, craftPanelX;
        private final int mainStorageW, searchW, pagerX, toolY;
        private final int gridY, gridH, storageRows, craftPanelY, craftPanelH;

        public BottomPanelLayout(
                int panelX, int panelY, int panelW, int panelH,
                int sortX, int sortY, int craftDockX, int craftDockY,
                int categoryX, int categoryY, int categoryH,
                int storageX, int storageY, int storageW, int craftPanelX,
                int mainStorageW, int searchW, int pagerX, int toolY,
                int gridY, int gridH, int storageRows, int craftPanelY, int craftPanelH) {
            this.panelX = panelX; this.panelY = panelY; this.panelW = panelW; this.panelH = panelH;
            this.sortX = sortX; this.sortY = sortY;
            this.craftDockX = craftDockX; this.craftDockY = craftDockY;
            this.categoryX = categoryX; this.categoryY = categoryY; this.categoryH = categoryH;
            this.storageX = storageX; this.storageY = storageY; this.storageW = storageW;
            this.craftPanelX = craftPanelX; this.mainStorageW = mainStorageW;
            this.searchW = searchW; this.pagerX = pagerX; this.toolY = toolY;
            this.gridY = gridY; this.gridH = gridH; this.storageRows = storageRows;
            this.craftPanelY = craftPanelY; this.craftPanelH = craftPanelH;
        }

        public int panelX() { return panelX; }
        public int panelY() { return panelY; }
        public int panelW() { return panelW; }
        public int panelH() { return panelH; }
        public int sortX() { return sortX; }
        public int sortY() { return sortY; }
        public int craftDockX() { return craftDockX; }
        public int craftDockY() { return craftDockY; }
        public int categoryX() { return categoryX; }
        public int categoryY() { return categoryY; }
        public int categoryH() { return categoryH; }
        public int storageX() { return storageX; }
        public int storageY() { return storageY; }
        public int storageW() { return storageW; }
        public int craftPanelX() { return craftPanelX; }
        public int mainStorageW() { return mainStorageW; }
        public int searchW() { return searchW; }
        public int pagerX() { return pagerX; }
        public int toolY() { return toolY; }
        public int gridY() { return gridY; }
        public int gridH() { return gridH; }
        public int storageRows() { return storageRows; }
        public int craftPanelY() { return craftPanelY; }
        public int craftPanelH() { return craftPanelH; }

        /**
         * 判断给定鼠标坐标是否落在面板包围盒内。
         *
         * @param mouseX 当前鼠标 X 坐标
         * @param mouseY 当前鼠标 Y 坐标
         * @return 位于面板内部时返回 {@code true}
         */
        public boolean contains(double mouseX, double mouseY) {
            return mouseX >= this.panelX && mouseX < this.panelX + this.panelW
                    && mouseY >= this.panelY && mouseY < this.panelY + this.panelH;
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof BottomPanelLayout)) return false;
            BottomPanelLayout value = (BottomPanelLayout) other;
            return panelX == value.panelX && panelY == value.panelY
                    && panelW == value.panelW && panelH == value.panelH
                    && sortX == value.sortX && sortY == value.sortY
                    && craftDockX == value.craftDockX && craftDockY == value.craftDockY
                    && categoryX == value.categoryX && categoryY == value.categoryY
                    && categoryH == value.categoryH && storageX == value.storageX
                    && storageY == value.storageY && storageW == value.storageW
                    && craftPanelX == value.craftPanelX && mainStorageW == value.mainStorageW
                    && searchW == value.searchW && pagerX == value.pagerX && toolY == value.toolY
                    && gridY == value.gridY && gridH == value.gridH
                    && storageRows == value.storageRows
                    && craftPanelY == value.craftPanelY && craftPanelH == value.craftPanelH;
        }

        @Override public int hashCode() {
            return Objects.hash(panelX, panelY, panelW, panelH, sortX, sortY,
                    craftDockX, craftDockY, categoryX, categoryY, categoryH,
                    storageX, storageY, storageW, craftPanelX, mainStorageW,
                    searchW, pagerX, toolY, gridY, gridH, storageRows,
                    craftPanelY, craftPanelH);
        }

        @Override public String toString() {
            return "BottomPanelLayout[panelX=" + panelX + ", panelY=" + panelY
                    + ", panelW=" + panelW + ", panelH=" + panelH
                    + ", sortX=" + sortX + ", sortY=" + sortY
                    + ", craftDockX=" + craftDockX + ", craftDockY=" + craftDockY
                    + ", categoryX=" + categoryX + ", categoryY=" + categoryY
                    + ", categoryH=" + categoryH + ", storageX=" + storageX
                    + ", storageY=" + storageY + ", storageW=" + storageW
                    + ", craftPanelX=" + craftPanelX + ", mainStorageW=" + mainStorageW
                    + ", searchW=" + searchW + ", pagerX=" + pagerX
                    + ", toolY=" + toolY + ", gridY=" + gridY
                    + ", gridH=" + gridH + ", storageRows=" + storageRows
                    + ", craftPanelY=" + craftPanelY + ", craftPanelH=" + craftPanelH + ']';
        }

    }

    /**
     * 底部面板标签页选择枚举。
     * <p>
     * 决定显示哪个子面板：创造物品选择器（{@link #CREATIVE}）、
     * 物品存储浏览器（{@link #STORAGE}）或蓝图库（{@link #BLUEPRINTS}）。
     */
    public enum BottomPanelTab {
        CREATIVE,
        STORAGE,
        BLUEPRINTS
    }

    private BottomPanelLayoutTypes() {}
}
