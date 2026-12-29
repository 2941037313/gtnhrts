package com.rtsforeman.legacy.building.topdown.client.screen.topbar;

import com.rtsforeman.legacy.building.topdown.Config;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import com.rtsforeman.legacy.ui.core.geometry.UiRect;
import com.rtsforeman.legacy.ui.core.routing.PointerCapture;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiAction;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiButton;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiButtonId;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiState;
import com.rtsforeman.legacy.ui.kit.animation.SystemUiClock;
import com.rtsforeman.legacy.ui.kit.animation.UiEasing;
import com.rtsforeman.legacy.ui.kit.animation.UiStateBlendAnimationSet;
import com.rtsforeman.legacy.ui.kit.theme.RtsMainlineTheme;
import net.minecraft.client.resources.I18n;
import cpw.mods.fml.client.config.GuiUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * 编排顶部栏面板：构建按钮布局、渲染全部按钮（含纯图标按钮与文本按钮）、
 * 处理鼠标点击并分发至对应模式/动作，以及在按钮下方渲染双行状态栏。
 * <p>
 * 本面板归 {@link BuilderScreen} 持有，是屏幕层与顶部栏 UI 数据之间的唯一交互入口。
 * 自身不保存直接渲染状态——每个按钮的外观均在每帧实时计算。
 * <p>
 * <b>核心职责：</b>
 * <ul>
 *   <li>构建按钮布局（{@link #buildTopBarButtonLayouts()}）</li>
 *   <li>渲染按钮（{@link #render(LegacyGuiGraphics, int, int)}）</li>
 *   <li>分发点击事件（{@link #handleClick(double, double)}）</li>
 *   <li>组装状态栏文本</li>
 * </ul>
 *
 * @see TopBarTypes.TopBarButtonId
 * @see TopBarTypes.TopBarButtonLayout
 * @see TopBarIconRenderer
 */
public final class TopBarPanel {
    private static final int PRIMARY_MOUSE_BUTTON = 0;

    /**
     * 将当前 {@link BuilderMode} 映射为高层操作分类，
     * 用于在顶部栏中高亮显示对应的模式按钮。
     */
    public enum TopAction {
        INTERACT,
        LINK,
        FUNNEL,
        ROTATE
    }

    private BuilderScreen screen;
    private ClientRtsController controller;
    private final UiStateBlendAnimationSet<TopBarTypes.TopBarButtonId,
            TopBarIconRenderer.VisualState> iconTransitions =
            new UiStateBlendAnimationSet<>(SystemUiClock.INSTANCE,
                    Arrays.asList(TopBarTypes.TopBarButtonId.values()),
                    TopBarIconRenderer.visualStates(),
                    90L, UiEasing.EASE_IN_OUT_QUAD);
    private final PointerCapture<TopBarTypes.TopBarButtonId> pointerCapture = new PointerCapture<>();

    // ======================== 生命周期 ========================

    /**
     * 使用所属屏幕与控制器引用初始化本面板。
     * 必须在调用任何渲染或点击方法之前完成初始化。
     *
     * @param screen     所属的 {@link BuilderScreen}
     * @param controller 当前活跃的 {@link ClientRtsController}
     */
    public void init(BuilderScreen screen, ClientRtsController controller) {
        this.screen = screen;
        this.controller = controller;
    }

    // ======================== 渲染 ========================

    /**
     * 渲染顶部栏：先绘制全部模式/功能按钮，再绘制其下方显示当前模式、
     * 存储绑定状态与形状编辑状态的双行状态栏。
     */
    public void render(LegacyGuiGraphics g, int mouseX, int mouseY) {
        screen.ensureFillModeForShape(this.controller.getBuildShape());
        TopBarUiState state = TopBarUiAdapter.snapshot(screen, controller);
        List<TopBarTypes.TopBarButtonLayout> topButtons = buildTopBarButtonLayouts(state);
        for (TopBarTypes.TopBarButtonLayout button : topButtons) {
            drawTopButton(g, mouseX, mouseY, button);
        }
        renderGtnhActionPills(g, topButtons, mouseX, mouseY);

        // ---- 纯客户端合法投影状态栏（在左侧 NEI 书签栏与右侧物品网格之间居中对齐） ----
        int statusX = screen.centerLeftX() + 6;
        int statusW = Math.max(120, screen.centerWidth() - 12);
        int btnY = topBarButtonY();
        int row1Y = btnY + topBarButtonHeight() + 3;
        int row2Y = Math.min(TOP_H - 12, row1Y + 11);

        int pendingProj = com.rtsforeman.legacy.building.projection.ProjectionManager.get().countPendingOrActive();
        int failedProj = com.rtsforeman.legacy.building.projection.ProjectionManager.get().countFailed();
        boolean autoOn = com.rtsforeman.legacy.building.projection.ProjectionManager.get().isAutoBuildEnabled();
        String row1 = com.rtsforeman.legacy.client.RtsI18n.tr(
                "gtnhrts.rts.topbar.controls_hint",
                "Hold Ctrl + Move Mouse: Rotate | WASD: Move | Mid-Drag: Pan | Right-Click: Project | Left-Click: Remove Ghost | R: Rotate");

        com.rtsforeman.legacy.production.execution.ProductionJob activeJob = com.rtsforeman.legacy.production.execution.TaskManager.get().getActiveJob();
        com.rtsforeman.legacy.building.projection.GhostProjection activeProj = com.rtsforeman.legacy.production.execution.TaskManager.get().getActiveProjection();
        String taskDetail;
        if (activeJob != null) {
            taskDetail = activeJob.getCurrentStepText();
        } else if (activeProj != null) {
            taskDetail = activeProj.getStatusDetail().isEmpty()
                    ? activeProj.itemKey.displayName
                    : activeProj.getStatusDetail();
        } else {
            taskDetail = com.rtsforeman.legacy.client.RtsI18n.tr(
                    "gtnhrts.rts.topbar.idle_hint",
                    "Ready - Click NEI on right or Bookmarks on left to select a block/machine for projection");
        }
        String facingStr = com.rtsforeman.legacy.building.projection.ProjectionManager.facingLabel(
                com.rtsforeman.legacy.building.projection.ProjectionManager.get().getPlacementFacing());
        String row2 = com.rtsforeman.legacy.client.RtsI18n.trf(
                "gtnhrts.rts.topbar.proj_status",
                "Facing: %s | Projections: %d active%s | Auto-Build: %s | %s",
                facingStr,
                pendingProj,
                failedProj > 0 ? com.rtsforeman.legacy.client.RtsI18n.trf("gtnhrts.rts.topbar.failed_part", " (%d failed)", failedProj) : "",
                autoOn ? com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.on", "ON")
                        : com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.paused", "PAUSED"),
                taskDetail)
                + (state.shapeStatus.isEmpty() ? "" : "    " + state.shapeStatus);

        com.rtsforeman.legacy.ui.theme.RtsTheme.Palette pal = com.rtsforeman.legacy.ui.theme.RtsTheme.resolvedPalette();
        g.drawString(screen.font(), screen.trimToWidth(row1, statusW), statusX, row1Y,
                pal.muted, false);
        g.drawString(screen.font(), screen.trimToWidth(row2, statusW), statusX, row2Y,
                (failedProj > 0 ? pal.trmDanger()
                        : (pendingProj > 0 ? pal.trmOk() : pal.trmAccentText())), false);
        renderHoveredTooltip(g, mouseX, mouseY, topButtons);
    }

    private int topBarButtonSize() {
        // 在紧凑的 GUI 缩放 4 下采用 20px 窄按钮，确保全部 6 个图标与 [自动建造][撤销][清空] 完整并排容纳！
        return screen.centerWidth() < 340 ? 20 : TOP_ICON_BUTTON_W;
    }

    private int topBarButtonHeight() {
        return screen.centerWidth() < 340 ? 20 : TOP_BUTTON_H;
    }

    private int topBarButtonY() {
        return screen.centerWidth() < 340 ? 3 : TopBarLayout.BUTTON_Y;
    }

    private int gtnhPillsStartX(List<TopBarTypes.TopBarButtonLayout> topButtons) {
        int maxRight = screen.centerLeftX() + 4;
        for (TopBarTypes.TopBarButtonLayout b : topButtons) {
            if (b.id() != TopBarTypes.TopBarButtonId.GEAR) {
                maxRight = Math.max(maxRight, b.x() + b.width());
            }
        }
        return maxRight + 4;
    }

    private String formatCompactPill(String fullText, boolean compact) {
        if (!compact) return fullText;
        int idx = fullText.indexOf('(');
        if (idx > 0) return fullText.substring(0, idx).trim();
        int cjkIdx = fullText.indexOf('（');
        if (cjkIdx > 0) return fullText.substring(0, cjkIdx).trim();
        return fullText;
    }

    private void renderGtnhActionPills(LegacyGuiGraphics g, List<TopBarTypes.TopBarButtonLayout> topButtons,
                                       int mouseX, int mouseY) {
        int minLeft = gtnhPillsStartX(topButtons);
        int btnY = topBarButtonY();
        int btnH = topBarButtonHeight();
        int y = btnY + 1;
        int h = btnH - 2;
        int rightCursor = screen.centerRightX() - topBarButtonSize() - 7;
        boolean compact = screen.centerWidth() < 300;
        int pad = compact ? 6 : 10;
        int gap = compact ? 2 : 3;

        // 在设置齿轮（GEAR）左侧按从右到左优先级排列：[自动建造:开/关] 最高优先（始终可见！），其次是 [撤销]，最后是 [清空]
        boolean autoOn = com.rtsforeman.legacy.building.projection.ProjectionManager.get().isAutoBuildEnabled();
        String autoLbl = autoOn
                ? com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.rts.pill.auto_on", "Auto-Build: ON")
                : com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.rts.pill.auto_off", "Auto-Build: OFF");
        int wAuto = screen.font().getStringWidth(autoLbl) + pad;
        if (rightCursor - wAuto >= minLeft) {
            rightCursor -= wAuto;
            drawPill(g, rightCursor, y, wAuto, h, autoLbl, autoOn,
                    UiRect.contains(rightCursor, y, wAuto, h, mouseX, mouseY),
                    com.rtsforeman.legacy.ui.planner.PlannerTheme.KEY_GREEN, com.rtsforeman.legacy.ui.planner.PlannerTheme.OK_INK);
            rightCursor -= gap;
        }

        int undoCount = com.rtsforeman.legacy.building.projection.ProjectionManager.get().getUndoCount();
        if (undoCount > 0) {
            String undoLbl = formatCompactPill(
                    com.rtsforeman.legacy.client.RtsI18n.trf("gtnhrts.rts.pill.undo", "Undo (%d)", undoCount), compact);
            int wUndo = screen.font().getStringWidth(undoLbl) + pad;
            if (rightCursor - wUndo >= minLeft) {
                rightCursor -= wUndo;
                drawPill(g, rightCursor, y, wUndo, h, undoLbl, false,
                        UiRect.contains(rightCursor, y, wUndo, h, mouseX, mouseY),
                        com.rtsforeman.legacy.ui.planner.PlannerTheme.KEY_GOLD, com.rtsforeman.legacy.ui.planner.PlannerTheme.GOLD);
                rightCursor -= gap;
            }
        }

        int totalProj = com.rtsforeman.legacy.building.projection.ProjectionManager.get().size();
        if (totalProj > 0) {
            String clearLbl = formatCompactPill(
                    com.rtsforeman.legacy.client.RtsI18n.trf("gtnhrts.rts.pill.clear", "Clear (%d)", totalProj), compact);
            int wClear = screen.font().getStringWidth(clearLbl) + pad;
            if (rightCursor - wClear >= minLeft) {
                rightCursor -= wClear;
                drawPill(g, rightCursor, y, wClear, h, clearLbl, false,
                        UiRect.contains(rightCursor, y, wClear, h, mouseX, mouseY),
                        com.rtsforeman.legacy.ui.planner.PlannerTheme.KEY_RED, com.rtsforeman.legacy.ui.planner.PlannerTheme.RED_INK);
            }
        }
    }

    private boolean handleGtnhActionPillClick(List<TopBarTypes.TopBarButtonLayout> topButtons,
                                              double mouseX, double mouseY) {
        int minLeft = gtnhPillsStartX(topButtons);
        int btnY = topBarButtonY();
        int btnH = topBarButtonHeight();
        int y = btnY + 1;
        int h = btnH - 2;
        int rightCursor = screen.centerRightX() - topBarButtonSize() - 7;
        boolean compact = screen.centerWidth() < 300;
        int pad = compact ? 6 : 10;
        int gap = compact ? 2 : 3;

        boolean autoOn = com.rtsforeman.legacy.building.projection.ProjectionManager.get().isAutoBuildEnabled();
        String autoLbl = autoOn
                ? com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.rts.pill.auto_on", "Auto-Build: ON")
                : com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.rts.pill.auto_off", "Auto-Build: OFF");
        int wAuto = screen.font().getStringWidth(autoLbl) + pad;
        if (rightCursor - wAuto >= minLeft) {
            rightCursor -= wAuto;
            if (UiRect.contains(rightCursor, y, wAuto, h, mouseX, mouseY)) {
                boolean next = com.rtsforeman.legacy.building.projection.ProjectionManager.get().toggleAutoBuild();
                com.rtsforeman.legacy.building.projection.ProjectionManager.postHudToast(
                        com.rtsforeman.legacy.client.RtsI18n.tr(
                                next ? "chat.gtnhrts.projection.auto_enabled" : "chat.gtnhrts.projection.auto_paused",
                                next ? "[GTNH-RTS] Auto-build projections: ON" : "[GTNH-RTS] Auto-build projections: PAUSED"));
                return true;
            }
            rightCursor -= gap;
        }

        int undoCount = com.rtsforeman.legacy.building.projection.ProjectionManager.get().getUndoCount();
        if (undoCount > 0) {
            String undoLbl = formatCompactPill(
                    com.rtsforeman.legacy.client.RtsI18n.trf("gtnhrts.rts.pill.undo", "Undo (%d)", undoCount), compact);
            int wUndo = screen.font().getStringWidth(undoLbl) + pad;
            if (rightCursor - wUndo >= minLeft) {
                rightCursor -= wUndo;
                if (UiRect.contains(rightCursor, y, wUndo, h, mouseX, mouseY)) {
                    com.rtsforeman.legacy.building.projection.ProjectionManager.get().undoLastAction();
                    return true;
                }
                rightCursor -= gap;
            }
        }

        int totalProj = com.rtsforeman.legacy.building.projection.ProjectionManager.get().size();
        if (totalProj > 0) {
            String clearLbl = formatCompactPill(
                    com.rtsforeman.legacy.client.RtsI18n.trf("gtnhrts.rts.pill.clear", "Clear (%d)", totalProj), compact);
            int wClear = screen.font().getStringWidth(clearLbl) + pad;
            if (rightCursor - wClear >= minLeft) {
                rightCursor -= wClear;
                if (UiRect.contains(rightCursor, y, wClear, h, mouseX, mouseY)) {
                    com.rtsforeman.legacy.building.projection.ProjectionManager.get().clearAll();
                    com.rtsforeman.legacy.production.execution.TaskManager.get().stopAll(false);
                    com.rtsforeman.legacy.building.projection.ProjectionManager.postHudToast(
                            com.rtsforeman.legacy.client.RtsI18n.trf("chat.gtnhrts.projection.cleared",
                                    "[GTNH-RTS] Cleared %d ghost projection(s)", totalProj));
                    return true;
                }
            }
        }
        return false;
    }

    private void drawPill(LegacyGuiGraphics g, int x, int y, int w, int h, String label,
                          boolean active, boolean hovered, int activeBg, int accentColor) {
        com.rtsforeman.legacy.ui.theme.RtsTheme.Palette pal = com.rtsforeman.legacy.ui.theme.RtsTheme.resolvedPalette();
        int fill = active ? pal.accent
                : (hovered ? pal.trmInkHover() : pal.trmGroupBg());
        int edge = active ? pal.accent : (hovered ? pal.trmLine() : pal.trmHairline());
        com.rtsforeman.legacy.ui.glass.LiquidGlassRenderer.drawSdfPanel(
                x, y, w, h, 4.5, fill, fill, edge, 0.75f, 0f, 0f, 0f, 0f, -1f);
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
        org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        int tx = x + Math.max(3, (w - screen.font().getStringWidth(label)) / 2);
        int ty = y + Math.max(2, (h - screen.font().FONT_HEIGHT) / 2);
        g.drawString(screen.font(), label, tx, ty, active ? pal.onAccent() : pal.ink, false);
    }

    /**
     * 在第二行右侧空白处绘制当前模式的操作提示。空间不足时整段隐藏，
     * 避免提示与储存状态在高 UI 缩放或较长翻译下互相覆盖。
     */
    private void renderContextualModeTip(LegacyGuiGraphics g, TopBarLayout.Status status,
                                         String visibleRow2, TopBarUiState.Mode mode) {
        String key = modeTipKey(mode);
        if (key.isEmpty()) {
            return;
        }
        String tip = screen.text(key);
        int tipX = TopBarLayout.contextualHintX(
                status,
                screen.font().getStringWidth(visibleRow2),
                screen.font().getStringWidth(tip),
                12);
        if (tipX >= 0) {
            g.drawString(screen.font(), tip, tipX, status.row2Y(),
                    RtsMainlineTheme.STATUS_LINKED.toArgb(), false);
        }
    }

    static String modeTipKey(BuilderMode mode) {
        return mode == BuilderMode.FUNNEL ? "screen.rtsbuilding.mode_tip.funnel" : "";
    }

    static String modeTipKey(TopBarUiState.Mode mode) {
        return mode == TopBarUiState.Mode.FUNNEL ? "screen.rtsbuilding.mode_tip.funnel" : "";
    }

    // ======================== 点击处理 ========================

    /**
     * 检查鼠标点击是否落在任意顶部栏按钮内并分发对应操作；
     * 若点击落在所有按钮之外，还会顺带关闭设置齿轮菜单。
     *
     * @param mouseX 鼠标点击 X 坐标
     * @param mouseY 鼠标点击 Y 坐标
     * @return 命中按钮（消费点击）时返回 {@code true}，否则返回 {@code false}
     */
    public boolean handleClick(double mouseX, double mouseY) {
        int btnY = topBarButtonY();
        int btnH = topBarButtonHeight();
        if (mouseY < btnY || mouseY > btnY + btnH) {
            return false;
        }

        TopBarUiState state = TopBarUiAdapter.snapshot(screen, controller);
        List<TopBarTypes.TopBarButtonLayout> buttons = buildTopBarButtonLayouts(state);
        if (handleGtnhActionPillClick(buttons, mouseX, mouseY)) {
            return true;
        }
        for (TopBarTypes.TopBarButtonLayout button : buttons) {
            if (!UiRect.contains(button.x(), btnY, button.width(), btnH,
                    mouseX, mouseY)) {
                continue;
            }
            if (!this.pointerCapture.capture(PRIMARY_MOUSE_BUTTON, button.id())) {
                return true;
            }
            boolean handled = TopBarUiAdapter.dispatch(TopBarUiAction.click(coreId(button.id())),
                    screen, controller, button.x() + button.width() / 2,
                    btnY + btnH);
            if (!handled) {
                this.pointerCapture.release(PRIMARY_MOUSE_BUTTON);
            }
            return handled;
        }
        return false;
    }

    /**
     * 顶栏占用的屏幕区域始终拦截指针输入，避免滚轮、拖动或未命中图标的点击继续传给世界相机。
     */
    public boolean capturesPointer(double mouseX, double mouseY) {
        return mouseX >= screen.centerLeftX() && mouseX < screen.centerRightX()
                && mouseY >= 0.0D && mouseY < TOP_H;
    }

    /** 顶栏没有滚动行为，但位于顶栏上的滚轮事件必须被消费。 */
    public boolean handleScroll(double mouseX, double mouseY) {
        return capturesPointer(mouseX, mouseY);
    }

    // ======================== 布局构建 ========================

    /**
     * 构建当前帧所有顶部栏按钮的有序布局列表。
     * <p>
     * 按钮按从左到右排列：首先是模式按钮（INTERACT、LINK、FUNNEL、ROTATE——按阶段解锁控制），
     * 接着是分隔线，随后是功能按钮（QUICK_BUILD、QUEST_DETECT、CHUNK_VIEW、GUIDE），
     * 最右侧为右对齐的设置按钮（GEAR）。
     * <p>
     * 模式按钮通过 {@link #topActionForMode()} 跟踪激活高亮状态；
     * 功能按钮则各自独立跟踪打开/可见开关状态。
     *
     * @return 当前帧新生成的 {@link TopBarTypes.TopBarButtonLayout} 列表
     */
    public List<TopBarTypes.TopBarButtonLayout> buildTopBarButtonLayouts() {
        return buildTopBarButtonLayouts(TopBarUiAdapter.snapshot(screen, controller));
    }

    private List<TopBarTypes.TopBarButtonLayout> buildTopBarButtonLayouts(TopBarUiState state) {
        List<TopBarTypes.TopBarButtonLayout> layouts = new ArrayList<>();
        int nextX = screen.centerLeftX() + 4;
        int rightEdge = screen.centerRightX() - 4;
        int btnSize = topBarButtonSize();
        int gap = screen.centerWidth() < 360 ? 2 : TOP_BUTTON_GAP;
        for (TopBarUiButton coreButton : state.buttons) {
            if (!coreButton.visible) continue;
            TopBarTypes.TopBarButtonId id = productionId(coreButton.id);
            int width = btnSize;
            int bx;
            if (id == TopBarTypes.TopBarButtonId.GEAR) {
                bx = Math.max(nextX + gap, rightEdge - btnSize);
            } else {
                bx = nextX;
                nextX += width + gap;
            }
            layouts.add(new TopBarTypes.TopBarButtonLayout(id, bx, width,
                    "", true, coreButton.active));
        }
        return layouts;
    }

    /** release 只清理最初按下的所有者；移入其他按钮不会伪造 pressed 状态。 */
    public void mouseReleased(int button) {
        this.pointerCapture.release(button);
    }

    /** 切屏、关闭与失焦时清理瞬时按下所有权，避免下一次打开仍显示按下态。 */
    public void clearTransientInputState() {
        this.pointerCapture.clear();
    }

    // ======================== 按钮渲染 ========================

    /**
     * 根据按钮是纯图标按钮还是文本按钮，将其渲染分发至对应的绘制方法。
     */
    private void drawTopButton(LegacyGuiGraphics g, int mouseX, int mouseY,
                               TopBarTypes.TopBarButtonLayout button) {
        drawTopIconButton(g, mouseX, mouseY, button);
    }

    /**
     * 渲染纯图标顶部栏按钮。优先尝试通过
     * {@link TopBarIconRenderer#topbarModeTexture(TopBarTypes.TopBarButtonId, boolean, boolean, boolean)} 绘制贴图图标；
     * 若无可用贴图，则回退调用 {@link TopBarIconRenderer#renderIcon} 绘制像素矢量图标。
     * <p>
     * 按钮背景色会根据激活、按下与悬停状态动态切换。
     */
    private void drawTopIconButton(LegacyGuiGraphics g, int mouseX, int mouseY,
                                   TopBarTypes.TopBarButtonLayout button) {
        int x = button.x();
        int y = topBarButtonY();
        int w = button.width();
        int h = topBarButtonHeight();
        boolean hovered = UiRect.contains(x, y, w, h, mouseX, mouseY);
        boolean pressed = hovered
                && this.pointerCapture.ownerOf(PRIMARY_MOUSE_BUTTON) == button.id();

        TopBarIconRenderer.renderBlended(
                g, button.id(), x + (w - h) / 2, y, h,
                TopBarIconRenderer.visualState(button.active(), hovered, pressed),
                iconTransitions, Config.isUiAnimationsEnabled());
    }

    /** 顶栏正式按钮统一从四语言键显示 Tooltip，避免图标含义依赖猜测。 */
    private void renderHoveredTooltip(LegacyGuiGraphics g, int mouseX, int mouseY,
                                      List<TopBarTypes.TopBarButtonLayout> buttons) {
        int btnY = topBarButtonY();
        int btnH = topBarButtonHeight();
        for (TopBarTypes.TopBarButtonLayout button : buttons) {
            if (UiRect.contains(button.x(), btnY, button.width(), btnH,
                    mouseX, mouseY)) {
                String tooltip = I18n.format(TopBarIconRenderer.tooltipKey(button.id()));
                g.renderTooltipText(tooltip, mouseX, mouseY);
                return;
            }
        }
    }

    /**
     * 将顶部栏下方的指南提示条渲染委托给 {@link BuilderScreen}。
     */
    private void renderTopGuideHint(LegacyGuiGraphics g,
                                    List<TopBarTypes.TopBarButtonLayout> topButtons) {
        screen.renderTopGuideHint(g, topButtons);
    }

    // ======================== 辅助方法 ========================

    /**
     * 将当前 {@link BuilderMode} 映射为 {@link TopAction} 分类，
     * 用于决定哪个模式按钮应处于激活高亮状态。
     *
     * @return 解析得到的 {@link TopAction}（默认回退为 {@link TopAction#INTERACT}）
     */
    public TopAction topActionForMode() {
        if (screen.isBlueprintPlacementModeLocked()) {
            return TopAction.INTERACT;
        }
        switch (this.controller.getMode()) {
            case INTERACT: return TopAction.INTERACT;
            case LINK_STORAGE: return TopAction.LINK;
            case FUNNEL: return TopAction.FUNNEL;
            case ROTATE: return TopAction.ROTATE;
            default: return TopAction.INTERACT;
        }
    }

    private static boolean visible(TopBarUiState state, TopBarUiButtonId id) {
        TopBarUiButton button = state.button(id);
        return button != null && button.visible;
    }

    private static TopBarUiButtonId coreId(TopBarTypes.TopBarButtonId id) {
        return TopBarUiButtonId.valueOf(id.name());
    }

    private static TopBarTypes.TopBarButtonId productionId(TopBarUiButtonId id) {
        return TopBarTypes.TopBarButtonId.valueOf(id.name());
    }

    private static String modeTranslationKey(TopBarUiState.Mode mode) {
        switch (mode) {
            case INTERACT: return "screen.rtsbuilding.mode.interact";
            case LINK_STORAGE: return "screen.rtsbuilding.mode.link_storage";
            case FUNNEL: return "screen.rtsbuilding.mode.funnel";
            case CAMERA: return "screen.rtsbuilding.mode.camera";
            case ROTATE: return "screen.rtsbuilding.mode.rotate";
            case IDLE: return "screen.rtsbuilding.mode.idle";
            default: return "screen.rtsbuilding.mode.idle";
        }
    }

}
