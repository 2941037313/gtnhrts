package com.rtsforeman.legacy.building.topdown.client.screen.standalone;

import com.rtsforeman.legacy.building.topdown.common.RtsHistoryConstants;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelCraftDockLayout;
import com.rtsforeman.legacy.ui.kit.layout.RtsMainlineLayout;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

/**
 * BuilderScreen 使用的布局常量。
 * <p>
 * 集中定义所有与屏幕布局、面板尺寸及间距相关的常量，便于统一调整 UI 布局。
 */
public final class BuilderScreenConstants {

    // ======================== 顶部栏 ========================
    /** 顶部栏高度 */
    public static final int TOP_H = RtsMainlineLayout.TOP_H;
    /** 顶部栏按钮间距 */
    public static final int TOP_BUTTON_GAP = RtsMainlineLayout.TOP_BUTTON_GAP;
    /** 顶部栏按钮高度 */
    public static final int TOP_BUTTON_H = RtsMainlineLayout.TOP_BUTTON_H;
    /** 顶部栏按钮最小宽度 */
    public static final int MIN_TOP_BUTTON_W = 28;
    /** 模式按钮宽度 */
    public static final int TOP_MODE_BUTTON_W = RtsMainlineLayout.TOP_MODE_BUTTON_W;
    /** 图标按钮宽度 */
    public static final int TOP_ICON_BUTTON_W = RtsMainlineLayout.TOP_ICON_BUTTON_W;

    // ======================== 底部面板 ========================
    /** 底部面板默认高度 */
    public static final int DEFAULT_BOTTOM_H = RtsMainlineLayout.DEFAULT_BOTTOM_H;
    /** 底部面板最小高度 */
    public static final int MIN_BOTTOM_H = RtsMainlineLayout.MIN_BOTTOM_H;
    /** 底部面板最大高度 */
    public static final int MAX_BOTTOM_H = RtsMainlineLayout.MAX_BOTTOM_H;
    /** 底部面板内边距 */
    public static final int BOTTOM_PANEL_PADDING = RtsMainlineLayout.BOTTOM_PANEL_PADDING;
    /** 底部面板头部高度 */
    public static final int BOTTOM_PANEL_HEADER_H = RtsMainlineLayout.BOTTOM_PANEL_HEADER_H;
    /** 存储网格最少行数 */
    public static final int MIN_STORAGE_GRID_ROWS = 2;
    /** 网格底部内边距 */
    public static final int GRID_BOTTOM_PADDING = 4;

    // ======================== 槽位 / 网格 ========================
    /** 存储网格单槽尺寸 */
    public static final int SLOT = RtsMainlineLayout.SLOT;
    /** 快捷栏单槽尺寸 */
    public static final int HOTBAR_SLOT = RtsMainlineLayout.HOTBAR_SLOT;
    /** 快捷栏槽位步距 */
    public static final int HOTBAR_PITCH = RtsMainlineLayout.HOTBAR_PITCH;
    /** 工具快捷栏物品槽数量 */
    public static final int TOOL_HOTBAR_ITEM_SLOTS = 9;
    /** 空手按钮索引（位于原版 9 格快捷栏之后） */
    public static final int EMPTY_HAND_BUTTON_INDEX = TOOL_HOTBAR_ITEM_SLOTS;
    /** 工具区域高度 */
    public static final int TOOL_AREA_H = RtsMainlineLayout.TOOL_AREA_H;

    // ======================== 搜索 / 排序 ========================
    /** 排序按钮尺寸 */
    public static final int SORT_BUTTON_SIZE = RtsMainlineLayout.SORT_BUTTON_SIZE;
    /** 垂直堆叠的排序/高度调节按钮间距 */
    public static final int SORT_BUTTON_GAP = RtsMainlineLayout.SORT_BUTTON_GAP;

    // ======================== 合成面板 ========================
    /** 合成面板宽度 */
    public static final int CRAFT_PANEL_W = RtsMainlineLayout.CRAFT_PANEL_W;
    /** 合成面板与存储网格之间的间距 */
    public static final int CRAFT_PANEL_GAP = RtsMainlineLayout.CRAFT_PANEL_GAP;
    /** 合成面板列数 */
    public static final int CRAFT_PANEL_COLS = RtsMainlineLayout.CRAFT_PANEL_COLS;
    /** 合成面板槽位尺寸 */
    public static final int CRAFT_PANEL_SLOT = RtsMainlineLayout.CRAFT_PANEL_SLOT;
    /** 合成面板行步距 */
    public static final int CRAFT_PANEL_PITCH = RtsMainlineLayout.CRAFT_PANEL_PITCH;
    /** 合成搜索框高度 */
    public static final int CRAFT_PANEL_SEARCH_H = RtsMainlineLayout.CRAFT_PANEL_SEARCH_H;
    /** 合成应用按钮宽度 */
    public static final int CRAFT_PANEL_APPLY_W = RtsMainlineLayout.CRAFT_PANEL_APPLY_W;
    /** 合成展开切换按钮宽度 */
    public static final int CRAFT_PANEL_TOGGLE_W = RtsMainlineLayout.CRAFT_PANEL_TOGGLE_W;
    /** 远程 GUI 绑定槽位与光标指示器尺寸 */
    public static final int CRAFT_DOCK_SLOT_SIZE =
            BottomPanelCraftDockLayout.BINDING_SLOT_SIZE;
    /** 存储区与最近使用物品区之间的间距 */
    public static final int STORAGE_RECENT_GAP = 6;

    // ======================== 快速建造面板 ========================
    /** 快速建造面板宽度 */
    public static final int QUICK_BUILD_PANEL_W = 188;
    /** 快速建造面板高度 */
    public static final int QUICK_BUILD_PANEL_H = 216;
    /** 快速建造面板最小高度 */
    public static final int QUICK_BUILD_PANEL_MIN_H = 156;
    /** 快速建造形状槽位尺寸 */
    public static final int QUICK_BUILD_SHAPE_SLOT = 32;
    /** 快速建造形状间距 */
    public static final int QUICK_BUILD_SHAPE_GAP = 8;
    /** 快速建造齿轮菜单宽度 */
    public static final int QUICK_BUILD_GEAR_MENU_W = 148;
    /** 快速建造齿轮菜单行高 */
    public static final int QUICK_BUILD_GEAR_ROW_H = 18;

    // ======================== 连锁拆除上限 ========================
    public static final int ULTIMINE_MIN_LIMIT = 1;
    public static final int ULTIMINE_MAX_LIMIT = 256;

    // ======================== 形状轮盘 ========================
    /** 形状轮盘半径 */
    public static final int SHAPE_WHEEL_RADIUS = 52;
    /** 形状轮盘槽位尺寸 */
    public static final int SHAPE_WHEEL_SLOT = 22;
    /** 形状最大尺寸 */
    public static final int SHAPE_MAX_DIMENSION = 32;
    /** 形状最大偏移量 */
    public static final int SHAPE_MAX_OFFSET = SHAPE_MAX_DIMENSION - 1;
    /** 形状最大半径 */
    public static final int SHAPE_MAX_RADIUS = 32;
    /** 形状旋转步进角度 */
    public static final int SHAPE_ROTATE_STEP_DEGREES = 15;
    /** 形状历史记录上限 */
    public static final int SHAPE_HISTORY_LIMIT = RtsHistoryConstants.SHAPE_HISTORY_LIMIT;

    // ======================== 形状上下文面板 ========================
    /** 形状上下文面板宽度 */
    public static final int SHAPE_CONTEXT_PANEL_W = 148;
    /** 形状上下文面板 X 轴边距 */
    public static final int SHAPE_CONTEXT_PANEL_X_MARGIN = 10;
    /** 形状上下文面板 Y 坐标 */
    public static final int SHAPE_CONTEXT_PANEL_Y = TOP_H + 10;
    /** 形状上下文面板行高 */
    public static final int SHAPE_CONTEXT_ROW_H = 14;

    // ======================== 漏斗缓冲面板 ========================
    /** 漏斗缓冲面板宽度 */
    public static final int FUNNEL_BUFFER_PANEL_W = 132;
    /** 漏斗缓冲面板行高 */
    public static final int FUNNEL_BUFFER_ROW_H = 22;
    /** 漏斗缓冲开关宽度 */
    public static final int FUNNEL_BUFFER_TOGGLE_W = 60;
    /** 漏斗缓冲开关高度 */
    public static final int FUNNEL_BUFFER_TOGGLE_H = 16;

    // ======================== 设置菜单（齿轮） ========================
    /** 设置菜单高度 */
    public static final int GEAR_MENU_H = 520;
    /** 设置菜单最小高度 */
    public static final int GEAR_MENU_MIN_H = 220;
    /** 设置菜单内容区高度 */
    public static final int GEAR_MENU_CONTENT_H = 724;

    // ======================== 任务检测弹窗 ========================
    /** 任务检测弹窗宽度 */
    public static final int QUEST_DETECT_POPUP_W = 178;
    /** 任务检测弹窗高度 */
    public static final int QUEST_DETECT_POPUP_H = 48;

    // ======================== 存储扫描弹窗 ========================
    /** 存储扫描弹窗宽度 */
    public static final int STORAGE_SCAN_POPUP_W = 150;
    /** 存储扫描弹窗高度 */
    public static final int STORAGE_SCAN_POPUP_H = 30;

    // ======================== 输入 / 渲染控制 ========================
    /** 右键旋转手势阈值（相对按下起点的像素距离）。 */
    public static final double RIGHT_CLICK_DRAG_THRESHOLD = 4.0D;
    /** 中键拖拽触发阈值（像素） */
    public static final double MIDDLE_CLICK_DRAG_THRESHOLD = 1.5D;
    /** 默认 RTS GUI 缩放倍率 */
    public static final double DEFAULT_RTS_GUI_SCALE = 2.0D;
    /** 最小 RTS GUI 缩放倍率 */
    public static final double MIN_RTS_GUI_SCALE = 1.0D;
    /** 最大 RTS GUI 缩放倍率 */
    public static final double MAX_RTS_GUI_SCALE = 4.0D;
    /** RTS GUI 缩放调节步长 */
    public static final double RTS_GUI_SCALE_STEP = 0.5D;
    /** 模态层 Z 深度 */
    public static final float RTS_MODAL_LAYER_Z = 400.0F;
    /** 受伤闪烁持续时间（毫秒） */
    public static final long DAMAGE_FLASH_DURATION_MS = 300L;

    // ======================== 杂项 ========================
    /** 漏斗光标示意物品栈（原版漏斗） */
    public static final ItemStack FUNNEL_CURSOR_STACK = new ItemStack(Blocks.hopper);
    /** 存储绑定详情操作按钮高度 */
    public static final int STORAGE_LINK_DETAIL_ACTION_H = 16;
    /** “全部”分类标识符 */
    public static final String CATEGORY_ALL = "all";
    /** 模组分类前缀 */
    public static final String CATEGORY_MOD_PREFIX = "mod|";
    /** 创造标签页分类前缀 */
    public static final String CATEGORY_TAB_PREFIX = "tab|";

    // ======================== 贴图资源 ========================
    /** PR #71 快速建造形状贴图：单格方块。 */
    public static final ResourceLocation QUICK_BUILD_SINGLE_BLOCK = quickBuildTexture("single_block");
    /** PR #71 快速建造形状贴图：直线。 */
    public static final ResourceLocation QUICK_BUILD_LINE_BLOCK = quickBuildTexture("line_block");
    /** PR #71 快速建造形状贴图：水平矩形（最终美术资源就位前的占位贴图）。 */
    public static final ResourceLocation QUICK_BUILD_SQUARE_BLOCK = quickBuildTexture("square_block");
    /** PR #71 快速建造形状贴图：墙体（最终美术资源就位前的占位贴图）。 */
    public static final ResourceLocation QUICK_BUILD_WALL_BLOCK = quickBuildTexture("wall_block");
    /** PR #71 快速建造形状贴图：圆形（最终美术资源就位前的占位贴图）。 */
    public static final ResourceLocation QUICK_BUILD_CIRCLE_BLOCK = quickBuildTexture("circle_block");
    /** 快速建造形状贴图：圆柱。 */
    public static final ResourceLocation QUICK_BUILD_CYLINDER_BLOCK = quickBuildTexture("cylinder_block");
    /** 快速建造形状贴图：球体。 */
    public static final ResourceLocation QUICK_BUILD_BALL_BLOCK = quickBuildTexture("ball_block");
    /** PR #71 快速建造形状贴图：长方体（最终美术资源就位前的占位贴图）。 */
    public static final ResourceLocation QUICK_BUILD_BOX_BLOCK = quickBuildTexture("box_block");

    public static final ResourceLocation QUICK_BUILD_CHAIN_BLOCK = quickBuildTexture("chain_block");

    // ======================== 顶部栏模式贴图 ========================
    /** 交互模式（未激活） */
    public static final ResourceLocation TOPBAR_INTERACT_INACTIVE = topbarTexture("mode_interact_inactive");
    /** 交互模式（悬停） */
    public static final ResourceLocation TOPBAR_INTERACT_HOVER = topbarTexture("mode_interact_hover");
    /** 交互模式（已激活） */
    public static final ResourceLocation TOPBAR_INTERACT_ACTIVE = topbarTexture("mode_interact_active");
    /** 交互模式（按下） */
    public static final ResourceLocation TOPBAR_INTERACT_PRESSED = topbarTexture("mode_interact_pressed");

    /** 存储绑定模式（未激活） */
    public static final ResourceLocation TOPBAR_LINK_INACTIVE = topbarTexture("mode_link_inactive");
    /** 存储绑定模式（悬停） */
    public static final ResourceLocation TOPBAR_LINK_HOVER = topbarTexture("mode_link_hover");
    /** 存储绑定模式（已激活） */
    public static final ResourceLocation TOPBAR_LINK_ACTIVE = topbarTexture("mode_link_active");
    /** 存储绑定模式（按下） */
    public static final ResourceLocation TOPBAR_LINK_PRESSED = topbarTexture("mode_link_pressed");

    /** 漏斗模式（未激活） */
    public static final ResourceLocation TOPBAR_FUNNEL_INACTIVE = topbarTexture("mode_funnel_inactive");
    /** 漏斗模式（悬停） */
    public static final ResourceLocation TOPBAR_FUNNEL_HOVER = topbarTexture("mode_funnel_hover");
    /** 漏斗模式（已激活） */
    public static final ResourceLocation TOPBAR_FUNNEL_ACTIVE = topbarTexture("mode_funnel_active");
    /** 漏斗模式（按下） */
    public static final ResourceLocation TOPBAR_FUNNEL_PRESSED = topbarTexture("mode_funnel_pressed");

    /** 旋转模式（未激活） */
    public static final ResourceLocation TOPBAR_ROTATE_INACTIVE = topbarTexture("mode_rotate_inactive");
    /** 旋转模式（悬停） */
    public static final ResourceLocation TOPBAR_ROTATE_HOVER = topbarTexture("mode_rotate_hover");
    /** 旋转模式（已激活） */
    public static final ResourceLocation TOPBAR_ROTATE_ACTIVE = topbarTexture("mode_rotate_active");
    /** 旋转模式（按下） */
    public static final ResourceLocation TOPBAR_ROTATE_PRESSED = topbarTexture("mode_rotate_pressed");

    /** 快速建造（未激活） */
    public static final ResourceLocation TOPBAR_QUICK_BUILD_INACTIVE = topbarTexture("quick_build_inactive");
    /** 快速建造（悬停） */
    public static final ResourceLocation TOPBAR_QUICK_BUILD_HOVER = topbarTexture("quick_build_hover");
    /** 快速建造（已激活） */
    public static final ResourceLocation TOPBAR_QUICK_BUILD_ACTIVE = topbarTexture("quick_build_active");
    /** 快速建造（按下） */
    public static final ResourceLocation TOPBAR_QUICK_BUILD_PRESSED = topbarTexture("quick_build_pressed");

    /** 连锁挖掘（未激活） */
    public static final ResourceLocation TOPBAR_ULTIMINE_INACTIVE = topbarTexture("ultimine_inactive");
    /** 连锁挖掘（悬停） */
    public static final ResourceLocation TOPBAR_ULTIMINE_HOVER = topbarTexture("ultimine_hover");
    /** 连锁挖掘（已激活） */
    public static final ResourceLocation TOPBAR_ULTIMINE_ACTIVE = topbarTexture("ultimine_active");
    /** 连锁挖掘（按下） */
    public static final ResourceLocation TOPBAR_ULTIMINE_PRESSED = topbarTexture("ultimine_pressed");

    /** 区块视图（未激活） */
    public static final ResourceLocation TOPBAR_CHUNK_VIEW_INACTIVE = topbarTexture("chunk_view_inactive");
    /** 区块视图（悬停） */
    public static final ResourceLocation TOPBAR_CHUNK_VIEW_HOVER = topbarTexture("chunk_view_hover");
    /** 区块视图（已激活） */
    public static final ResourceLocation TOPBAR_CHUNK_VIEW_ACTIVE = topbarTexture("chunk_view_active");
    /** 区块视图（按下） */
    public static final ResourceLocation TOPBAR_CHUNK_VIEW_PRESSED = topbarTexture("chunk_view_pressed");

    /** 范围剔除（未激活） */
    public static final ResourceLocation TOPBAR_RANGE_CULLING_INACTIVE = topbarTexture("filter_block_inactive");
    /** 范围剔除（悬停） */
    public static final ResourceLocation TOPBAR_RANGE_CULLING_HOVER = topbarTexture("filter_block_hover");
    /** 范围剔除（已激活） */
    public static final ResourceLocation TOPBAR_RANGE_CULLING_ACTIVE = topbarTexture("filter_block_active");
    /** 范围剔除（按下） */
    public static final ResourceLocation TOPBAR_RANGE_CULLING_PRESSED = topbarTexture("filter_block_pressed");

    /** 指南 / 帮助（未激活）。 */
    public static final ResourceLocation TOPBAR_GUIDE_INACTIVE = topbarTexture("guide_inactive");
    /** 指南 / 帮助（悬停）。 */
    public static final ResourceLocation TOPBAR_GUIDE_HOVER = topbarTexture("guide_hover");
    /** 指南 / 帮助（已激活）。 */
    public static final ResourceLocation TOPBAR_GUIDE_ACTIVE = topbarTexture("guide_active");
    /** 指南 / 帮助（按下）。 */
    public static final ResourceLocation TOPBAR_GUIDE_PRESSED = topbarTexture("guide_pressed");

    /** 开发者场景（未激活）。 */
    public static final ResourceLocation TOPBAR_DEVELOPER_INACTIVE = topbarTexture("developer_inactive");
    /** 开发者场景（悬停）。 */
    public static final ResourceLocation TOPBAR_DEVELOPER_HOVER = topbarTexture("developer_hover");
    /** 开发者场景（已激活）。 */
    public static final ResourceLocation TOPBAR_DEVELOPER_ACTIVE = topbarTexture("developer_active");
    /** 开发者场景（按下）。 */
    public static final ResourceLocation TOPBAR_DEVELOPER_PRESSED = topbarTexture("developer_pressed");

    /** 设置齿轮（未激活） */
    public static final ResourceLocation TOPBAR_GEAR_INACTIVE = topbarTexture("settings_gear_inactive");
    /** 设置齿轮（悬停） */
    public static final ResourceLocation TOPBAR_GEAR_HOVER = topbarTexture("settings_gear_hover");
    /** 设置齿轮（已激活） */
    public static final ResourceLocation TOPBAR_GEAR_ACTIVE = topbarTexture("settings_gear_active");
    /** 设置齿轮（按下） */
    public static final ResourceLocation TOPBAR_GEAR_PRESSED = topbarTexture("settings_gear_pressed");

    /** 任务检测（未激活） */
    public static final ResourceLocation TOPBAR_QUEST_DETECT_INACTIVE = topbarTexture("quest_detect_inactive");
    /** 任务检测（悬停） */
    public static final ResourceLocation TOPBAR_QUEST_DETECT_HOVER = topbarTexture("quest_detect_hover");
    /** 任务检测（已激活） */
    public static final ResourceLocation TOPBAR_QUEST_DETECT_ACTIVE = topbarTexture("quest_detect_active");
    /** 任务检测（按下） */
    public static final ResourceLocation TOPBAR_QUEST_DETECT_PRESSED = topbarTexture("quest_detect_pressed");

    // ======================== 工具方法 ========================

    /** 构建快速建造贴图资源路径 */
    private static ResourceLocation quickBuildTexture(String key) {
        return new ResourceLocation("rtsbuilding", "textures/gui/quickbuild/" + key + ".png");
    }

    /** 构建顶部栏贴图资源路径 */
    private static ResourceLocation topbarTexture(String key) {
        return new ResourceLocation("rtsbuilding", "textures/gui/topbar/" + key + ".png");
    }

    private BuilderScreenConstants() {
        // 工具类，禁止实例化
    }
}
