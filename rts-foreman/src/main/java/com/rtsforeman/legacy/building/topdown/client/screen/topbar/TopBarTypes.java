package com.rtsforeman.legacy.building.topdown.client.screen.topbar;


/**
 * 顶部栏数据类型容器。
 * <p>
 * 聚合了由 {@link TopBarPanel}、{@link TopBarIconRenderer}、
 * {@link com.rtsforeman.legacy.building.topdown.client.screen.BuilderScreen} 以及
 * {@link com.rtsforeman.legacy.building.topdown.client.screen.guide.GuidePanel 指南系统} 共同使用的按钮标识枚举与布局参数记录。
 * <p>
 * <b>合并原因：</b>{@link TopBarButtonLayout} 直接引用了 {@link TopBarButtonId}，
 * 且每个调用处均需从同一包中同时导入这两个类型；合并在同一文件中可在不影响清晰度的前提下减少文件数量。
 */
public final class TopBarTypes {

    /**
     * 顶部栏按钮标识枚举。
     * <p>
     * 定义顶部栏中所有可能的按钮类型，用于布局构建、图标渲染分发以及点击事件路由。
     */
    public enum TopBarButtonId {
        INTERACT,
        LINK,
        FUNNEL,
        ROTATE,
        QUICK_BUILD,
        CHUNK_VIEW,
        RANGE_CULLING,
        GEAR,
        SENSITIVITY,
        AUTO_STORE,
        SHAPE,
        SHAPE_ROTATE,
        GUIDE,
        DEVELOPER,
        QUEST_DETECT
    }

    /**
     * 顶部栏单个按钮的布局参数（不可变）。
     * <p>
     * 定义单个顶部栏按钮的屏幕位置、宽度、文本标签与视觉激活状态。
     * 由 {@link TopBarPanel#buildTopBarButtonLayouts()} 生成并供其渲染和点击方法消费。
     *
     * @param id       按钮标识
     * @param x        按钮左边缘 X 坐标
     * @param width    按钮像素宽度
     * @param label    显示文本（纯图标按钮为空字符串）
     * @param iconOnly 绘制图标而非文本标签时为 {@code true}
     * @param active   按钮处于高亮激活（开启）状态时为 {@code true}
     */
    public static final class TopBarButtonLayout {
        private final TopBarButtonId id;
        private final int x;
        private final int width;
        private final String label;
        private final boolean iconOnly;
        private final boolean active;

        public TopBarButtonLayout(TopBarButtonId id, int x, int width, String label,
                                  boolean iconOnly, boolean active) {
            if (id == null) throw new IllegalArgumentException("id");
            this.id = id;
            this.x = x;
            this.width = width;
            this.label = label == null ? "" : label;
            this.iconOnly = iconOnly;
            this.active = active;
        }

        public TopBarButtonId id() { return id; }
        public int x() { return x; }
        public int width() { return width; }
        public String label() { return label; }
        public boolean iconOnly() { return iconOnly; }
        public boolean active() { return active; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof TopBarButtonLayout)) return false;
            TopBarButtonLayout that = (TopBarButtonLayout) other;
            return x == that.x && width == that.width && iconOnly == that.iconOnly
                    && active == that.active && id == that.id && label.equals(that.label);
        }

        @Override
        public int hashCode() {
            int result = id.hashCode();
            result = 31 * result + x;
            result = 31 * result + width;
            result = 31 * result + label.hashCode();
            result = 31 * result + (iconOnly ? 1 : 0);
            return 31 * result + (active ? 1 : 0);
        }

        @Override
        public String toString() {
            return "TopBarButtonLayout[id=" + id + ", x=" + x + ", width=" + width
                    + ", label=" + label + ", iconOnly=" + iconOnly + ", active=" + active + "]";
        }
    }

    private TopBarTypes() {}
}
