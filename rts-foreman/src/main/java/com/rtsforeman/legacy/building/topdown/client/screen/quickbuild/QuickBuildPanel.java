package com.rtsforeman.legacy.building.topdown.client.screen.quickbuild;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.bootstrap.ClientKeyMappings;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.screen.canvas.MinecraftUiCanvas;
import com.rtsforeman.legacy.building.topdown.client.screen.panel.RtsWindowPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.ultimine.AreaMineShape;
import com.rtsforeman.legacy.building.topdown.common.persist.PersistableProperty;
import com.rtsforeman.legacy.building.topdown.server.plugin.BuiltInRtsPluginCatalog;
import com.rtsforeman.legacy.ui.core.quickbuild.QuickBuildUiAction;
import com.rtsforeman.legacy.ui.core.quickbuild.QuickBuildUiMode;
import com.rtsforeman.legacy.ui.core.quickbuild.QuickBuildUiState;
import com.rtsforeman.legacy.ui.core.quickbuild.QuickBuildUiTransition;
import com.rtsforeman.legacy.ui.core.quickbuild.QuickBuildUiReducer;
import com.rtsforeman.legacy.ui.kit.layout.QuickBuildWindowLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.ChatComponentTranslation;
import org.lwjgl.input.Keyboard;

import java.util.List;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * 快速建造面板：形状选择 + 填充模式 + 旋转控制。
 * <p>
 * 继承 {@link RtsWindowPanel} 获得窗口能力。
 * 向后兼容 {@code isQuickBuildOpen() / setQuickBuildOpen() / toggleOpen()}。
 */
public final class QuickBuildPanel extends RtsWindowPanel {
    // ======================== 面板尺寸 ========================
    private static final int QUICK_BUILD_PANEL_W = QuickBuildWindowLayout.WINDOW_W;
    private static final int QUICK_BUILD_PANEL_H = QuickBuildWindowLayout.BUILD_BASE_H;
    private static final int QUICK_BUILD_PANEL_MIN_H = QuickBuildWindowLayout.BUILD_BASE_H;

    // ======================== 实例 ========================
    private QuickBuildControlSurface controlSurface;
    private final QuickBuildPreferenceState preferences = new QuickBuildPreferenceState();
    private int scrollY = 0;

    // ======================== 持久化属性 ========================

    private final List<PersistableProperty> properties =
            QuickBuildPersistenceBindings.create(this, this.preferences);

    @Override
    public List<PersistableProperty> persistableProperties() {
        return properties;
    }

    // ======================== 初始化 ========================

    @Override
    public void init(BuilderScreen screen, ClientRtsController controller) {
        super.init(screen, controller);
        this.open = false;
        this.resizable = false;
        this.preferences.buildShape(controller.getBuildShape());
        AreaMineShape storedDestroyShape = controller.getAreaMineShape();
        this.preferences.destroyShape(storedDestroyShape);
        this.controlSurface = new QuickBuildControlSurface(this::dispatchCore);
        this.controlSurface.refreshAll(QuickBuildUiAdapter.snapshot(this));
    }

    void rebuildFillModeButtons() {
        if (this.controlSurface != null) {
            this.controlSurface.refreshControlButtons(QuickBuildUiAdapter.snapshot(this));
        }
    }

    public BuildShape getBuildModeShape() {
        return this.preferences.buildShape();
    }

    public AreaMineShape getRangeDestroyShape() {
        return effectiveRangeDestroyShape();
    }

    public void setBuildModeShape(BuildShape shape) {
        this.preferences.buildShape(shape);
        if (isOpen() && !isDestroyModeActive()) {
            this.controller.setBuildShape(this.preferences.buildShape());
            screen.ensureFillModeForShape(this.preferences.buildShape());
            screen.clearShapeBuildSession();
            this.controller.clearAreaMineSession();
        }
        screen.persistUiState();
        rebuildFillModeButtons();
        refreshShapeButtons();
    }

    public void setRangeDestroyShape(AreaMineShape shape) {
        AreaMineShape next = shape == null ? AreaMineShape.CHAIN : shape;
        if (!canUseDestroyShape(next)) {
            return;
        }
        this.preferences.destroyShape(next);
        if (isOpen() && isDestroyModeActive()) {
            applyActiveShapeToController();
            screen.clearShapeBuildSession();
            this.controller.clearAreaMineSession();
        }
        screen.persistUiState();
        rebuildFillModeButtons();
        refreshShapeButtons();
    }

    public void loadStoredShapes(BuildShape storedBuildShape, AreaMineShape storedDestroyShape) {
        this.preferences.buildShape(storedBuildShape);
        // 注意：不覆盖 rangeDestroyShape——由 area_mine_shape PersistableProperty 统一管理
        if (isOpen()) {
            applyActiveShapeToController();
        }
        rebuildFillModeButtons();
        refreshShapeButtons();
    }

    public int getChainDestroyLimit() {
        return this.preferences.chainLimit();
    }

    public void setChainDestroyLimit(int limit) {
        setChainDestroyLimit(limit, true);
    }

    public void loadChainDestroyLimit(int limit) {
        setChainDestroyLimit(limit, false);
    }

    private void setChainDestroyLimit(int limit, boolean persist) {
        int clamped = sanitizeChainLimit(limit);
        if (this.preferences.chainLimit() == clamped) {
            syncSliderValue();
            return;
        }
        this.preferences.chainLimit(clamped);
        syncSliderValue();
        if (persist && screen != null) {
            screen.persistUiState();
        }
    }

    private void syncSliderValue() {
        if (this.controlSurface != null) {
            this.controlSurface.syncChainLimit(this.preferences.chainLimit());
        }
    }

    private void refreshShapeButtons() {
        if (this.controlSurface != null) {
            this.controlSurface.refreshShapeButtons(QuickBuildUiAdapter.snapshot(this));
        }
    }

    private static int sanitizeChainLimit(int value) {
        return MathHelper.clamp(value, ULTIMINE_MIN_LIMIT, ULTIMINE_MAX_LIMIT);
    }

    // ======================== 渲染 ========================

    /**
     * 动态调整窗口高度；在窄屏/高缩放下自动限高至顶栏与底栏之间，并启用滚轮滚动避免遮挡 NEI。
     */
    @Override
    public void render(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int fullH = QuickBuildWindowLayout.windowHeight(isDestroyModeActive());
        int maxH = Math.max(100, getMaxWindowHeight());
        this.windowHeight = Math.min(fullH, maxH);
        this.scrollY = MathHelper.clamp(this.scrollY, 0, Math.max(0, fullH - this.windowHeight));
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public void renderOverlays(LegacyGuiGraphics g, int mouseX, int mouseY) {
        if (!this.open || !canShowWindow()) return;
        QuickBuildUiState core = QuickBuildUiAdapter.snapshot(this);
        QuickBuildWindowLayout.Geometry layout = QuickBuildWindowLayout.geometry(
                this.windowX, this.windowY - this.scrollY, core.mode == QuickBuildUiMode.DESTROY);
        this.controlSurface.renderTooltip(
                g, this.screen, core, layout, this.windowWidth, mouseX, mouseY);
    }

    @Override
    protected void renderContent(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {
        QuickBuildUiState core = QuickBuildUiAdapter.snapshot(this);
        int x = this.windowX;
        int y = this.windowY - this.scrollY;
        QuickBuildWindowLayout.Geometry sharedLayout = QuickBuildWindowLayout.geometry(
                x, y, core.mode == QuickBuildUiMode.DESTROY);
        MinecraftUiCanvas canvas = new MinecraftUiCanvas(g, screen.font(), screen);
        this.controlSurface.render(
                g, canvas, screen, core, sharedLayout,
                this.windowWidth, mouseX, mouseY, partialTick);

        boolean creative = hasCreativePlayer();
        QuickBuildStatusRenderer.render(
                g, canvas, screen, core, sharedLayout, resolveShapeBuildItem(), creative);

        int fullH = QuickBuildWindowLayout.windowHeight(core.mode == QuickBuildUiMode.DESTROY);
        int maxScroll = Math.max(0, fullH - this.windowHeight);
        if (maxScroll > 0) {
            com.rtsforeman.legacy.ui.planner.PlannerTheme.drawScrollBar(
                    contentX() + contentWidth() - com.rtsforeman.legacy.ui.planner.PlannerTheme.SCROLLBAR_W - 1,
                    contentY() + 2,
                    contentHeight() - 4,
                    this.scrollY, maxScroll, contentHeight(), fullH);
        }
    }

    String confirmKeyLabel(boolean destroyMode) {
        KeyBinding binding = destroyMode
                ? ClientKeyMappings.CONFIRM_BATCH_DESTROY
                : ClientKeyMappings.CONFIRM_BATCH_PLACE;
        return binding.getKeyCode() == Keyboard.KEY_NONE
                ? "" : Keyboard.getKeyName(binding.getKeyCode());
    }

    // ======================== 输入处理 ========================

    @Override
    protected void handleContentClick(double mouseX, double mouseY, int button) {
        QuickBuildUiState core = QuickBuildUiAdapter.snapshot(this);
        this.controlSurface.mouseClicked(
                core,
                QuickBuildWindowLayout.geometry(
                        this.windowX, this.windowY - this.scrollY,
                        core.mode == QuickBuildUiMode.DESTROY),
                this.windowWidth,
                mouseX, mouseY, button);
    }

    @Override
    protected boolean handleContentScroll(double mouseX, double mouseY, double scrollX, double scrollYDelta) {
        int fullH = QuickBuildWindowLayout.windowHeight(isDestroyModeActive());
        int maxScroll = Math.max(0, fullH - this.windowHeight);
        if (maxScroll <= 0) {
            return true;
        }
        int step = scrollYDelta > 0.0D ? -20 : 20;
        this.scrollY = MathHelper.clamp(this.scrollY + step, 0, maxScroll);
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        QuickBuildUiState core = QuickBuildUiAdapter.snapshot(this);
        if (this.controlSurface.mouseDragged(
                core,
                QuickBuildWindowLayout.geometry(
                        this.windowX, this.windowY - this.scrollY,
                        core.mode == QuickBuildUiMode.DESTROY),
                this.windowWidth,
                mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (this.controlSurface.mouseReleased(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    // ======================== 抽象方法实现 ========================

    @Override
    protected IChatComponent getTitle() {
        return new ChatComponentTranslation("screen.rtsbuilding.quick_build.title");
    }

    @Override
    protected int getDefaultWidth() {
        return QUICK_BUILD_PANEL_W;
    }

    @Override
    protected int getDefaultHeight() {
        return QUICK_BUILD_PANEL_H;
    }

    @Override
    protected int getMinWindowWidth() {
        return QUICK_BUILD_PANEL_W; // 固定宽度，不允许横向缩放
    }

    @Override
    protected int getMinWindowHeight() {
        return 100;
    }

    @Override
    protected void computeDefaultPosition() {
        int fullH = QuickBuildWindowLayout.windowHeight(isDestroyModeActive());
        this.windowHeight = Math.min(fullH, Math.max(100, getMaxWindowHeight()));
        // 干净停靠在中央视口左上角（TopBar 正下方，绝不遮挡两侧 NEI 或底部指令坞！）
        this.windowX = screen.centerLeftX() + 4;
        this.windowY = TOP_H + 4;
    }

    @Override
    protected boolean canShowWindow() {
        return super.canShowWindow()
                && screen != null
                && screen.canUseQuickBuild()
                && !screen.getUnifiedDock().isExpanded();
    }

    // ======================== 抽象方法实现 & API ========================

    @Override
    protected void onClose() {
        restoreSingleBlockCursor();
        if (screen != null) {
            screen.persistUiState();
        }
    }

    public QuickBuildMode getMode() {
        return this.preferences.mode();
    }

    /**
     * 所有生产按钮先经过纯 reducer，再由 1.21.1 adapter 执行副作用。
     * 这样离屏输入回放与真实窗口不会再维护两套模式/形状切换规则。
     */
    private QuickBuildUiTransition dispatchCore(QuickBuildUiAction action) {
        QuickBuildUiTransition transition = QuickBuildUiReducer.apply(
                QuickBuildUiAdapter.snapshot(this), action);
        QuickBuildUiAdapter.apply(this, transition);
        return transition;
    }

    /** 仅供同包生产 adapter 读取真实 Screen 副作用入口。 */
    BuilderScreen uiScreen() {
        return this.screen;
    }

    /** 仅供同包生产 adapter 读取真实控制器快照。 */
    ClientRtsController uiController() {
        return this.controller;
    }

    public void setMode(QuickBuildMode mode) {
        QuickBuildMode next = mode == null ? QuickBuildMode.BUILD : mode;
        if (next == QuickBuildMode.DESTROY && !canUseRangeDestroy()) {
            next = QuickBuildMode.BUILD;
        } else if (next == QuickBuildMode.DESTROY) {
            this.preferences.destroyShape(effectiveRangeDestroyShape());
        }
        if (this.preferences.mode() == next) {
            if (isOpen()) {
                applyActiveShapeToController();
            } else {
                restoreSingleBlockCursor();
            }
            return;
        }
        this.preferences.mode(next);
        if (isOpen()) {
            // 切换模式时，将 ScreenShapeController 的活跃状态在 BUILD/DESTROY 独立字段间交换
            if (isDestroyModeActive()) {
                screen.getShapeController().switchToDestroy();
            } else {
                screen.getShapeController().switchToBuild();
            }
            applyActiveShapeToController();
            screen.clearShapeBuildSession();
            this.controller.clearAreaMineSession();
        } else {
            restoreSingleBlockCursor();
        }
        screen.persistUiState();
        rebuildFillModeButtons();
        refreshShapeButtons();
    }

    public boolean isRangeDestroyMode() {
        return effectiveMode() == QuickBuildMode.DESTROY;
    }

    public boolean isRangeDestroyChainMode() {
        return isRangeDestroyMode() && effectiveRangeDestroyShape() == AreaMineShape.CHAIN;
    }

    /**
     * 创造覆盖只在建造模式且本地玩家仍处于创造模式时生效。
     * 偏好值可以保留，但切回生存后不会继续随请求发送。
     */
    public boolean isCreativeOverwriteEnabled() {
        return !isDestroyModeActive()
                && this.preferences.overwrite()
                && hasCreativePlayer();
    }

    /**
     * 构造期安全地读取本地玩家模式。
     *
     * <p>{@link BuilderScreen} 构造函数初始化面板时，Minecraft 尚未把 Screen 的
     * {@code minecraft} 字段挂上去，因此这里必须读取客户端单例，不能调用
     * {@code screen.getMinecraft()}。</p>
     */
    boolean hasCreativePlayer() {
        net.minecraft.client.entity.EntityPlayerSP player = Minecraft.getMinecraft().thePlayer;
        return player != null && player.capabilities.isCreativeMode;
    }

    boolean isOverwriteSelected() {
        return this.preferences.overwrite();
    }

    void setOverwriteSelected(boolean value) {
        this.preferences.overwrite(value);
    }

    public boolean isAdvancedRangeDestroyBoxMode() {
        return isAdvancedShapeMode();
    }

    public boolean isAdvancedRangeDestroyShapeMode() {
        return isRangeDestroyMode() && isAdvancedShapeMode();
    }

    public boolean isAdvancedShapeMode() {
        BuildShape shape = activeAdvancedShape();
        return supportsAdvancedShape(shape) && isAdvancedShape(shape);
    }

    BuildShape activeAdvancedShape() {
        return isDestroyModeActive()
                ? toBuildShape(effectiveRangeDestroyShape())
                : this.preferences.buildShape();
    }

    static boolean supportsAdvancedShape(BuildShape shape) {
        BuildShape actual = shape == null ? BuildShape.BLOCK : shape;
        return actual == BuildShape.SQUARE
                || actual == BuildShape.WALL
                || actual == BuildShape.CIRCLE
                || actual == BuildShape.CYLINDER
                || actual == BuildShape.BALL
                || actual == BuildShape.BOX;
    }

    static boolean supportsVerticalToggle(BuildShape shape) {
        return shape == BuildShape.LINE
                || shape == BuildShape.CIRCLE
                || shape == BuildShape.CYLINDER;
    }

    boolean isAdvancedShape(BuildShape shape) {
        return this.preferences.advanced(shape);
    }

    void setAdvancedShape(BuildShape shape, boolean value) {
        this.preferences.advanced(shape, value);
    }

    public boolean isRoundShapeVertical(BuildShape shape) {
        return this.preferences.vertical(shape);
    }

    void setRoundShapeVertical(BuildShape shape, boolean value) {
        this.preferences.vertical(shape, value);
    }

    public static AreaMineShape toAreaMineShape(BuildShape shape) {
        BuildShape actual = shape == null ? BuildShape.BLOCK : shape;
        switch (actual) {
            case LINE: return AreaMineShape.LINE;
            case SQUARE: return AreaMineShape.SQUARE;
            case WALL: return AreaMineShape.WALL;
            case CIRCLE: return AreaMineShape.CIRCLE;
            case CYLINDER: return AreaMineShape.CYLINDER;
            case BALL: return AreaMineShape.BALL;
            case BOX: return AreaMineShape.BOX;
            case BLOCK:
            default: return AreaMineShape.BLOCK;
        }
    }

    private static BuildShape toBuildShape(AreaMineShape shape) {
        AreaMineShape actual = shape == null ? AreaMineShape.BLOCK : shape;
        switch (actual) {
            case LINE: return BuildShape.LINE;
            case SQUARE: return BuildShape.SQUARE;
            case WALL: return BuildShape.WALL;
            case CIRCLE: return BuildShape.CIRCLE;
            case CYLINDER: return BuildShape.CYLINDER;
            case BALL: return BuildShape.BALL;
            case BOX: return BuildShape.BOX;
            case BLOCK:
            case CHAIN:
            default: return BuildShape.BLOCK;
        }
    }

    @Override
    public void setOpen(boolean open) {
        boolean wasOpen = isOpen();
        super.setOpen(open);
        if (open && !wasOpen) {
            applyActiveShapeToController();
            rebuildFillModeButtons();
            refreshShapeButtons();
            if (screen != null) {
                screen.persistUiState();
            }
        }
    }

    // ======================== 私有辅助方法 ========================

    QuickBuildMode effectiveMode() {
        return this.preferences.mode() == QuickBuildMode.DESTROY && !canUseRangeDestroy()
                ? QuickBuildMode.BUILD
                : this.preferences.mode();
    }

    boolean isDestroyModeActive() {
        return effectiveMode() == QuickBuildMode.DESTROY;
    }

    boolean canUseRangeDestroy() {
        // 重构 A5：纯客户端幽灵投影区域/连锁移除始终处于解锁可用状态！
        return true;
    }

    boolean canUseDestroyShape(AreaMineShape shape) {
        return true;
    }

    private AreaMineShape effectiveRangeDestroyShape() {
        AreaMineShape current = this.preferences.destroyShape();
        if (canUseDestroyShape(current)) {
            return current;
        }
        AreaMineShape fallback = QuickBuildUnlockPolicy.firstAvailableDestroyShape(
                this.controller.isProgressionEnabled(),
                hasPlugin(BuiltInRtsPluginCatalog.CHAIN_BREAK_PLUGIN),
                hasPlugin(BuiltInRtsPluginCatalog.AREA_DESTROY_PLUGIN));
        if (fallback == null) {
            return current;
        }
        this.preferences.destroyShape(fallback);
        if (isOpen() && this.preferences.mode() == QuickBuildMode.DESTROY && this.controller != null) {
            this.controller.setAreaMineShape(fallback);
            this.controller.setBuildShape(toBuildShape(fallback));
            if (fallback != AreaMineShape.CHAIN && this.screen != null) {
                this.screen.ensureFillModeForShape(this.controller.getBuildShape());
            }
        }
        return fallback;
    }

    private boolean hasPlugin(ResourceLocation pluginId) {
        return pluginId != null && this.controller.hasInstalledPlugin(pluginId.toString());
    }

    private void applyActiveShapeToController() {
        if (isDestroyModeActive()) {
            AreaMineShape shape = effectiveRangeDestroyShape();
            this.preferences.destroyShape(shape);
            this.controller.setAreaMineShape(shape);
            this.controller.setBuildShape(toBuildShape(shape));
            if (shape != AreaMineShape.CHAIN) {
                screen.ensureFillModeForShape(this.controller.getBuildShape());
            }
            return;
        }
        this.controller.setBuildShape(this.preferences.buildShape());
        screen.ensureFillModeForShape(this.preferences.buildShape());
    }

    private void restoreSingleBlockCursor() {
        this.controller.setBuildShape(BuildShape.BLOCK);
        this.controller.clearAreaMineSession();
        if (screen != null) {
            screen.clearShapeBuildSession();
        }
    }

    /**
     * 解析当前用于形状建造的物品栈：
     * 优先返回 RTS 存储中选中的物品，其次返回玩家手持工具槽位的物品。
     */
    private ItemStack resolveShapeBuildItem() {
        ItemStack selected = controller.getSelectedItemPreview();
        if (!com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(selected)) {
            return selected;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) {
            return null;
        }
        return mc.thePlayer.inventory.getStackInSlot(mc.thePlayer.inventory.currentItem);
    }
}
