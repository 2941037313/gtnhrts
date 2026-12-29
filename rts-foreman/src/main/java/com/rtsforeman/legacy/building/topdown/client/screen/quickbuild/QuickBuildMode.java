package com.rtsforeman.legacy.building.topdown.client.screen.quickbuild;

/**
 * 快速建造窗口面向玩家的模式枚举。
 *
 * <p>{@code BUILD} 保持原有的形状放置工作流；{@code DESTROY} 复用相同的形状与填充控件，
 * 但将世界点击路由至区域挖掘选区与批量拆除路径。</p>
 */
public enum QuickBuildMode {
    BUILD,
    DESTROY
}
