package com.rtsbuilding.rtsbuilding.client.screen.topbar;

import com.rtsbuilding.rtsbuilding.Config;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.input.overlay.LegacyGuiGraphics;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import com.rtsbuilding.rtsbuilding.common.build.BuilderMode;
import com.rtsbuilding.rtsbuilding.uicore.geometry.UiRect;
import com.rtsbuilding.rtsbuilding.uicore.routing.PointerCapture;
import com.rtsbuilding.rtsbuilding.uicore.topbar.TopBarUiAction;
import com.rtsbuilding.rtsbuilding.uicore.topbar.TopBarUiButton;
import com.rtsbuilding.rtsbuilding.uicore.topbar.TopBarUiButtonId;
import com.rtsbuilding.rtsbuilding.uicore.topbar.TopBarUiState;
import com.rtsbuilding.rtsbuilding.uikit.animation.SystemUiClock;
import com.rtsbuilding.rtsbuilding.uikit.animation.UiEasing;
import com.rtsbuilding.rtsbuilding.uikit.animation.UiStateBlendAnimationSet;
import com.rtsbuilding.rtsbuilding.uikit.theme.RtsMainlineTheme;
import net.minecraft.client.resources.I18n;
import cpw.mods.fml.client.config.GuiUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreenConstants.*;

/**
 * Orchestrates the top bar panel: builds the button layout, renders all buttons
 * (both icon-only and text-based), handles mouse clicks that dispatch to the
 * appropriate mode/action, and renders the two-line status bar below the buttons.
 * <p>
 * This panel is owned by {@link BuilderScreen} and is the single point of contact
 * between the screen layer and the top bar UI data. It holds no direct rendering
 * state of its own — the appearance of each button is computed fresh every frame.
 * <p>
 * <b>Key responsibilities:</b>
 * <ul>
 *   <li>Layout construction ({@link #buildTopBarButtonLayouts()})</li>
 *   <li>Button rendering ({@link #render(LegacyGuiGraphics, int, int)})</li>
 *   <li>Click dispatch ({@link #handleClick(double, double)})</li>
 *   <li>Status bar text composition</li>
 * </ul>
 *
 * @see TopBarTypes.TopBarButtonId
 * @see TopBarTypes.TopBarButtonLayout
 * @see TopBarIconRenderer
 */
public final class TopBarPanel {
    private static final int PRIMARY_MOUSE_BUTTON = 0;

    /**
     * Maps the current {@link BuilderMode} to a high-level action category used
     * for highlighting the corresponding mode button in the top bar.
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

    // ======================== Lifecycle ========================

    /**
     * Initialises this panel with references to the owning screen and controller.
     * Must be called once before any render or click methods are invoked.
     *
     * @param screen     the owning {@link BuilderScreen}
     * @param controller the active {@link ClientRtsController}
     */
    public void init(BuilderScreen screen, ClientRtsController controller) {
        this.screen = screen;
        this.controller = controller;
    }

    // ======================== Render ========================

    /**
     * Renders the top bar: all mode/action buttons followed by a two-line
     * status bar showing the current mode, storage link status, and
     * shape-editing state.
     */
    public void render(LegacyGuiGraphics g, int mouseX, int mouseY) {
        screen.ensureFillModeForShape(this.controller.getBuildShape());
        TopBarUiState state = TopBarUiAdapter.snapshot(screen, controller);
        List<TopBarTypes.TopBarButtonLayout> topButtons = buildTopBarButtonLayouts(state);
        for (TopBarTypes.TopBarButtonLayout button : topButtons) {
            drawTopButton(g, mouseX, mouseY, button);
        }
        renderGtnhActionPills(g, topButtons, mouseX, mouseY);

        // ---- Pure-Client Legit Projection Status Bar (centered cleanly between NEI Bookmarks & Item Grid) ----
        int statusX = screen.centerLeftX() + 6;
        int statusW = Math.max(120, screen.centerWidth() - 12);
        int btnY = topBarButtonY();
        int row1Y = btnY + topBarButtonHeight() + 3;
        int row2Y = Math.min(TOP_H - 12, row1Y + 11);

        int pendingProj = com.gtnhrts.projection.ProjectionManager.get().countPendingOrActive();
        int failedProj = com.gtnhrts.projection.ProjectionManager.get().countFailed();
        boolean autoOn = com.gtnhrts.projection.ProjectionManager.get().isAutoBuildEnabled();
        String row1 = com.gtnhrts.client.RtsI18n.tr(
                "gtnhrts.rts.topbar.controls_hint",
                "Hold Ctrl + Move Mouse: Rotate | WASD: Move | Mid-Drag: Pan | Right-Click: Project | Left-Click: Remove Ghost | R: Rotate");

        com.gtnhrts.execution.ProductionJob activeJob = com.gtnhrts.execution.TaskManager.get().getActiveJob();
        com.gtnhrts.projection.GhostProjection activeProj = com.gtnhrts.execution.TaskManager.get().getActiveProjection();
        String taskDetail;
        if (activeJob != null) {
            taskDetail = activeJob.getCurrentStepText();
        } else if (activeProj != null) {
            taskDetail = activeProj.getStatusDetail().isEmpty()
                    ? activeProj.itemKey.displayName
                    : activeProj.getStatusDetail();
        } else {
            taskDetail = com.gtnhrts.client.RtsI18n.tr(
                    "gtnhrts.rts.topbar.idle_hint",
                    "Ready - Click NEI on right or Bookmarks on left to select a block/machine for projection");
        }
        String facingStr = com.gtnhrts.projection.ProjectionManager.facingLabel(
                com.gtnhrts.projection.ProjectionManager.get().getPlacementFacing());
        String row2 = com.gtnhrts.client.RtsI18n.trf(
                "gtnhrts.rts.topbar.proj_status",
                "Facing: %s | Projections: %d active%s | Auto-Build: %s | %s",
                facingStr,
                pendingProj,
                failedProj > 0 ? com.gtnhrts.client.RtsI18n.trf("gtnhrts.rts.topbar.failed_part", " (%d failed)", failedProj) : "",
                autoOn ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.on", "ON")
                        : com.gtnhrts.client.RtsI18n.tr("gtnhrts.paused", "PAUSED"),
                taskDetail)
                + (state.shapeStatus.isEmpty() ? "" : "    " + state.shapeStatus);

        com.gtnhrts.ui.theme.RtsTheme.Palette pal = com.gtnhrts.ui.theme.RtsTheme.resolvedPalette();
        g.drawString(screen.font(), screen.trimToWidth(row1, statusW), statusX, row1Y,
                pal.muted, false);
        g.drawString(screen.font(), screen.trimToWidth(row2, statusW), statusX, row2Y,
                (failedProj > 0 ? pal.trmDanger()
                        : (pendingProj > 0 ? pal.trmOk() : pal.trmAccentText())), false);
        renderHoveredTooltip(g, mouseX, mouseY, topButtons);
    }

    private int topBarButtonSize() {
        // Compact 20px buttons at narrow GUI scale 4 so ALL 6 icons + [Auto-Build][Undo][Clear] fit together!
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

        // Priority right-to-left before GEAR: [Auto-Build:ON/OFF] FIRST (always visible!), then [Undo], then [Clear]
        boolean autoOn = com.gtnhrts.projection.ProjectionManager.get().isAutoBuildEnabled();
        String autoLbl = autoOn
                ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.rts.pill.auto_on", "Auto-Build: ON")
                : com.gtnhrts.client.RtsI18n.tr("gtnhrts.rts.pill.auto_off", "Auto-Build: OFF");
        int wAuto = screen.font().getStringWidth(autoLbl) + pad;
        if (rightCursor - wAuto >= minLeft) {
            rightCursor -= wAuto;
            drawPill(g, rightCursor, y, wAuto, h, autoLbl, autoOn,
                    UiRect.contains(rightCursor, y, wAuto, h, mouseX, mouseY),
                    com.gtnhrts.gui.PlannerTheme.KEY_GREEN, com.gtnhrts.gui.PlannerTheme.OK_INK);
            rightCursor -= gap;
        }

        int undoCount = com.gtnhrts.projection.ProjectionManager.get().getUndoCount();
        if (undoCount > 0) {
            String undoLbl = formatCompactPill(
                    com.gtnhrts.client.RtsI18n.trf("gtnhrts.rts.pill.undo", "Undo (%d)", undoCount), compact);
            int wUndo = screen.font().getStringWidth(undoLbl) + pad;
            if (rightCursor - wUndo >= minLeft) {
                rightCursor -= wUndo;
                drawPill(g, rightCursor, y, wUndo, h, undoLbl, false,
                        UiRect.contains(rightCursor, y, wUndo, h, mouseX, mouseY),
                        com.gtnhrts.gui.PlannerTheme.KEY_GOLD, com.gtnhrts.gui.PlannerTheme.GOLD);
                rightCursor -= gap;
            }
        }

        int totalProj = com.gtnhrts.projection.ProjectionManager.get().size();
        if (totalProj > 0) {
            String clearLbl = formatCompactPill(
                    com.gtnhrts.client.RtsI18n.trf("gtnhrts.rts.pill.clear", "Clear (%d)", totalProj), compact);
            int wClear = screen.font().getStringWidth(clearLbl) + pad;
            if (rightCursor - wClear >= minLeft) {
                rightCursor -= wClear;
                drawPill(g, rightCursor, y, wClear, h, clearLbl, false,
                        UiRect.contains(rightCursor, y, wClear, h, mouseX, mouseY),
                        com.gtnhrts.gui.PlannerTheme.KEY_RED, com.gtnhrts.gui.PlannerTheme.RED_INK);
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

        boolean autoOn = com.gtnhrts.projection.ProjectionManager.get().isAutoBuildEnabled();
        String autoLbl = autoOn
                ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.rts.pill.auto_on", "Auto-Build: ON")
                : com.gtnhrts.client.RtsI18n.tr("gtnhrts.rts.pill.auto_off", "Auto-Build: OFF");
        int wAuto = screen.font().getStringWidth(autoLbl) + pad;
        if (rightCursor - wAuto >= minLeft) {
            rightCursor -= wAuto;
            if (UiRect.contains(rightCursor, y, wAuto, h, mouseX, mouseY)) {
                boolean next = com.gtnhrts.projection.ProjectionManager.get().toggleAutoBuild();
                com.gtnhrts.projection.ProjectionManager.postHudToast(
                        com.gtnhrts.client.RtsI18n.tr(
                                next ? "chat.gtnhrts.projection.auto_enabled" : "chat.gtnhrts.projection.auto_paused",
                                next ? "[GTNH-RTS] Auto-build projections: ON" : "[GTNH-RTS] Auto-build projections: PAUSED"));
                return true;
            }
            rightCursor -= gap;
        }

        int undoCount = com.gtnhrts.projection.ProjectionManager.get().getUndoCount();
        if (undoCount > 0) {
            String undoLbl = formatCompactPill(
                    com.gtnhrts.client.RtsI18n.trf("gtnhrts.rts.pill.undo", "Undo (%d)", undoCount), compact);
            int wUndo = screen.font().getStringWidth(undoLbl) + pad;
            if (rightCursor - wUndo >= minLeft) {
                rightCursor -= wUndo;
                if (UiRect.contains(rightCursor, y, wUndo, h, mouseX, mouseY)) {
                    com.gtnhrts.projection.ProjectionManager.get().undoLastAction();
                    return true;
                }
                rightCursor -= gap;
            }
        }

        int totalProj = com.gtnhrts.projection.ProjectionManager.get().size();
        if (totalProj > 0) {
            String clearLbl = formatCompactPill(
                    com.gtnhrts.client.RtsI18n.trf("gtnhrts.rts.pill.clear", "Clear (%d)", totalProj), compact);
            int wClear = screen.font().getStringWidth(clearLbl) + pad;
            if (rightCursor - wClear >= minLeft) {
                rightCursor -= wClear;
                if (UiRect.contains(rightCursor, y, wClear, h, mouseX, mouseY)) {
                    com.gtnhrts.projection.ProjectionManager.get().clearAll();
                    com.gtnhrts.execution.TaskManager.get().stopAll(false);
                    com.gtnhrts.projection.ProjectionManager.postHudToast(
                            com.gtnhrts.client.RtsI18n.trf("chat.gtnhrts.projection.cleared",
                                    "[GTNH-RTS] Cleared %d ghost projection(s)", totalProj));
                    return true;
                }
            }
        }
        return false;
    }

    private void drawPill(LegacyGuiGraphics g, int x, int y, int w, int h, String label,
                          boolean active, boolean hovered, int activeBg, int accentColor) {
        com.gtnhrts.ui.theme.RtsTheme.Palette pal = com.gtnhrts.ui.theme.RtsTheme.resolvedPalette();
        int fill = active ? pal.accent
                : (hovered ? pal.trmInkHover() : pal.trmGroupBg());
        int edge = active ? pal.accent : (hovered ? pal.trmLine() : pal.trmHairline());
        com.gtnhrts.ui.glass.LiquidGlassRenderer.drawSdfPanel(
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

    // ======================== Click Handling ========================

    /**
     * Checks whether the mouse click falls within any top bar button and dispatches
     * the corresponding action. Also closes the gear menu if the click lands outside
     * all buttons.
     *
     * @param mouseX the X coordinate of the mouse click
     * @param mouseY the Y coordinate of the mouse click
     * @return {@code true} if a button was hit (click consumed), {@code false} otherwise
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

    // ======================== Layout Builder ========================

    /**
     * Builds the ordered list of all top bar button layouts for the current frame.
     * <p>
     * Buttons are arranged left-to-right: mode buttons first (INTERACT, LINK,
     * FUNNEL, ROTATE — each gated by progression), then a separator, then action
     * buttons (QUICK_BUILD, QUEST_DETECT, CHUNK_VIEW, GUIDE), then a
     * right-aligned GEAR button.
     * <p>
     * Mode buttons track their active state via {@link #topActionForMode()}.
     * Action buttons track their active state separately (open/visible toggles).
     *
     * @return a new list of {@link TopBarTypes.TopBarButtonLayout}s for this frame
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

    // ======================== Button Rendering ========================

    /**
     * Routes the rendering of a single top bar button to the appropriate
     * method based on whether it is icon-only or text-based.
     */
    private void drawTopButton(LegacyGuiGraphics g, int mouseX, int mouseY,
                               TopBarTypes.TopBarButtonLayout button) {
        drawTopIconButton(g, mouseX, mouseY, button);
    }

    /**
     * Renders an icon-only top bar button. Tries a texture icon first via
     * {@link TopBarIconRenderer#topbarModeTexture(TopBarTypes.TopBarButtonId, boolean, boolean, boolean)};
     * if no texture is available, draws a pixel-art icon via
     * {@link TopBarIconRenderer#renderIcon}.
     * <p>
     * The button background colour changes based on active, pressed, and hovered states.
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
     * Delegates guide hint rendering below the top bar to {@link BuilderScreen}.
     */
    private void renderTopGuideHint(LegacyGuiGraphics g,
                                    List<TopBarTypes.TopBarButtonLayout> topButtons) {
        screen.renderTopGuideHint(g, topButtons);
    }

    // ======================== Helpers ========================

    /**
     * Maps the current {@link BuilderMode} to a {@link TopAction} category,
     * used to determine which mode button should appear active/highlighted.
     *
     * @return the resolved {@link TopAction} (defaults to {@link TopAction#INTERACT})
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
