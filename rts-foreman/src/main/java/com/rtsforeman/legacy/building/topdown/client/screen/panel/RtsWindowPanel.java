package com.rtsforeman.legacy.building.topdown.client.screen.panel;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.Config;
import com.rtsforeman.legacy.building.topdown.client.screen.canvas.MinecraftUiCanvas;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.widget.WindowButton;
import com.rtsforeman.legacy.building.topdown.common.persist.BoundsProvider;
import com.rtsforeman.legacy.building.topdown.common.persist.PersistableProperty;
import com.rtsforeman.legacy.ui.core.geometry.UiRect;
import com.rtsforeman.legacy.ui.core.event.UiEventReply;
import com.rtsforeman.legacy.ui.core.event.UiKeyEvent;
import com.rtsforeman.legacy.ui.core.event.UiPointerEvent;
import com.rtsforeman.legacy.ui.core.routing.UiEventTarget;
import com.rtsforeman.legacy.ui.kit.animation.SystemUiClock;
import com.rtsforeman.legacy.ui.kit.animation.UiEasing;
import com.rtsforeman.legacy.ui.kit.animation.UiFloatAnimation;
import com.rtsforeman.legacy.ui.kit.canvas.UiChromeRenderer;
import com.rtsforeman.legacy.ui.kit.theme.UiColor;
import com.rtsforeman.legacy.ui.kit.theme.RtsMainlineTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.util.ResourceLocation;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.ChatComponentText;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.util.List;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 可移动 RTS 窗口面板的基类。
 *
 * <p>本类负责窗口外框、边界、拖拽/缩放状态、关闭处理以及窗口矩形区域的默认输入拦截；
 * 明确不持有游戏状态、网络通信、存储覆盖层逻辑或镜头控制。
 * 这种职责分离使我们可以逐个迁移可见面板，同时保证现有的容器覆盖层与旧版输入门控机制无缝运行。
 */
public abstract class RtsWindowPanel implements RtsPanel, BoundsProvider, UiEventTarget {
    private static final AtomicLong NEXT_Z_ORDER = new AtomicLong();
    private static final int DEFAULT_TITLE_BAR_H = 20;
    private static final int DEFAULT_MIN_W = 80;
    private static final int DEFAULT_MIN_H = 60;
    private static final int DEFAULT_RESIZE_BORDER = 5;
    private static final int SCREEN_MARGIN = 4;
    private static final int CLOSE_BUTTON_SIZE = 14;
    private static final int CLOSE_SHEET_W = 450;
    private static final int CLOSE_SHEET_H = 900;
    private static final int CLOSE_STATE_H = 450;
    private static final ResourceLocation CLOSE_BUTTON_TEXTURE = new ResourceLocation(
            "rtsbuilding", "textures/gui/general/close_button.png");
    private static final int SNAP_THRESHOLD = 6;

    protected BuilderScreen screen;
    protected ClientRtsController controller;
    protected int windowX;
    protected int windowY;
    protected int windowWidth;
    protected int windowHeight;
    protected boolean open;
    protected boolean mouseHovering;
    protected boolean draggable = true;
    protected boolean resizable = false;
    protected boolean closable = true;

    private int defaultWidth;
    private int defaultHeight;
    private boolean positionInitialized;
    private long lastClickTime = NEXT_Z_ORDER.incrementAndGet();
    private boolean dragging;
    private double dragOffsetX;
    private double dragOffsetY;
    private boolean resizing;
    private ResizeEdge resizeEdge = ResizeEdge.NONE;
    private int resizeStartMouseX;
    private int resizeStartMouseY;
    private int resizeStartWidth;
    private int resizeStartHeight;
    private int resizeStartWindowX;
    private int resizeStartWindowY;
    private WindowButton closeButton;
    private boolean boundsDirty;
    private boolean userBoundsPreference;
    private final UiFloatAnimation hoverBorderAnimation =
            new UiFloatAnimation(SystemUiClock.INSTANCE, 0.0D);
    private boolean hoverBorderTarget;

    /**
     * 磁滞标志：为 {@code true} 时使用更宽的阈值（{@code SNAP_THRESHOLD * 2}）来脱离当前吸附状态。
     * 在鼠标按下（开始拖拽）时置位，松开鼠标时清除，防止鼠标微小移动导致面板反复重新吸附，使脱离手感更顺滑。
     */
    private boolean snapEngaged;

    /**
     * 置位后，{@code render()} 方法将跳过悬停检测，使窗口外框与内容不显示悬停高亮。
     * 由 {@link RtsFloatingWindowLayer} 用于抑制被上层重叠窗口遮挡的下层窗口悬停效果。
     */
    private boolean skipHoverDetection;

    public enum ResizeCursor {
        DEFAULT,
        RESIZE_EW,
        RESIZE_NS,
        RESIZE_NWSE,
        RESIZE_NESW
    }

    protected enum ResizeEdge {
        NONE,
        LEFT,
        RIGHT,
        TOP,
        BOTTOM,
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT
    }

    /**
     * 在窗口主体内部绘制面板专属内容。基类在调用此方法前已完成外框/标题栏绘制并启用了内容区裁剪（scissor）。
     */
    protected abstract void renderContent(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick);

    /**
     * 处理内容区域内的鼠标点击。返回 {@code true} 表示消费该点击；返回 {@code false} 时事件仍被限制在窗口边界内不会穿透。
     */
    protected abstract void handleContentClick(double mouseX, double mouseY, int button);

    /** 返回显示在窗口标题栏上的本地化标题。 */
    protected abstract IChatComponent getTitle();

    /** 窗口首次打开或重置时使用的默认宽度。 */
    protected abstract int getDefaultWidth();

    /** 窗口首次打开或重置时使用的默认高度。 */
    protected abstract int getDefaultHeight();

    /** 在确定 {@link #windowWidth} 之后计算默认窗口坐标。 */
    protected abstract void computeDefaultPosition();

    // ======================== 可持久化属性 ========================

    /**
     * 返回此面板声明的可持久化属性列表。
     * <p>Manager 的 {@code persistUiState()} 和 {@code applyStoredUiState()} 会遍历此列表，
     * 自动完成运行时状态 ↔ UiState 的双向同步。
     * <p>默认返回空列表。子类可重写以声明需要持久化的属性。
     */
    public List<PersistableProperty> persistableProperties() {
        return Collections.emptyList();
    }

    @Override
    public void init(BuilderScreen screen, ClientRtsController controller) {
        this.screen = screen;
        this.controller = controller;
        this.defaultWidth = Math.max(getMinWindowWidth(), getDefaultWidth());
        this.defaultHeight = Math.max(getMinWindowHeight(), getDefaultHeight());
        this.closeButton = createCloseButton();
    }

    @Override
    public void render(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (!this.open || !canShowWindow()) {
            this.mouseHovering = false;
            return;
        }
        initializePosition();
        clampWindowToScreen();
        this.mouseHovering = !this.skipHoverDetection && isInsideWindow(mouseX, mouseY);
        updateHoverBorderAnimation(this.mouseHovering);

        // 当窗口被上层窗口遮挡时，全局抑制所有子按钮的悬停高亮效果
        // 必须在 renderWindowFrame 之前设置，因为关闭按钮会在该方法中渲染
        if (this.skipHoverDetection) {
            WindowButton.setGlobalSkipHover(true);
        }
        try {
            renderWindowFrame(g, mouseX, mouseY);
            // 先刷新窗口外框批次（不启用 scissor），防止外边框被后续的
            // 内容区裁剪框截断。
            // 必须与内容区分开刷新，因为窗口边框位于
            // 内容裁剪区域之外。
            if (shouldClipContent()) {
                enableContentScissor(g);
            }
            renderContent(g, mouseX, mouseY, partialTick);
            // 在 scissor 仍生效时刷新内容批次，使物品图标（renderItem）和
            // 文本批处理顶点在光栅化阶段被严格裁剪在内容区域内，
            // 防止画面溢出到相邻面板。
        } finally {
            if (this.skipHoverDetection) {
                WindowButton.setGlobalSkipHover(false);
            }
            if (shouldClipContent()) {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
        }
    }

    public void render(LegacyGuiGraphics g, int mouseX, int mouseY) {
        render(g, mouseX, mouseY, 0.0F);
    }

    public boolean isOpen() {
        return this.open;
    }

    public boolean isVisibleWindow() {
        return this.open && canShowWindow();
    }

    public void setOpen(boolean open) {
        boolean wasOpen = this.open;
        if (open && !wasOpen) {
            initializePosition();
        }
        this.open = open;
        if (!open && wasOpen) {
            onClose();
        }
    }

    public void toggleOpen() {
        setOpen(!this.open);
    }

    public int getWindowX() {
        return this.windowX;
    }

    public int getWindowY() {
        return this.windowY;
    }

    public int getWindowWidth() {
        return this.windowWidth;
    }

    public int getWindowHeight() {
        return this.windowHeight;
    }

    public long getLastClickTime() {
        return lastClickTime;
    }

    public void markBroughtToFront() {
        // 单调序号比 nanoTime 更适合做 z-order：不会因时钟粒度产生并列窗口。
        this.lastClickTime = NEXT_Z_ORDER.incrementAndGet();
    }

    public boolean hasInitializedBounds() {
        return this.positionInitialized;
    }

    public boolean hasUserBoundsPreference() {
        return this.userBoundsPreference;
    }

    public void setPosition(int x, int y) {
        ensureSizeInitialized();
        this.windowX = x;
        this.windowY = y;
        this.positionInitialized = true;
        clampWindowToScreen();
        markUserBoundsDirty();
    }

    /**
     * 在单次调用中同时设置窗口坐标与尺寸，随后统一执行一次屏幕边界夹紧。
     * 避免分别调用 {@link #setSize} 与 {@link #setPosition} 时产生中间态夹紧副作用。
     */
    public void setBounds(int x, int y, int width, int height) {
        this.windowX = x;
        this.windowY = y;
        this.windowWidth = Math.max(getMinWindowWidth(), width);
        this.windowHeight = Math.max(getMinWindowHeight(), height);
        clampWindowSize();
        this.positionInitialized = true;
        clampWindowToScreen();
        markUserBoundsDirty();
    }

    /**
     * 为锚定/临时窗口设置边界，而不将其标记为用户手动排布偏好。
     * 适用于位置跟随按钮的下拉式面板，而非用户可自由移动的浮动窗口。
     */
    public void setTransientBounds(int x, int y, int width, int height) {
        this.windowX = x;
        this.windowY = y;
        this.windowWidth = Math.max(getMinWindowWidth(), width);
        this.windowHeight = Math.max(getMinWindowHeight(), height);
        clampWindowSize();
        this.positionInitialized = true;
        clampWindowToScreen();
        this.userBoundsPreference = false;
    }

    public void setSize(int width, int height) {
        ensureSizeInitialized();
        this.windowWidth = width;
        this.windowHeight = height;
        clampWindowSize();
        clampWindowToScreen();
        markUserBoundsDirty();
    }

    public void resetToDefaultBounds() {
        this.windowWidth = this.defaultWidth;
        this.windowHeight = this.defaultHeight;
        clampWindowSize();
        computeDefaultPosition();
        clampWindowToScreen();
        this.positionInitialized = true;
        markUserBoundsDirty();
    }

    public boolean consumeBoundsDirty() {
        boolean dirty = this.boundsDirty;
        this.boundsDirty = false;
        return dirty;
    }

    public boolean isInsideWindow(double mouseX, double mouseY) {
        return mouseX >= this.windowX && mouseX < this.windowX + this.windowWidth
                && mouseY >= this.windowY && mouseY < this.windowY + this.windowHeight;
    }

    /**
     * 抑制下一次渲染调用中的悬停检测，使窗口外框与按钮不显示悬停状态。
     * 由 {@link RtsFloatingWindowLayer} 用于被遮挡的下层窗口。
     */
    void setSkipHoverDetection(boolean skip) {
        this.skipHoverDetection = skip;
    }

    public boolean isInsideWindowOrResizeBorder(double mouseX, double mouseY) {
        int border = getResizeBorderWidth();
        return mouseX >= this.windowX - border && mouseX < this.windowX + this.windowWidth + border
                && mouseY >= this.windowY - border && mouseY < this.windowY + this.windowHeight + border;
    }

    public boolean isInsideResizableBorder(double mouseX, double mouseY) {
        return currentResizeCursor(mouseX, mouseY) != ResizeCursor.DEFAULT;
    }

    public ResizeCursor currentResizeCursor(double mouseX, double mouseY) {
        if (!this.open || !canShowWindow() || !this.resizable) {
            return ResizeCursor.DEFAULT;
        }
        initializePosition();
        ResizeEdge edge = this.resizing ? this.resizeEdge : getResizeEdgeAt((int) mouseX, (int) mouseY);
        switch (edge) {
            case LEFT: case RIGHT: return ResizeCursor.RESIZE_EW;
            case TOP: case BOTTOM: return ResizeCursor.RESIZE_NS;
            case TOP_LEFT: case BOTTOM_RIGHT: return ResizeCursor.RESIZE_NWSE;
            case TOP_RIGHT: case BOTTOM_LEFT: return ResizeCursor.RESIZE_NESW;
            case NONE: default: return ResizeCursor.DEFAULT;
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return handleClick(mouseX, mouseY, button);
    }

    public boolean handleClick(double mouseX, double mouseY, int button) {
        if (!this.open || !canShowWindow()) {
            return false;
        }
        initializePosition();
        if (button == 0) {
            if (this.closable && this.closeButton != null && this.closeButton.mouseClicked(mouseX, mouseY, button)) {
                setOpen(false);
                return true;
            }
            if (this.resizable) {
                ResizeEdge edge = getResizeEdgeAt((int) mouseX, (int) mouseY);
                if (edge != ResizeEdge.NONE) {
                    beginResize(edge, mouseX, mouseY);
                    return true;
                }
            }
            if (this.draggable && isInsideTitleBar(mouseX, mouseY)) {
                this.dragging = true;
                this.dragOffsetX = mouseX - this.windowX;
                this.dragOffsetY = mouseY - this.windowY;
                this.snapEngaged = false;
                return true;
            }
            if (isInsideWindow(mouseX, mouseY)) {
                handleContentClick(mouseX, mouseY, button);
                return true;
            }
        }
        return isInsideWindow(mouseX, mouseY);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!this.open || button != 0) {
            return false;
        }
        if (this.resizing) {
            int beforeX = this.windowX;
            int beforeY = this.windowY;
            int beforeW = this.windowWidth;
            int beforeH = this.windowHeight;
            resizeToMouse((int) mouseX, (int) mouseY);
            if (beforeX != this.windowX || beforeY != this.windowY
                    || beforeW != this.windowWidth || beforeH != this.windowHeight) {
                markUserBoundsDirty();
            }
            return true;
        }
        if (this.dragging) {
            int beforeX = this.windowX;
            int beforeY = this.windowY;
            this.windowX = (int) (mouseX - this.dragOffsetX);
            this.windowY = (int) (mouseY - this.dragOffsetY);
            clampWindowToScreen();
            snapToNearbyPanel();
            if (beforeX != this.windowX || beforeY != this.windowY) {
                markUserBoundsDirty();
            }
            return true;
        }
        return false;
    }

    public boolean handleMouseDragged(double mouseX, double mouseY, int button) {
        return mouseDragged(mouseX, mouseY, button, 0.0D, 0.0D);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (!this.open) {
            this.dragging = false;
            this.resizing = false;
            this.resizeEdge = ResizeEdge.NONE;
            return false;
        }
        if (button == 0) {
            boolean boundsChanged = this.dragging || this.resizing;
            this.dragging = false;
            this.snapEngaged = false;
            this.resizing = false;
            this.resizeEdge = ResizeEdge.NONE;
            if (boundsChanged) {
                onBoundsChanged();
            }
        }
        return isInsideWindow(mouseX, mouseY);
    }

    public void handleMouseReleased(double mouseX, double mouseY, int button) {
        mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!isVisibleWindow() || !isInsideWindow(mouseX, mouseY)) {
            return false;
        }
        handleContentScroll(mouseX, mouseY, scrollX, scrollY);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!this.open) {
            return false;
        }
        if (this.closable && keyCode == Keyboard.KEY_ESCAPE) {
            setOpen(false);
            return true;
        }
        return handleWindowKeyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        return this.open && handleWindowCharTyped(codePoint, modifiers);
    }

    @Override
    public UiEventReply handlePointer(UiPointerEvent event) {
        boolean handled;
        switch (event.getType()) {
            case PRESS: handled = mouseClicked(event.getX(), event.getY(), event.getButton()); break;
            case DRAG: handled = mouseDragged(event.getX(), event.getY(), event.getButton(),
                    event.getDeltaX(), event.getDeltaY()); break;
            case RELEASE: handled = mouseReleased(event.getX(), event.getY(), event.getButton()); break;
            case SCROLL: handled = mouseScrolled(event.getX(), event.getY(),
                    event.getDeltaX(), event.getDeltaY()); break;
            case MOVE: default: handled = false; break;
        }
        if (!handled) {
            return UiEventReply.PASS;
        }
        if (event.getType() == UiPointerEvent.Type.PRESS) {
            markBroughtToFront();
            return UiEventReply.CAPTURE_POINTER;
        }
        return UiEventReply.BLOCK_WORLD;
    }

    @Override
    public UiEventReply handleKey(UiKeyEvent event) {
        boolean handled;
        switch (event.getType()) {
            case PRESS: handled = keyPressed(event.getKeyCode(), event.getScanCode(), event.getModifiers()); break;
            case CHAR_TYPED: handled = charTyped(event.getCharacter(), event.getModifiers()); break;
            case RELEASE: default: handled = false; break;
        }
        return handled ? UiEventReply.BLOCK_WORLD : UiEventReply.PASS;
    }

    @Override
    public boolean handleEscape() {
        if (!isVisibleWindow() || !this.closable) {
            return false;
        }
        setOpen(false);
        return true;
    }

    @Override
    public void close() {
        setOpen(false);
    }

    protected int getTitleBarHeight() {
        return DEFAULT_TITLE_BAR_H;
    }

    protected int getMinWindowWidth() {
        return DEFAULT_MIN_W;
    }

    protected int getMinWindowHeight() {
        return DEFAULT_MIN_H;
    }

    protected int getResizeBorderWidth() {
        return DEFAULT_RESIZE_BORDER;
    }

    protected int getMaxWindowWidth() {
        return this.screen == null
                ? this.windowWidth
                : Math.max(getMinWindowWidth(), this.screen.centerWidth() - SCREEN_MARGIN * 2);
    }

    protected int getMaxWindowHeight() {
        if (this.screen == null) {
            return this.windowHeight;
        }
        int bottomSafe = this.screen.height
                - com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.NEI_SEARCH_BAR_CLEARANCE
                - com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.TAB_BAR_H
                - 6;
        return Math.max(getMinWindowHeight(), bottomSafe - this.screen.topBarBottomY() - 4);
    }

    protected int getBackgroundColor() {
        return RtsMainlineTheme.WINDOW_BACKGROUND.toArgb();
    }

    protected int getBorderLightColor() {
        return RtsMainlineTheme.WINDOW_BORDER_LIGHT.toArgb();
    }

    protected int getBorderDarkColor() {
        return RtsMainlineTheme.WINDOW_BORDER_DARK.toArgb();
    }

    protected int getHoverBorderLightColor() {
        return RtsMainlineTheme.WINDOW_BORDER_HOVER_LIGHT.toArgb();
    }

    protected int getHoverBorderDarkColor() {
        return RtsMainlineTheme.WINDOW_BORDER_HOVER_DARK.toArgb();
    }

    protected int getTitleBarColor() {
        return RtsMainlineTheme.WINDOW_TITLE.toArgb();
    }

    protected int getTitleTextColor() {
        return RtsMainlineTheme.WINDOW_TITLE_TEXT.toArgb();
    }

    protected boolean canShowWindow() {
        return true;
    }

    /** 子类仅在确实需要阻断全部背景 UI/世界输入时覆写。 */
    protected boolean isModalWindow() {
        return false;
    }

    protected boolean shouldClipContent() {
        return true;
    }

    protected int contentX() {
        return this.windowX + 1;
    }

    protected int contentY() {
        return this.windowY + getTitleBarHeight();
    }

    protected int contentWidth() {
        return Math.max(0, this.windowWidth - 2);
    }

    protected int contentHeight() {
        return Math.max(0, this.windowHeight - getTitleBarHeight() - 1);
    }

    protected boolean handleContentScroll(double mouseX, double mouseY, double scrollX, double scrollY) {
        return true;
    }

    protected boolean handleWindowKeyPressed(int keyCode, int scanCode, int modifiers) {
        return false;
    }

    protected boolean handleWindowCharTyped(char codePoint, int modifiers) {
        return false;
    }

    private WindowButton createCloseButton() {
        return new WindowButton(0, 0, CLOSE_BUTTON_SIZE, CLOSE_BUTTON_SIZE,
                new ChatComponentText(""), CLOSE_BUTTON_TEXTURE,
                0, 0,
                CLOSE_SHEET_W, CLOSE_STATE_H,
                CLOSE_STATE_H, CLOSE_STATE_H,
                CLOSE_SHEET_W, CLOSE_SHEET_H,
                button -> setOpen(false));
    }

    protected void onClose() {
    }

    /**
     * 当面板边界发生变化时调用的回调。
     * <p>基类实现会自动触发持久化，确保所有面板的拖拽/缩放结果被保存。
     * 子类如需额外处理应调用 {@code super.onBoundsChanged()}。
     */
    protected void onBoundsChanged() {
        if (this.screen != null) {
            this.screen.persistUiState();
        }
    }

    private void markUserBoundsDirty() {
        this.userBoundsPreference = true;
        this.boundsDirty = true;
        onBoundsChanged();
    }

    protected void positionBelow(RtsWindowPanel aboveWindow, int gap) {
        this.windowX = aboveWindow.windowX;
        this.windowY = aboveWindow.windowY + aboveWindow.windowHeight + gap;
        clampWindowToScreen();
    }

    private void renderWindowFrame(LegacyGuiGraphics g, int mouseX, int mouseY) {
        double hoverProgress = Config.isUiAnimationsEnabled()
                ? this.hoverBorderAnimation.value()
                : (this.mouseHovering ? 1.0D : 0.0D);
        int light = UiColor.interpolate(new UiColor(getBorderLightColor()),
                new UiColor(getHoverBorderLightColor()), hoverProgress).toArgb();
        int dark = UiColor.interpolate(new UiColor(getBorderDarkColor()),
                new UiColor(getHoverBorderDarkColor()), hoverProgress).toArgb();
        FontRenderer font = Minecraft.getMinecraft().fontRenderer;
        UiChromeRenderer.frame(new MinecraftUiCanvas(g, font, this.screen),
                new UiRect(this.windowX, this.windowY, this.windowWidth, this.windowHeight), 1.0D,
                new UiColor(getBackgroundColor()), new UiColor(light), new UiColor(dark));
        int titleH = getTitleBarHeight();
        if (titleH > 0) {
            g.fill(this.windowX + 1, this.windowY + 1, this.windowX + this.windowWidth - 1,
                    this.windowY + titleH, getTitleBarColor());
            // GTNH Planner 标志性的标题栏下方 1px 分割线 + 悬停时顶部的柔和金色强调条
            g.fill(this.windowX + 1, this.windowY + titleH - 1, this.windowX + this.windowWidth - 1,
                    this.windowY + titleH, 0xFF1D1F23);
            if (this.mouseHovering) {
                g.fill(this.windowX + 1, this.windowY + 1, this.windowX + this.windowWidth - 1,
                        this.windowY + 2, 0xFFFFD257);
            }
            String title = font.trimStringToWidth(getTitle().getUnformattedText(),
                    Math.max(8, this.windowWidth - 36));
            g.drawString(font, title, this.windowX + 8,
                    this.windowY + Math.max(1, (titleH - font.FONT_HEIGHT) / 2),
                    getTitleTextColor(), false);
        }
        if (this.closable && this.closeButton != null) {
            this.closeButton.setX(closeButtonX());
            this.closeButton.setY(closeButtonY());
            this.closeButton.render(g, mouseX, mouseY, 0.0F);
        }
    }

    /** 只在悬浮目标变化时重定向动画，避免每帧重启动导致边框永远追不上终值。 */
    private void updateHoverBorderAnimation(boolean hovering) {
        if (this.hoverBorderTarget == hovering) {
            return;
        }
        this.hoverBorderTarget = hovering;
        this.hoverBorderAnimation.animateTo(hovering ? 1.0D : 0.0D,
                90L, UiEasing.EASE_OUT_CUBIC);
    }

    private void enableContentScissor(LegacyGuiGraphics g) {
        int x1 = contentX();
        int y1 = contentY();
        int x2 = x1 + contentWidth();
        int y2 = y1 + contentHeight();
        this.screen.enableRtsScissor(g, x1, y1, x2, y2);
    }

    private boolean isInsideTitleBar(double mouseX, double mouseY) {
        return mouseX >= this.windowX && mouseX < this.windowX + this.windowWidth
                && mouseY >= this.windowY && mouseY < this.windowY + getTitleBarHeight();
    }

    private ResizeEdge getResizeEdgeAt(int mouseX, int mouseY) {
        int border = getResizeBorderWidth();
        boolean left = mouseX >= this.windowX - border && mouseX < this.windowX + border;
        boolean right = mouseX >= this.windowX + this.windowWidth - border
                && mouseX < this.windowX + this.windowWidth + border;
        boolean top = mouseY >= this.windowY - border && mouseY < this.windowY + border;
        boolean bottom = mouseY >= this.windowY + this.windowHeight - border
                && mouseY < this.windowY + this.windowHeight + border;
        if (top && left) {
            return ResizeEdge.TOP_LEFT;
        }
        if (top && right) {
            return ResizeEdge.TOP_RIGHT;
        }
        if (bottom && left) {
            return ResizeEdge.BOTTOM_LEFT;
        }
        if (bottom && right) {
            return ResizeEdge.BOTTOM_RIGHT;
        }
        if (left) {
            return ResizeEdge.LEFT;
        }
        if (right) {
            return ResizeEdge.RIGHT;
        }
        if (top) {
            return ResizeEdge.TOP;
        }
        if (bottom) {
            return ResizeEdge.BOTTOM;
        }
        return ResizeEdge.NONE;
    }

    private void beginResize(ResizeEdge edge, double mouseX, double mouseY) {
        this.resizing = true;
        this.resizeEdge = edge;
        this.resizeStartMouseX = (int) mouseX;
        this.resizeStartMouseY = (int) mouseY;
        this.resizeStartWidth = this.windowWidth;
        this.resizeStartHeight = this.windowHeight;
        this.resizeStartWindowX = this.windowX;
        this.resizeStartWindowY = this.windowY;
    }

    private void resizeToMouse(int mouseX, int mouseY) {
        int dx = mouseX - this.resizeStartMouseX;
        int dy = mouseY - this.resizeStartMouseY;
        switch (this.resizeEdge) {
            case RIGHT: this.windowWidth = this.resizeStartWidth + dx; break;
            case BOTTOM: this.windowHeight = this.resizeStartHeight + dy; break;
            case LEFT: adjustLeftEdge(dx); break;
            case TOP: adjustTopEdge(dy); break;
            case TOP_LEFT:
                adjustLeftEdge(dx);
                adjustTopEdge(dy);
                break;
            case TOP_RIGHT:
                this.windowWidth = this.resizeStartWidth + dx;
                adjustTopEdge(dy);
                break;
            case BOTTOM_LEFT:
                adjustLeftEdge(dx);
                this.windowHeight = this.resizeStartHeight + dy;
                break;
            case BOTTOM_RIGHT:
                this.windowWidth = this.resizeStartWidth + dx;
                this.windowHeight = this.resizeStartHeight + dy;
                break;
            case NONE: default: break;
        }
        clampWindowSize();
        clampWindowToScreen();
    }

    private void adjustLeftEdge(int dx) {
        int newWidth = this.resizeStartWidth - dx;
        int maxRight = this.resizeStartWindowX + this.resizeStartWidth;
        this.windowWidth = newWidth;
        clampWindowSize();
        this.windowX = maxRight - this.windowWidth;
    }

    private void adjustTopEdge(int dy) {
        int newHeight = this.resizeStartHeight - dy;
        int maxBottom = this.resizeStartWindowY + this.resizeStartHeight;
        this.windowHeight = newHeight;
        clampWindowSize();
        this.windowY = maxBottom - this.windowHeight;
    }

    private void initializePosition() {
        if (!this.positionInitialized) {
            initializeDefaultBounds();
        }
    }

    private void initializeDefaultBounds() {
        this.windowWidth = this.defaultWidth;
        this.windowHeight = this.defaultHeight;
        clampWindowSize();
        computeDefaultPosition();
        clampWindowToScreen();
        this.positionInitialized = true;
        this.userBoundsPreference = false;
    }

    private void ensureSizeInitialized() {
        if (this.windowWidth <= 0 || this.windowHeight <= 0) {
            this.windowWidth = this.defaultWidth;
            this.windowHeight = this.defaultHeight;
            clampWindowSize();
        }
    }

    private void clampWindowSize() {
        this.windowWidth = MathHelper.clamp(this.windowWidth, getMinWindowWidth(), getMaxWindowWidth());
        this.windowHeight = MathHelper.clamp(this.windowHeight, getMinWindowHeight(), getMaxWindowHeight());
    }

    private void clampWindowToScreen() {
        if (this.screen == null) {
            return;
        }
        // 将所有浮动窗口严格限制在左侧 NEI 书签栏与右侧 NEI 物品网格之间的中央视口内，
        // 且垂直方向严格位于顶部栏（TopBar）与折叠态底部指令坞（Command Dock）之间！
        int minX = this.screen.centerLeftX() + 2;
        int availW = Math.max(80, this.screen.centerWidth() - 4);
        if (this.windowWidth > availW) {
            this.windowWidth = availW;
        }
        int minY = this.screen.topBarBottomY() + 2;
        int bottomSafe = this.screen.height
                - com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.NEI_SEARCH_BAR_CLEARANCE
                - com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.TAB_BAR_H
                - 4;
        int availH = Math.max(getTitleBarHeight() + 36, bottomSafe - minY);
        if (this.windowHeight > availH) {
            this.windowHeight = availH;
        }
        int maxX = Math.max(minX, this.screen.centerRightX() - this.windowWidth - 2);
        int maxY = Math.max(minY, bottomSafe - this.windowHeight);
        this.windowX = MathHelper.clamp(this.windowX, minX, maxX);
        this.windowY = MathHelper.clamp(this.windowY, minY, maxY);
    }

    /**
     * 当处于阈值范围内且存在实际投影重叠区间（而非无限延伸辅助线）时，
     * 将当前面板吸附到附近已打开面板的相对边缘。
     *
     * <p>这仅是拖拽过程中的临时对齐——不会建立永久绑定关系。
     * 每次拖拽操作彼此独立；拖拽结束后面板之间不会相互跟随，符合真实桌面窗口的吸附行为。
     *
     * <p>吸附规则：
     * <ul>
     *   <li>水平吸附（左↔右、右↔左）要求垂直方向存在重叠</li>
     *   <li>垂直吸附（上↔下、下↔上）要求水平方向存在重叠</li>
     *   <li>当前面板左边缘吸附到另一面板右边缘</li>
     *   <li>当前面板右边缘吸附到另一面板左边缘</li>
     *   <li>当前面板上边缘吸附到另一面板下边缘</li>
     *   <li>当前面板下边缘吸附到另一面板上边缘</li>
     * </ul>
     */
    private void snapToNearbyPanel() {
        if (this.screen == null) return;
        RtsFloatingWindowLayer layer = this.screen.getFloatingWindowLayer();
        List<RtsWindowPanel> panels = layer.frontToBackWindows();

        int preSnapX = this.windowX;
        int preSnapY = this.windowY;

        for (RtsWindowPanel other : panels) {
            if (other == this || !other.isOpen()) continue;

            // 磁滞机制：一旦进入吸附状态，需超过更宽的阈值才能脱离。
            // 防止鼠标缓慢微移时频繁触发反复吸附。
            int threshold = SNAP_THRESHOLD;

            boolean verticalOverlap = overlapY(this, other) > 0;
            boolean horizontalOverlap = overlapX(this, other) > 0;

            int oL = other.windowX;
            int oR = other.windowX + other.windowWidth;
            int oT = other.windowY;
            int oB = other.windowY + other.windowHeight;

            // 水平方向：吸附相对边缘
            if (verticalOverlap) {
                int mL = this.windowX;
                int mR = this.windowX + this.windowWidth;
                if (Math.abs(mL - oR) < threshold) {
                    this.windowX = oR + 1;
                } else if (Math.abs(mR - oL) < threshold) {
                    this.windowX = oL - this.windowWidth - 1;
                }
            }

            // 垂直方向：吸附相对边缘
            if (horizontalOverlap) {
                int mT = this.windowY;
                int mB = this.windowY + this.windowHeight;
                if (Math.abs(mT - oB) < threshold) {
                    this.windowY = oB + 1;
                } else if (Math.abs(mB - oT) < threshold) {
                    this.windowY = oT - this.windowHeight - 1;
                }
            }
        }
        // 更新吸附状态：若本次发生了任意边缘吸附对齐，则启用磁滞标志，
        // 使下一帧在脱离吸附前采用更宽的判定阈值。
        this.snapEngaged = this.windowX != preSnapX || this.windowY != preSnapY;
    }

    /** 返回两个面板在 Y 轴上的重叠像素数；无重叠时返回 0。 */
    private static int overlapY(RtsWindowPanel a, RtsWindowPanel b) {
        int aTop = a.windowY;
        int aBot = a.windowY + a.windowHeight;
        int bTop = b.windowY;
        int bBot = b.windowY + b.windowHeight;
        return Math.max(0, Math.min(aBot, bBot) - Math.max(aTop, bTop));
    }

    /** 返回两个面板在 X 轴上的重叠像素数；无重叠时返回 0。 */
    private static int overlapX(RtsWindowPanel a, RtsWindowPanel b) {
        int aL = a.windowX;
        int aR = a.windowX + a.windowWidth;
        int bL = b.windowX;
        int bR = b.windowX + b.windowWidth;
        return Math.max(0, Math.min(aR, bR) - Math.max(aL, bL));
    }

    private int closeButtonX() {
        return this.windowX + this.windowWidth - CLOSE_BUTTON_SIZE - 3;
    }

    private int closeButtonY() {
        return this.windowY + 3;
    }
}
