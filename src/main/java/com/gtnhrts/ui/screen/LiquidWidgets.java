package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsPixelIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/**
 * 在 1:1 CSS 虚拟像素坐标系下渲染的高 DPI TRM-UI 交互组件库。
 *
 * <p>完整实现 Turing-Mirror TRM-UI 标志性的视觉语法与帧率无关的平滑动画：
 * <ul>
 *   <li>双层圆角体系（{@code --r = 14px}、{@code --rs = 8px}）的分层扁平表面
 *       （{@code --shell-bg}、{@code --workspace-bg}、{@code --group}、{@code --surface}）——在 Vulkan 与 OpenGL 下 100% 一致；</li>
 *   <li>带平滑滑动选中指示块的水平分段控制器 {@link #drawSegmentControl} 与标签栏 {@link #drawTabs}；</li>
 *   <li>带箭头旋转过渡、上下空间自动翻转及缩放+位移+淡入淡出动效的顶层传送门下拉框 {@link #drawDropdown}
 *       与自定义气泡菜单 {@link #openCustomPopover}；</li>
 *   <li>平滑滑动的拨动开关（{@link #drawSwitch}）以及兼顾深浅色高对比度可读性的语义配色。</li>
 * </ul></p>
 */
public final class LiquidWidgets {

    public static final class HitZone {
        public final int x, y, w, h;
        public final Runnable onLeftClick;
        public final Runnable onRightClick;
        public final Runnable onMiddleClick;
        private java.util.function.BiPredicate<Integer, Integer> shape;

        public HitZone(int x, int y, int w, int h, Runnable onLeftClick, Runnable onRightClick) {
            this(x, y, w, h, onLeftClick, onRightClick, null);
        }

        HitZone(int x, int y, int w, int h, Runnable onLeftClick, Runnable onRightClick, Runnable middle) {
            this.onMiddleClick = middle;
            this.x = x; this.y = y; this.w = w; this.h = h;
            this.onLeftClick = onLeftClick;
            this.onRightClick = onRightClick;
        }

        public boolean contains(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h
                    && (shape == null || shape.test(mx, my));
        }
    }

    public static final class SliderZone {
        public final String id;
        public final int x, y, w, h;
        public final double min, max;
        public final DoubleConsumer onChange;

        public SliderZone(String id, int x, int y, int w, int h, double min, double max, DoubleConsumer onChange) {
            this.id = id; this.x = x; this.y = y; this.w = w; this.h = h;
            this.min = min; this.max = max; this.onChange = onChange;
        }

        public boolean contains(int mx, int my) {
            return mx >= x - 8 && mx <= x + w + 8 && my >= y - 8 && my <= y + h + 8;
        }

        public void applyMouseX(int mx) {
            double frac = Math.max(0.0, Math.min(1.0, (double) (mx - x) / Math.max(1, w)));
            if (onChange != null) onChange.accept(min + (max - min) * frac);
        }
    }

    /** 每帧注册的独立滚轮可滚动矩形区域（彻底杜绝跨面板滚动串扰！）。 */
    public static final class ScrollZone {
        public final String id;
        public final int x, y, w, h;
        public final int maxScroll;

        public ScrollZone(String id, int x, int y, int w, int h, int maxScroll) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.maxScroll = Math.max(0, maxScroll);
        }

        public boolean contains(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    public static final class TextInput {
        public final String id;
        public String value;
        public String placeholder;
        public int maxLen;
        public boolean password;
        public boolean imeEnabled = true;

        public boolean isEffectiveImeEnabled() {
            return imeEnabled && !password;
        }
        public boolean allSelected;
        public int caretPos;
        public int lastX, lastY, lastW, lastH;
        public boolean visibleThisFrame;
        public boolean blockedByModal;
        public boolean clearButtonVisible;
        public Runnable onEnter;
        public Runnable onChange;

        private String lastSyncedValue;
        private String cachedMaskedValue = "";

        public TextInput(String id, String initial, String placeholder, int maxLen) {
            this.id = id;
            this.value = initial != null ? initial : "";
            this.placeholder = placeholder != null ? placeholder : "";
            this.maxLen = Math.max(8, maxLen);
            this.caretPos = this.value.length();
            this.lastSyncedValue = this.value;
        }

        public void syncCaret() {
            if (value == null) value = "";
            if (!value.equals(lastSyncedValue)) {
                caretPos = value.length();
                lastSyncedValue = value;
            } else if (caretPos < 0) {
                caretPos = 0;
            } else if (caretPos > value.length()) {
                caretPos = value.length();
            }
        }

        void commitEdit(TextEditPolicy.EditState st) {
            boolean changed = !st.value.equals(this.value);
            this.value = st.value;
            this.caretPos = st.caretPos;
            this.allSelected = st.allSelected;
            this.lastSyncedValue = this.value;
            if (changed && onChange != null) {
                onChange.run();
            }
        }

        String maskedText() {
            int len = value.length();
            if (cachedMaskedValue.length() != len) {
                StringBuilder sb = new StringBuilder(len);
                for (int i = 0; i < len; i++) sb.append('•');
                cachedMaskedValue = sb.toString();
            }
            return cachedMaskedValue;
        }

        public boolean contains(int mx, int my) {
            return visibleThisFrame && !blockedByModal
                    && mx >= lastX && mx < lastX + lastW && my >= lastY && my < lastY + lastH;
        }

        public boolean containsClearButton(int mx, int my) {
            return clearButtonVisible && contains(mx, my) && mx >= lastX + lastW - 24;
        }
    }

    /**
     * 纯 Java 无头安全的文本编辑与词边界跳转策略（零 {@code net.minecraft.*} / {@code org.lwjgl.*} 引用）。
     */
    public static final class TextEditPolicy {
        public static final int KEY_BACK = 14;
        public static final int KEY_HOME = 199;
        public static final int KEY_LEFT = 203;
        public static final int KEY_RIGHT = 205;
        public static final int KEY_END = 207;
        public static final int KEY_DELETE = 211;
        public static final int KEY_A = 30;
        public static final int KEY_X = 45;
        public static final int KEY_C = 46;
        public static final int KEY_V = 47;

        public static final class EditState {
            public final String value;
            public final int caretPos;
            public final boolean allSelected;

            public EditState(String value, int caretPos, boolean allSelected) {
                this.value = value != null ? value : "";
                this.caretPos = Math.max(0, Math.min(this.value.length(), caretPos));
                this.allSelected = allSelected && !this.value.isEmpty();
            }
        }

        private TextEditPolicy() {}

        private static boolean isWordChar(char c) {
            return Character.isLetterOrDigit(c) || c == '_';
        }

        public static int prevWordBoundary(String s, int pos) {
            if (s == null || s.isEmpty()) return 0;
            int i = Math.max(0, Math.min(s.length(), pos));
            while (i > 0 && Character.isWhitespace(s.charAt(i - 1))) i--;
            if (i > 0) {
                if (isWordChar(s.charAt(i - 1))) {
                    while (i > 0 && isWordChar(s.charAt(i - 1))) i--;
                } else {
                    while (i > 0 && !Character.isWhitespace(s.charAt(i - 1)) && !isWordChar(s.charAt(i - 1))) i--;
                }
            }
            return i;
        }

        public static int nextWordBoundary(String s, int pos) {
            if (s == null || s.isEmpty()) return 0;
            int len = s.length();
            int i = Math.max(0, Math.min(len, pos));
            if (i < len) {
                if (isWordChar(s.charAt(i))) {
                    while (i < len && isWordChar(s.charAt(i))) i++;
                } else if (!Character.isWhitespace(s.charAt(i))) {
                    while (i < len && !Character.isWhitespace(s.charAt(i)) && !isWordChar(s.charAt(i))) i++;
                }
            }
            while (i < len && Character.isWhitespace(s.charAt(i))) i++;
            return i;
        }

        public static EditState clear() {
            return new EditState("", 0, false);
        }

        public static EditState applyPaste(EditState cur, String rawClip, int maxLen) {
            if (rawClip == null || rawClip.isEmpty()) return cur;
            String clean = rawClip.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
            String base = cur.allSelected ? "" : cur.value;
            int caret = cur.allSelected ? 0 : Math.max(0, Math.min(base.length(), cur.caretPos));
            int avail = Math.max(0, maxLen - base.length());
            if (avail <= 0) return new EditState(base, caret, false);
            String ins = clean.length() > avail ? clean.substring(0, avail) : clean;
            String next = base.substring(0, caret) + ins + base.substring(caret);
            return new EditState(next, caret + ins.length(), false);
        }

        public static EditState applyKey(EditState cur, char ch, int keyCode, boolean ctrlDown, int maxLen) {
            String val = cur.value;
            int caret = Math.max(0, Math.min(val.length(), cur.caretPos));
            boolean allSel = cur.allSelected;

            if (keyCode == KEY_LEFT) {
                if (allSel) return new EditState(val, 0, false);
                int nextCaret = ctrlDown ? prevWordBoundary(val, caret) : Math.max(0, caret - 1);
                return new EditState(val, nextCaret, false);
            }
            if (keyCode == KEY_RIGHT) {
                if (allSel) return new EditState(val, val.length(), false);
                int nextCaret = ctrlDown ? nextWordBoundary(val, caret) : Math.min(val.length(), caret + 1);
                return new EditState(val, nextCaret, false);
            }
            if (keyCode == KEY_HOME) {
                return new EditState(val, 0, false);
            }
            if (keyCode == KEY_END) {
                return new EditState(val, val.length(), false);
            }
            // 退格删除（Backspace，或 Linux/Windows 下 Ctrl+Backspace 产生的 ASCII 127）
            if (keyCode == KEY_BACK || ch == 127) {
                if (allSel) return clear();
                if (caret <= 0) return new EditState(val, 0, false);
                int cutStart = (ctrlDown || ch == 127) ? prevWordBoundary(val, caret) : (caret - 1);
                String next = val.substring(0, cutStart) + val.substring(caret);
                return new EditState(next, cutStart, false);
            }
            // 向后删除（Delete）
            if (keyCode == KEY_DELETE) {
                if (allSel) return clear();
                if (caret >= val.length()) return new EditState(val, caret, false);
                int cutEnd = ctrlDown ? nextWordBoundary(val, caret) : (caret + 1);
                String next = val.substring(0, caret) + val.substring(cutEnd);
                return new EditState(next, caret, false);
            }
            // 全选（Ctrl+A 或控制字符 SOH ch==1）
            if ((ctrlDown && keyCode == KEY_A) || ch == 1) {
                return new EditState(val, val.length(), !val.isEmpty());
            }
            // 在光标位置 caretPos 处插入可打印字符
            if (ch >= 32) {
                String base = allSel ? "" : val;
                int insPos = allSel ? 0 : caret;
                if (base.length() >= maxLen) {
                    return new EditState(base, insPos, false);
                }
                String next = base.substring(0, insPos) + ch + base.substring(insPos);
                return new EditState(next, insPos + 1, false);
            }
            return cur;
        }
    }

    /** 纯 Java 无头安全的细滚动条滑块几何计算与拖拽/轨道点击换算工具。 */
    public static final class ScrollBarMath {
        private ScrollBarMath() {}

        public static double computeThumbHeight(int trackH, int visibleItems, int totalItems) {
            if (totalItems <= 0 || visibleItems <= 0) return trackH;
            double ratio = Math.min(1.0, (double) visibleItems / totalItems);
            return Math.max(18.0, trackH * ratio);
        }

        public static double computeThumbY(int trackY, int trackH, int scroll, int visibleItems, int totalItems) {
            double thumbH = computeThumbHeight(trackH, visibleItems, totalItems);
            int maxSc = Math.max(1, totalItems - Math.max(1, visibleItems));
            double frac = Math.max(0.0, Math.min(1.0, (double) scroll / maxSc));
            return trackY + (trackH - thumbH) * frac;
        }

        public static int scrollFromGrabY(int trackY, int trackH, double thumbH, double grabOffsetPx,
                                          int mouseY, int maxScroll) {
            if (maxScroll <= 0) return 0;
            double travel = Math.max(1.0, trackH - thumbH);
            double desiredTop = (mouseY - grabOffsetPx) - trackY;
            double frac = Math.max(0.0, Math.min(1.0, desiredTop / travel));
            return Math.max(0, Math.min(maxScroll, (int) Math.round(frac * maxScroll)));
        }
    }

    private static final class ScrollBarZone {
        final String regionId; // 当前顶层弹出窗使用固定标识 "__popup__"
        final int x, y, h;
        final double thumbY, thumbH;
        final int maxScroll;
        final boolean popupBar;

        ScrollBarZone(String regionId, int x, int y, int h, double thumbY, double thumbH, int maxScroll, boolean popupBar) {
            this.regionId = regionId;
            this.x = x;
            this.y = y;
            this.h = h;
            this.thumbY = thumbY;
            this.thumbH = thumbH;
            this.maxScroll = Math.max(0, maxScroll);
            this.popupBar = popupBar;
        }

        boolean contains(int mx, int my) {
            return mx >= x - 6 && mx <= x + 9 && my >= y - 2 && my <= y + h + 2;
        }

        boolean containsThumb(int my) {
            return my >= thumbY - 2.0 && my <= thumbY + thumbH + 2.0;
        }
    }

    /** 富交互 TRM-UI 气泡菜单 / 下拉菜单的自定义操作项（支持分隔线与语义色调）。 */
    public static final class MenuOption {
        public final String label;
        public final String subLabel;
        public final RtsIcons.Icon icon;
        public final boolean selected;
        public final boolean dividerBefore;
        public final boolean danger;
        public final Runnable onSelect;
        final RecipeMenuRow recipe;

        public MenuOption(String label, String subLabel, RtsIcons.Icon icon, boolean selected,
                          boolean dividerBefore, boolean danger, Runnable onSelect) {
            this(label, subLabel, icon, selected, dividerBefore, danger, onSelect, null);
        }

        static MenuOption recipe(RecipeMenuRow row, boolean selected, Runnable onSelect) {
            return recipe(row, selected, false, onSelect);
        }

        static MenuOption recipe(RecipeMenuRow row, boolean selected, boolean dividerBefore, Runnable onSelect) {
            return new MenuOption("", "", null, selected, dividerBefore, false, onSelect, row);
        }

        private MenuOption(String label, String subLabel, RtsIcons.Icon icon, boolean selected,
                           boolean dividerBefore, boolean danger, Runnable onSelect, RecipeMenuRow recipe) {
            this.recipe = recipe;
            this.label = label != null ? label : "";
            this.subLabel = subLabel != null ? subLabel : "";
            this.icon = icon;
            this.selected = selected;
            this.dividerBefore = dividerBefore;
            this.danger = danger;
            this.onSelect = onSelect;
        }

        int height(int width) {
            return recipe != null ? recipe.height(width) : subLabel.isEmpty() ? 30 : 42;
        }

        public static MenuOption item(String label, boolean selected, Runnable onSelect) {
            return new MenuOption(label, "", null, selected, false, false, onSelect);
        }

        public static MenuOption action(String label, RtsIcons.Icon icon, boolean dividerBefore, Runnable onSelect) {
            return new MenuOption(label, "", icon, false, dividerBefore, false, onSelect);
        }
    }

    /** 水平分段控制器 SegmentControl 与标签栏 Tabs 的滑动指示器几何状态。 */
    private static final class SliderAnimState {
        double curX;
        double curW;
        boolean initialized;
    }

    /** 处于展开或收起动画中的顶层 TRM-UI 下拉菜单 / 气泡窗状态。 */
    private static final class PopupState {
        String id;
        int anchorX, anchorY, anchorW, anchorH;
        int minWidth;
        boolean preferAbove;
        String title;
        String headerActionLabel;
        Runnable onHeaderAction;
        List<MenuOption> options = new ArrayList<>();
        List<MenuOption> recipeActions;
        String[] recipeModeLabels;
        RtsIcons.Icon[] recipeModeIcons;
        int[] recipeModeColors;
        int recipeModeSelected;
        java.util.function.IntConsumer onRecipeModeSelect;
        String[] recipeFilterLabels;
        RtsIcons.Icon[] recipeFilterIcons;
        int[] recipeFilterColors;
        int recipeFilterSelected;
        java.util.function.IntConsumer onRecipeFilterSelect;
        String recipeFooterHint;
        String hoverLabel;
        String hoverDetails;
        long hoverSince;
        final Map<ItemKey, ItemStack> icons = new HashMap<>();

        ItemStack icon(ItemKey key) {
            if (!icons.containsKey(key)) icons.put(key, ItemKeyAdapter.toStack(key));
            return icons.get(key);
        }

        boolean open;
        float progress; // 展开进度：0 表示完全收起，1 表示完全展开
        // 上一渲染帧计算出的弹出面板边界与内部滚动状态
        int popX, popY, popW, popH;
        int scrollPx;
        int maxScrollPx;
    }

    private static RenderItem itemRenderer;

    private final List<HitZone> hits = new ArrayList<>(128);
    private final List<HitZone> popupHits = new ArrayList<>(32);
    private final List<SliderZone> sliders = new ArrayList<>(16);
    private final List<ScrollZone> scrollZones = new ArrayList<>(16);
    private final List<ScrollBarZone> scrollBars = new ArrayList<>(16);
    private final Map<String, Integer> scrollOffsets = new HashMap<>();
    private final List<TextInput> inputs = new ArrayList<>(32);
    private final ImeFocusBridge imeBridge = new ImeFocusBridge();
    private String focusedInputId;
    private boolean focusChangedSinceLastFrame;
    private String draggingSliderId;
    private String draggingScrollBarId;
    private double draggingScrollGrabOffsetPx;
    private int lastKnownMouseX = -1000;
    private int lastKnownMouseY = -1000;

    // 延迟渲染的悬停提示文本状态（在最顶层叠加通道绘制，绝不被面板裁切遮挡）
    /** Optional contents are rendered in the same popup as the text, after list and canvas clipping. */
    interface TooltipPreview { void draw(int x, int y, int width, RtsTheme.Palette theme); }
    private TooltipPreview tooltipPreview;
    private String deferredTooltipText;
    private String deferredTooltipSub;
    private int deferredTooltipX;
    private int deferredTooltipY;

    // 模态层点击/滚轮/输入隔离水位线（防止点击设置模态窗时穿透触发底层页面控件！）
    private int modalHitStart = 0;
    private int modalSliderStart = 0;
    private int modalScrollStart = 0;
    private int modalScrollBarStart = 0;
    private HitZone searchOverlay;
    private int searchHitStart;
    // 顶层弹窗/下拉菜单的水平钳制边界（确保弹窗严格留在中央主外壳内，绝不遮挡两侧 NEI！）
    private int popupClampMinX = 8;
    private int popupClampMaxX = Integer.MAX_VALUE;

    // TRM-UI 帧率无关动画状态集合
    private long lastFrameNs = 0L;
    private float frameDt = 0.016f;
    private final Map<String, SliderAnimState> sliderAnims = new HashMap<>();
    private final Map<String, Float> switchAnims = new HashMap<>();
    private final Map<String, Float> chevronAnims = new HashMap<>();
    private PopupState activePopup;

    public void beginFrame() {
        long now = System.nanoTime();
        if (lastFrameNs == 0L) {
            frameDt = 0.016f;
        } else {
            float raw = (now - lastFrameNs) / 1_000_000_000.0f;
            frameDt = Math.max(0.001f, Math.min(0.05f, raw));
        }
        lastFrameNs = now;

        hits.clear();
        searchOverlay = null;
        popupHits.clear();
        sliders.clear();
        scrollZones.clear();
        scrollBars.clear();
        modalHitStart = 0;
        modalSliderStart = 0;
        modalScrollStart = 0;
        modalScrollBarStart = 0;
        popupClampMinX = 8;
        popupClampMaxX = Integer.MAX_VALUE;
        deferredTooltipText = null;
        deferredTooltipSub = null;
        tooltipPreview = null;
        if (focusedInputId != null && !focusChangedSinceLastFrame) {
            TextInput focused = findInput(focusedInputId);
            if (focused == null || !focused.visibleThisFrame || focused.blockedByModal) {
                focusedInputId = null;
                imeBridge.setActive(false);
            }
        }
        focusChangedSinceLastFrame = false;
        for (TextInput ti : inputs) {
            ti.visibleThisFrame = false;
            ti.blockedByModal = false;
            ti.clearButtonVisible = false;
        }

        // 平滑推进当前弹窗的展开/收起动画（展开约 180ms，收起约 220ms）
        if (activePopup != null) {
            if (activePopup.open) {
                activePopup.progress = Math.min(1.0f, activePopup.progress + frameDt / 0.175f);
            } else {
                activePopup.progress = Math.max(0.0f, activePopup.progress - frameDt / 0.21f);
                if (activePopup.progress <= 0.004f) {
                    activePopup = null;
                }
            }
        }
    }

    /** 限制顶层弹窗/下拉框的水平活动范围（例如限制在中央主外壳内，避免遮挡 NEI 侧边栏）。 */
    public void setPopupHorizontalBounds(int minX, int maxX) {
        this.popupClampMinX = Math.max(8, minX);
        this.popupClampMaxX = Math.max(this.popupClampMinX + 180, maxX);
    }

    /**
     * 标记当前帧交互式模态遮罩层的起点：自动屏蔽此前已注册的所有底层点击热区、滑块、
     * 滚动区域与文本输入框，确保鼠标点击绝不会穿透模态窗。
     */
    public void beginModalLayer() {
        searchOverlay = null;
        modalHitStart = hits.size();
        modalSliderStart = sliders.size();
        modalScrollStart = scrollZones.size();
        modalScrollBarStart = scrollBars.size();
        deferredTooltipText = null;
        deferredTooltipSub = null;
        tooltipPreview = null;
        for (TextInput ti : inputs) {
            ti.blockedByModal = true;
        }
        syncImeFocus();
    }

    /** 结果面板只拦截自身范围内的输入。搜索框仍可继续编辑，随后登记的结果行优先响应。 */
    public void beginSearchOverlay(int x, int y, int w, int h, int mx, int my) {
        searchOverlay = new HitZone(x, y, w, h, null, null);
        searchHitStart = hits.size();
        if (isOverSearchOverlay(mx, my)) {
            deferredTooltipText = null;
            deferredTooltipSub = null;
        }
    }

    public boolean isOverSearchOverlay(int mx, int my) {
        return searchOverlay != null && searchOverlay.contains(mx, my);
    }

    /** 排入一条顶层悬停提示，留待当前帧末尾统一绘制。 */
    public void deferTooltip(String text, int mx, int my) {
        deferTooltip(text, "", mx, my);
    }

    public void deferTooltip(String title, String sub, int mx, int my) {
        if (title == null || title.isEmpty() || isPopupOpen()) return;
        setTooltip(title, sub, mx, my);
    }

    void recipeTooltip(String title, String sub, int mx, int my, TooltipPreview preview) {
        if (isPopupOpen()) return;
        setTooltip(title, sub, mx, my);
        tooltipPreview = preview;
    }

    private void setTooltip(String title, String sub, int mx, int my) {
        tooltipPreview = null;
        this.deferredTooltipText = title;
        this.deferredTooltipSub = sub != null ? sub : "";
        this.deferredTooltipX = mx;
        this.deferredTooltipY = my;
    }

    public String getDeferredTooltipText() {
        return deferredTooltipText;
    }

    /** 在视口边界 {@code (vw, vh)} 内干净地绘制延迟排入的悬停提示框。 */
    public void renderDeferredTooltip(int vw, int vh) {
        if (isPopupOpen() && activePopup.recipeActions != null) {
            // 扫过多行时不让说明框追着鼠标遮住下一条配方。
            if (deferredTooltipText == null || !deferredTooltipText.equals(activePopup.hoverLabel)
                    || !deferredTooltipSub.equals(activePopup.hoverDetails)) {
                activePopup.hoverLabel = deferredTooltipText;
                activePopup.hoverDetails = deferredTooltipSub;
                activePopup.hoverSince = System.nanoTime();
                return;
            }
            if (System.nanoTime() - activePopup.hoverSince < 250_000_000L) return;
        }
        if (deferredTooltipText == null || deferredTooltipText.isEmpty()) return;
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fMain = RtsTrueTypeFont.bold(11.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);
        // Keep coordinates, exact fluid amounts and shortcuts visible even with long localized names.
        float maxTextW = Math.max(80.0f, Math.min(280.0f, vw - 36.0f));
        var titles = fMain.wrap(deferredTooltipText, maxTextW, 3);
        var details = fSub.wrap(deferredTooltipSub, maxTextW, 8);
        double contentW = 0;
        for (String title : titles) contentW = Math.max(contentW, fMain.width(title));
        for (String line : details) contentW = Math.max(contentW, fSub.width(line));
        int tw = (int) Math.ceil(contentW) + 18;
        int th = 24 + 15 * (titles.size() - 1) + 14 * details.size();
        boolean preview = tooltipPreview != null && vw >= 265 && th + 60 < vh - 16;
        if (preview) {
            tw = Math.max(tw, 246);
            th += 57;
        }

        int tx = deferredTooltipX + 10;
        int ty = deferredTooltipY + 14;
        if (tx + tw > vw - 8) tx = Math.max(8, deferredTooltipX - tw - 6);
        if (ty + th > vh - 8) ty = Math.max(8, deferredTooltipY - th - 6);

        CommanderSkin.tooltipBox(pal, tx, ty, tw, th);
        int y = ty + 5;
        for (String title : titles) {
            fMain.draw(title, tx + 9, y, pal.ink);
            y += 15;
        }
        for (String line : details) {
            fSub.draw(line, tx + 9, y, pal.muted);
            y += 14;
        }
        if (preview) tooltipPreview.draw(tx + 9, ty + th - 58, tw - 18, pal);
    }

    public float dt() {
        return frameDt;
    }

    /** 贴合 TRM-UI {@code --ease-nav} 手感的临界阻尼指数逼近插值（零过冲回弹）。 */
    public double approach(double cur, double target, double speed) {
        double alpha = 1.0 - Math.exp(-speed * frameDt);
        double next = cur + (target - cur) * alpha;
        return Math.abs(target - next) < 0.05 ? target : next;
    }

    public float approachF(float cur, float target, float speed) {
        float alpha = (float) (1.0 - Math.exp(-speed * frameDt));
        float next = cur + (target - cur) * alpha;
        return Math.abs(target - next) < 0.002f ? target : next;
    }

    public static float easeOutCubic(float t) {
        float c = Math.max(0f, Math.min(1f, t));
        float inv = 1f - c;
        return 1f - inv * inv * inv;
    }

    public TextInput registerInput(String id, String initial, String placeholder, int maxLen) {
        for (TextInput existing : inputs) {
            if (existing.id.equals(id)) {
                existing.placeholder = placeholder != null ? placeholder : "";
                existing.maxLen = Math.max(8, maxLen);
                return existing;
            }
        }
        TextInput ti = new TextInput(id, initial, placeholder, maxLen);
        inputs.add(ti);
        return ti;
    }

    private TextInput findInput(String id) {
        if (id == null) return null;
        for (TextInput ti : inputs) {
            if (ti.id.equals(id)) return ti;
        }
        return null;
    }

    private void syncImeFocus() {
        TextInput ti = findInput(focusedInputId);
        boolean shouldEnable = ti != null && ti.isEffectiveImeEnabled() && !ti.blockedByModal;
        imeBridge.setActive(shouldEnable);
    }

    public String getFocusedInputId() { return focusedInputId; }
    public void setFocusedInputId(String id) {
        this.focusedInputId = id;
        this.focusChangedSinceLastFrame = (id != null);
        syncImeFocus();
    }
    public boolean hasFocusedInput() { return focusedInputId != null; }

    /** 干净释放当前激活的文本输入焦点及操作系统/SDL3 输入法会话（供 {@code onGuiClosed()} 调用）。 */
    public void releaseImeFocus() {
        this.focusedInputId = null;
        this.focusChangedSinceLastFrame = false;
        this.imeBridge.release();
    }

    public boolean isPopupOpen() {
        return activePopup != null && activePopup.open;
    }

    public boolean isPopupOpen(String id) {
        return activePopup != null && activePopup.open && id != null && id.equals(activePopup.id);
    }

    /** 在右键位置打开菜单。条目由界面线程逐步填入。 */
    public void openContextMenu(String id, int x, int y, String title, List<MenuOption> options) {
        PopupState popup = new PopupState();
        popup.id = id;
        popup.anchorX = x;
        popup.anchorY = y;
        popup.minWidth = 340;
        popup.title = title;
        popup.options = options;
        popup.open = true;
        popup.progress = 0.02f;
        activePopup = popup;
    }

    void openRecipeMenu(String id, int x, int y, String title, List<MenuOption> actions, List<MenuOption> rows) {
        openContextMenu(id, x, y, title, rows);
        activePopup.recipeActions = actions;
    }

    /** 为当前打开的配方弹窗附加顶部选择模式条（仅本单 / 样板）与底部快捷键提示。 */
    void setRecipeMenuModeBar(String[] labels, RtsIcons.Icon[] icons, int[] colors, int selected,
                              java.util.function.IntConsumer onSelect, String footerHint) {
        if (activePopup == null) return;
        activePopup.recipeModeLabels = labels;
        activePopup.recipeModeIcons = icons;
        activePopup.recipeModeColors = colors;
        activePopup.recipeModeSelected = selected;
        activePopup.onRecipeModeSelect = onSelect;
        activePopup.recipeFooterHint = footerHint;
    }

    /** 为当前打开的配方弹窗附加可见的范围筛选条（全部配方 / 当前可合成）。 */
    void setRecipeMenuFilterBar(String[] labels, RtsIcons.Icon[] icons, int[] colors, int selected,
                                java.util.function.IntConsumer onSelect) {
        if (activePopup == null) return;
        activePopup.recipeFilterLabels = labels;
        activePopup.recipeFilterIcons = icons;
        activePopup.recipeFilterColors = colors;
        activePopup.recipeFilterSelected = selected;
        activePopup.onRecipeFilterSelect = onSelect;
    }

    void setRecipeMenuModeSelected(int selected) {
        if (activePopup != null) activePopup.recipeModeSelected = selected;
    }

    public void closePopup() {
        if (activePopup != null) {
            activePopup.open = false;
        }
    }

    public boolean handleEscape() {
        if (isPopupOpen()) {
            closePopup();
            return true;
        }
        return false;
    }

    void addShapedHit(int x, int y, int w, int h, Runnable left, Runnable right,
                      java.util.function.BiPredicate<Integer, Integer> shape) {
        HitZone zone = new HitZone(x, y, w, h, left, right);
        zone.shape = shape;
        hits.add(zone);
    }

    public void addHit(int x, int y, int w, int h, Runnable left, Runnable right, Runnable middle) {
        hits.add(new HitZone(x, y, w, h, left, right, middle));
    }

    public void addHit(int x, int y, int w, int h, Runnable onLeft) {
        hits.add(new HitZone(x, y, w, h, onLeft, null));
    }

    public void addHit(int x, int y, int w, int h, Runnable onLeft, Runnable onRight) {
        hits.add(new HitZone(x, y, w, h, onLeft, onRight));
    }

    /** 为当前帧注册一个区域感知的可滚动视口，并返回钳制后的合法滚动偏移量。 */
    public int registerScrollRegion(String id, int x, int y, int w, int h, int totalItems, int visibleItems) {
        int maxSc = Math.max(0, totalItems - Math.max(1, visibleItems));
        int cur = scrollOffsets.getOrDefault(id, 0);
        if (cur > maxSc) {
            cur = maxSc;
            scrollOffsets.put(id, cur);
        } else if (cur < 0) {
            cur = 0;
            scrollOffsets.put(id, 0);
        }
        scrollZones.add(new ScrollZone(id, x, y, w, h, maxSc));
        return cur;
    }

    public static final int WHEEL_ROWS_PER_NOTCH = 4;
    public static final int WHEEL_ROWS_SHIFT_PER_NOTCH = 10;

    public static int computeWheelNotches(int wheelDelta) {
        if (wheelDelta == 0) return 0;
        int abs = Math.abs(wheelDelta);
        if (abs >= 120) return abs / 120;
        if (abs <= 15) return abs;
        return 1;
    }

    public static int computeWheelRowDelta(int wheelDelta, boolean shiftDown) {
        if (wheelDelta == 0) return 0;
        int notches = computeWheelNotches(wheelDelta);
        int step = notches * (shiftDown ? WHEEL_ROWS_SHIFT_PER_NOTCH : WHEEL_ROWS_PER_NOTCH);
        return wheelDelta > 0 ? -step : step;
    }

    public void setScrollOffset(String id, int offset) {
        scrollOffsets.put(id, Math.max(0, offset));
    }

    public int getScrollOffset(String id) {
        return scrollOffsets.getOrDefault(id, 0);
    }

    /** 将鼠标滚轮增量优先路由至顶层活动弹窗，其次路由至包含坐标 {@code (mx, my)} 的已注册滚动区域。 */
    public boolean handleMouseWheel(int mx, int my, int wheelDelta) {
        boolean shiftDown = false;
        try {
            shiftDown = GuiScreen.isShiftKeyDown();
        } catch (Throwable ignored) {}
        return handleMouseWheel(mx, my, wheelDelta, shiftDown);
    }

    public boolean handleMouseWheel(int mx, int my, int wheelDelta, boolean shiftDown) {
        if (wheelDelta == 0) return false;
        if (activePopup != null && activePopup.open
                && mx >= activePopup.popX && mx < activePopup.popX + activePopup.popW
                && my >= activePopup.popY && my < activePopup.popY + activePopup.popH) {
            if (activePopup.maxScrollPx > 0) {
                int notches = computeWheelNotches(wheelDelta);
                int deltaPx = (wheelDelta > 0 ? -1 : 1) * notches * (shiftDown ? 120 : 64);
                activePopup.scrollPx = Math.max(0, Math.min(activePopup.maxScrollPx, activePopup.scrollPx + deltaPx));
            }
            return true;
        }
        if (isOverSearchOverlay(mx, my)) return true;
        int step = computeWheelRowDelta(wheelDelta, shiftDown);
        for (int i = scrollZones.size() - 1; i >= modalScrollStart; i--) {
            ScrollZone sz = scrollZones.get(i);
            if (sz.contains(mx, my)) {
                int cur = scrollOffsets.getOrDefault(sz.id, 0);
                int next = Math.max(0, Math.min(sz.maxScroll, cur + step));
                scrollOffsets.put(sz.id, next);
                return true;
            }
        }
        return false;
    }

    /**
     * 当 {@code totalItems > visibleItems} 时绘制清晰的 TRM-UI 圆角滚动条轨道与可交互滑块，
     * 并自动将鼠标拖拽与轨道点击绑定至对应已注册的 {@link ScrollZone}。
     */
    public void drawThinScrollBar(int x, int y, int h, int scroll, int visibleItems, int totalItems) {
        if (totalItems <= visibleItems || h < 18 || visibleItems <= 0) return;
        String matchedId = null;
        int maxSc = Math.max(1, totalItems - visibleItems);
        for (int i = scrollZones.size() - 1; i >= modalScrollStart; i--) {
            ScrollZone sz = scrollZones.get(i);
            if (sz.maxScroll == maxSc && Math.abs(sz.y - y) <= 12 && Math.abs(sz.h - h) <= 16) {
                matchedId = sz.id;
                break;
            }
        }
        drawThinScrollBarInternal(matchedId, false, x, y, h, scroll, visibleItems, totalItems);
    }

    private void drawPopupThinScrollBar(int x, int y, int h, int scroll, int visibleItems, int totalItems) {
        if (totalItems <= visibleItems || h < 18 || visibleItems <= 0) return;
        drawThinScrollBarInternal("__popup__", true, x, y, h, scroll, visibleItems, totalItems);
    }

    private void drawThinScrollBarInternal(String regionId, boolean popupBar,
                                           int x, int y, int h, int scroll, int visibleItems, int totalItems) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        double thumbH = ScrollBarMath.computeThumbHeight(h, visibleItems, totalItems);
        double thumbY = ScrollBarMath.computeThumbY(y, h, scroll, visibleItems, totalItems);
        int maxSc = Math.max(1, totalItems - visibleItems);
        boolean draggingThis = regionId != null && regionId.equals(draggingScrollBarId);
        boolean hovered = regionId != null
                && lastKnownMouseX >= x - 6 && lastKnownMouseX <= x + 9
                && lastKnownMouseY >= y - 2 && lastKnownMouseY <= y + h + 2;
        double barW = (draggingThis || hovered) ? 6.0 : 4.0;
        double drawX = (draggingThis || hovered) ? (x - 1.0) : x;
        if (!pal.isChamfer()) {
            LiquidGlassRenderer.drawRoundedRect(drawX, y, barW, h, barW * 0.5, pal.trmHairline());
            int thumbCol = draggingThis ? pal.accent
                    : (hovered ? RtsTheme.withAlpha(pal.ink, 0.78f) : RtsTheme.withAlpha(pal.muted, 0.72f));
            LiquidGlassRenderer.drawRoundedRect(drawX, thumbY, barW, thumbH, barW * 0.5, thumbCol);
        } else {
            // 轨道不画；滑块宽 4，悬停宽 6，对角切 2
            int thumbCol = draggingThis ? pal.accent
                    : (hovered ? RtsTheme.withAlpha(pal.ink, 0.80f) : RtsTheme.withAlpha(pal.muted, 0.72f));
            LiquidGlassRenderer.chamferFill(drawX, thumbY, barW, thumbH, CommanderSkin.SLOT_CUT,
                    LiquidGlassRenderer.CORNERS_DIAG, thumbCol);
        }
        if (regionId != null) {
            scrollBars.add(new ScrollBarZone(regionId, x, y, h, thumbY, thumbH, maxSc, popupBar));
        }
    }

    /** 面向无头单元测试的滚动条轨道与滑块热区注册辅助方法（零 OpenGL 调用）。 */
    public void registerScrollBarHeadless(String regionId, int x, int y, int h, int scroll, int visibleItems, int totalItems) {
        if (regionId == null || totalItems <= visibleItems || h < 18 || visibleItems <= 0) return;
        double thumbH = ScrollBarMath.computeThumbHeight(h, visibleItems, totalItems);
        double thumbY = ScrollBarMath.computeThumbY(y, h, scroll, visibleItems, totalItems);
        int maxSc = Math.max(1, totalItems - visibleItems);
        scrollBars.add(new ScrollBarZone(regionId, x, y, h, thumbY, thumbH, maxSc, false));
    }

    /** Walk, cleanup and deposit take over player control and call stopAll in TaskManager. */
    void runStandalone(int x, int y, String action, Runnable start) {
        if (!com.gtnhrts.production.execution.TaskManager.get().terminalBusy()) {
            start.run();
            return;
        }
        openContextMenu("replace_task", x, y, com.gtnhrts.client.RtsI18n.zhEn("将停止当前任务", "This will stop the current job"), List.of(
                LiquidWidgets.MenuOption.item(com.gtnhrts.client.RtsI18n.zhEn("取消", "Cancel"), false, this::closePopup),
                new LiquidWidgets.MenuOption(com.gtnhrts.client.RtsI18n.zhEn("停止并", "Stop and ") + action, "", RtsIcons.Icon.STOP,
                        false, false, true, start)));
    }

    public boolean handleMouseClicked(int mx, int my, int button) {
        lastKnownMouseX = mx;
        lastKnownMouseY = my;
        // 1. 当前展开的顶层悬浮 TRM-UI 下拉框/气泡窗始终享有最高点击优先级！
        if (activePopup != null && activePopup.open) {
            boolean inPop = mx >= activePopup.popX && mx < activePopup.popX + activePopup.popW
                    && my >= activePopup.popY && my < activePopup.popY + activePopup.popH;
            if (inPop) {
                if (button == 0) {
                    for (int i = scrollBars.size() - 1; i >= 0; i--) {
                        ScrollBarZone sb = scrollBars.get(i);
                        if (sb.popupBar && sb.contains(mx, my)) {
                            draggingScrollBarId = sb.regionId;
                            draggingScrollGrabOffsetPx = sb.containsThumb(my) ? (my - sb.thumbY) : (sb.thumbH * 0.5);
                            activePopup.scrollPx = ScrollBarMath.scrollFromGrabY(
                                    sb.y, sb.h, sb.thumbH, draggingScrollGrabOffsetPx, my, sb.maxScroll);
                            return true;
                        }
                    }
                }
                for (int i = popupHits.size() - 1; i >= 0; i--) {
                    HitZone hz = popupHits.get(i);
                    if (hz.contains(mx, my)) {
                        if (button == 0 && hz.onLeftClick != null) {
                            hz.onLeftClick.run();
                            return true;
                        }
                    }
                }
                return true;
            }
            // 点击触发按钮自身时平滑收起菜单，避免当帧关闭后又立即重新展开
            boolean onTrigger = mx >= activePopup.anchorX && mx < activePopup.anchorX + activePopup.anchorW
                    && my >= activePopup.anchorY && my < activePopup.anchorY + activePopup.anchorH;
            boolean consumeOutside = activePopup.recipeActions != null
                    || (activePopup.anchorW == 0 && activePopup.anchorH == 0);
            activePopup.open = false;
            if (consumeOutside || (onTrigger && button == 0)) {
                return true;
            }
            // 点击下拉框外部时收起菜单并向下透传事件，让用户能直接一步操作页面控件
        }

        if (isOverSearchOverlay(mx, my)) {
            // 间隙、空结果和右键也在这一层消耗，避免误改下方的输入框或滑块。
            dispatchHit(mx, my, button, searchHitStart);
            return true;
        }
        for (TextInput ti : inputs) {
            if (ti.contains(mx, my)) {
                ti.syncCaret();
                setFocusedInputId(ti.id);
                if (button == 1 || (button == 0 && ti.containsClearButton(mx, my))) {
                    ti.commitEdit(TextEditPolicy.clear());
                    return true;
                }
                ti.allSelected = false;
                ti.caretPos = ti.value.length();
                return true;
            }
        }
        for (TextInput ti : inputs) ti.allSelected = false;
        setFocusedInputId(null);

        if (button == 0) {
            for (int i = scrollBars.size() - 1; i >= modalScrollBarStart; i--) {
                ScrollBarZone sb = scrollBars.get(i);
                if (!sb.popupBar && sb.contains(mx, my)) {
                    draggingScrollBarId = sb.regionId;
                    draggingScrollGrabOffsetPx = sb.containsThumb(my) ? (my - sb.thumbY) : (sb.thumbH * 0.5);
                    int next = ScrollBarMath.scrollFromGrabY(
                            sb.y, sb.h, sb.thumbH, draggingScrollGrabOffsetPx, my, sb.maxScroll);
                    scrollOffsets.put(sb.regionId, next);
                    return true;
                }
            }
            for (int i = sliders.size() - 1; i >= modalSliderStart; i--) {
                SliderZone s = sliders.get(i);
                if (s.contains(mx, my)) {
                    draggingSliderId = s.id;
                    s.applyMouseX(mx);
                    return true;
                }
            }
        }
        return dispatchHit(mx, my, button, modalHitStart);
    }

    private boolean dispatchHit(int mx, int my, int button, int firstHit) {
        for (int i = hits.size() - 1; i >= firstHit; i--) {
            HitZone hz = hits.get(i);
            if (hz.contains(mx, my)) {
                if (button == 2 && hz.onMiddleClick != null) { hz.onMiddleClick.run(); return true; }
                if (button == 1 && hz.onRightClick != null) { hz.onRightClick.run(); return true; }
                if (button == 0 && hz.onLeftClick != null) { hz.onLeftClick.run(); return true; }
            }
        }
        return false;
    }

    public void handleMouseDragged(int mx) {
        handleMouseDragged(mx, lastKnownMouseY);
    }

    public void handleMouseDragged(int mx, int my) {
        lastKnownMouseX = mx;
        lastKnownMouseY = my;
        if (draggingScrollBarId != null) {
            for (int i = scrollBars.size() - 1; i >= 0; i--) {
                ScrollBarZone sb = scrollBars.get(i);
                if (sb.regionId.equals(draggingScrollBarId)) {
                    int next = ScrollBarMath.scrollFromGrabY(
                            sb.y, sb.h, sb.thumbH, draggingScrollGrabOffsetPx, my, sb.maxScroll);
                    if (sb.popupBar) {
                        if (activePopup != null) activePopup.scrollPx = next;
                    } else {
                        scrollOffsets.put(sb.regionId, next);
                    }
                    return;
                }
            }
        }
        if (draggingSliderId != null) {
            for (int i = sliders.size() - 1; i >= modalSliderStart; i--) {
                SliderZone s = sliders.get(i);
                if (s.id.equals(draggingSliderId)) { s.applyMouseX(mx); return; }
            }
        }
    }

    public void handleMouseReleased() {
        draggingSliderId = null;
        draggingScrollBarId = null;
    }

    public boolean handleKeyTyped(char ch, int keyCode) {
        boolean ctrlDown = false;
        try { ctrlDown = GuiScreen.isCtrlKeyDown(); } catch (Throwable ignored) {}
        return handleKeyTyped(ch, keyCode, ctrlDown);
    }

    public boolean handleKeyTyped(char ch, int keyCode, boolean ctrlDown) {
        return handleKeyTyped(ch, keyCode, ctrlDown, ImeFocusBridge.isLwjgl3ifyTextInputActive());
    }

    public boolean handleKeyTyped(char ch, int keyCode, boolean ctrlDown, boolean sdlTextInputActive) {
        if (focusedInputId == null) return false;
        TextInput target = null;
        for (TextInput ti : inputs) {
            if (ti.id.equals(focusedInputId) && ti.visibleThisFrame && !ti.blockedByModal) { target = ti; break; }
        }
        if (target == null) { setFocusedInputId(null); return false; }
        target.syncCaret();
        if (keyCode == Keyboard.KEY_ESCAPE) {
            target.allSelected = false;
            setFocusedInputId(null);
            return true;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            target.allSelected = false;
            if (target.onEnter != null) target.onEnter.run();
            return true;
        }
        // Ctrl+C（复制：按住 Ctrl 触发 KEY_C，或收到控制字符 ASCII ETX ch==3）
        if ((ctrlDown && keyCode == TextEditPolicy.KEY_C) || ch == 3) {
            if (!target.password && !target.value.isEmpty()) {
                try { GuiScreen.setClipboardString(target.value); } catch (Throwable ignored) {}
            }
            return true;
        }
        // Ctrl+X（剪切：按住 Ctrl 触发 KEY_X，或收到控制字符 ASCII CAN ch==24）
        if ((ctrlDown && keyCode == TextEditPolicy.KEY_X) || ch == 24) {
            if (!target.password && !target.value.isEmpty()) {
                try { GuiScreen.setClipboardString(target.value); } catch (Throwable ignored) {}
            }
            target.commitEdit(TextEditPolicy.clear());
            return true;
        }
        // Ctrl+V（粘贴：按住 Ctrl 触发 KEY_V，或收到与原版 GuiTextField + lwjgl3ify 一致的 ASCII SYN ch==22！）
        if ((ctrlDown && keyCode == TextEditPolicy.KEY_V) || ch == 22) {
            String clip = null;
            try { clip = GuiScreen.getClipboardString(); } catch (Throwable ignored) {}
            if (clip != null && !clip.isEmpty()) {
                TextEditPolicy.EditState cur = new TextEditPolicy.EditState(target.value, target.caretPos, target.allSelected);
                target.commitEdit(TextEditPolicy.applyPaste(cur, clip, target.maxLen));
            }
            return true;
        }
        if (ImeFocusBridge.shouldSkipDuplicatePhysicalChar(ch, keyCode, ctrlDown, sdlTextInputActive)) {
            return true;
        }
        TextEditPolicy.EditState cur = new TextEditPolicy.EditState(target.value, target.caretPos, target.allSelected);
        target.commitEdit(TextEditPolicy.applyKey(cur, ch, keyCode, ctrlDown, target.maxLen));
        if (sdlTextInputActive) {
            ImeFocusBridge.clearLwjgl3ifyTextBuffer();
        }
        return true;
    }

    // =========================================================================
    //  标志性 TRM-UI 交互控件（水平滑动指示与动画下拉菜单）
    // =========================================================================

    /**
     * 带平滑滑动凸起胶囊滑块的 TRM-UI 水平分段控制器 {@code SegmentControl}。
     */
    public void drawSegmentControl(String id, int x, int y, int w, int h,
                                   String[] labels, RtsIcons.Icon[] icons, int selectedIdx,
                                   int mx, int my, final IntConsumer onSelect) {
        if (labels == null || labels.length == 0) return;
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = CommanderSkin.palette();
        int n = labels.length;
        int safeIdx = Math.max(0, Math.min(n - 1, selectedIdx));

        // 内凹底槽（切角模式：整体一个对角切 3 凹槽；圆角模式回退旧逻辑）
        if (pal.isChamfer()) {
            LiquidGlassRenderer.chamferFill(x, y, w, h, CommanderSkin.BUTTON_CUT, LiquidGlassRenderer.CORNERS_DIAG, pal.well());
            LiquidGlassRenderer.chamferFrame(x, y, w, h, CommanderSkin.BUTTON_CUT, LiquidGlassRenderer.CORNERS_DIAG,
                    pal.frameOuter(), pal.bevelLight(), pal.bevelDark(), false);
        } else {
            double trackRad = 10.0;
            int trackBg = theme.trueGlass
                    ? RtsTheme.withAlpha(pal.bg, 0.34f)
                    : pal.trmSegTrack();
            LiquidGlassRenderer.drawSdfPanel(x, y, w, h, trackRad, trackBg, trackBg,
                    pal.trmHairline(), 1.0f, 0f, 0f, 0f, 0f, -1f);
        }

        int pad = 3;
        double innerW = Math.max(1.0, w - pad * 2.0);
        double segW = innerW / n;
        double targetX = x + pad + safeIdx * segW;
        double targetW = segW;

        SliderAnimState anim = sliderAnims.get(id);
        if (anim == null) {
            anim = new SliderAnimState();
            sliderAnims.put(id, anim);
        }
        if (!anim.initialized || !CommanderSkin.animationsEnabled()) {
            anim.curX = targetX;
            anim.curW = targetW;
            anim.initialized = true;
        } else {
            anim.curX = approach(anim.curX, targetX, 18.0);
            anim.curW = approach(anim.curW, targetW, 18.0);
        }

        // 鼠标悬停在未选中分段上时的轻柔预览底色
        double thumbH = Math.max(12.0, h - pad * 2.0);
        double thumbY = y + pad;
        for (int i = 0; i < n; i++) {
            double sx = x + pad + i * segW;
            boolean hov = mx >= sx && mx < sx + segW && my >= y && my < y + h;
            if (hov && i != safeIdx) {
                if (pal.isChamfer()) {
                    LiquidGlassRenderer.chamferFill(sx + 1.0, thumbY, segW - 2.0, thumbH,
                            CommanderSkin.SLOT_CUT, LiquidGlassRenderer.CORNERS_DIAG, pal.trmInkHover());
                } else {
                    LiquidGlassRenderer.drawRoundedRect(sx + 1.0, thumbY, segW - 2.0, thumbH, 7.0, pal.trmInkHover());
                }
            }
        }

        // 选中段：凸起小铭牌（对角切 2，plateRaised 底，取景角臂长 3）
        if (pal.isChamfer()) {
            LiquidGlassRenderer.chamferFill(anim.curX, thumbY, anim.curW, thumbH,
                    CommanderSkin.SLOT_CUT, LiquidGlassRenderer.CORNERS_DIAG, pal.plateRaised());
            LiquidGlassRenderer.chamferFrame(anim.curX, thumbY, anim.curW, thumbH,
                    CommanderSkin.SLOT_CUT, LiquidGlassRenderer.CORNERS_DIAG,
                    pal.frameOuter(), pal.bevelLight(), pal.bevelDark(), true);
            CommanderSkin.brackets(pal, anim.curX, thumbY, anim.curW, thumbH,
                    CommanderSkin.SLOT_CUT, LiquidGlassRenderer.CORNERS_DIAG, 1.0, 3.0);
        } else {
            int thumbBg = theme.trueGlass
                    ? RtsTheme.withAlpha(pal.accent, 0.28f)
                    : pal.trmSegThumb();
            int thumbBorder = theme.trueGlass
                    ? RtsTheme.withAlpha(pal.accent, 0.52f)
                    : (pal.dark ? RtsTheme.withAlpha(0xFFFFFFFF, 0.12f) : RtsTheme.withAlpha(0xFF000000, 0.08f));
            LiquidGlassRenderer.drawSdfPanel(anim.curX, thumbY, anim.curW, thumbH, 7.5,
                    thumbBg, thumbBg, thumbBorder, 0.9f,
                    pal.dark ? 0.28f : 0.12f, 6.0f, 2.0f, 0f, -1f);
            if (!pal.dark && !theme.trueGlass) {
                LiquidGlassRenderer.drawRoundedRect(anim.curX + 6.0, thumbY + 0.6, Math.max(0.0, anim.curW - 12.0), 0.7, 0.35, 0x90FFFFFF);
            }
        }

        // 绘制各分段的文本标签与前置图标
        RtsTrueTypeFont fActive = RtsTrueTypeFont.bold(12.0f);
        RtsTrueTypeFont fIdle = RtsTrueTypeFont.regular(12.0f);
        for (int i = 0; i < n; i++) {
            final int idx = i;
            double sx = x + pad + i * segW;
            boolean active = i == safeIdx;
            boolean hov = mx >= sx && mx < sx + segW && my >= y && my < y + h;
            int fg = active ? (pal.isChamfer() ? pal.trmAccentText() : pal.ink) : (hov ? pal.ink : pal.muted);
            RtsTrueTypeFont font = active ? fActive : fIdle;
            RtsIcons.Icon ico = (icons != null && i < icons.length) ? icons[i] : null;
            String lbl = labels[i] != null ? labels[i] : "";

            if (ico != null && !lbl.isEmpty()) {
                double icoSz = Math.min(12.5, thumbH * 0.48);
                String trimmed = font.trim(lbl, (float) Math.max(12.0, segW - icoSz - 16.0));
                double totalW = icoSz + 5.0 + font.width(trimmed);
                double startX = sx + Math.max(6.0, (segW - totalW) * 0.5);
                RtsIcons.draw(ico, startX + icoSz * 0.5, y + h * 0.5, icoSz, active ? pal.trmAccentText() : fg);
                font.draw(trimmed, startX + icoSz + 5.0, y + (h - font.height()) * 0.5, fg);
            } else if (ico != null) {
                RtsIcons.draw(ico, sx + segW * 0.5, y + h * 0.5, Math.min(13.5, thumbH * 0.5), fg);
            } else {
                String trimmed = font.trim(lbl, (float) Math.max(12.0, segW - 12.0));
                font.drawCentered(trimmed, sx + segW * 0.5, y + (h - font.height()) * 0.5, fg);
            }

            if (onSelect != null) {
                addHit((int) Math.floor(sx), y, (int) Math.ceil(segW), h, new Runnable() {
                    @Override
                    public void run() {
                        onSelect.accept(idx);
                    }
                });
            }
        }
    }

    /**
     * 带底边细基线与平滑滑动 {@code --accent} 强调色下划线的 TRM-UI 水平标签栏 {@code Tabs}。
     */
    public void drawTabs(String id, int x, int y, int w, int h,
                         String[] labels, int selectedIdx, int mx, int my, final IntConsumer onSelect) {
        if (labels == null || labels.length == 0) return;
        RtsTheme.Palette pal = CommanderSkin.palette();
        int n = labels.length;
        int safeIdx = Math.max(0, Math.min(n - 1, selectedIdx));

        // 贯穿全宽的凹槽分隔线
        CommanderSkin.divider(pal, x, y + h - 1.0, w, true);

        RtsTrueTypeFont fActive = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fIdle = RtsTrueTypeFont.regular(13.0f);
        double[] tabX = new double[n];
        double[] tabW = new double[n];
        double cursor = x;
        for (int i = 0; i < n; i++) {
            String lbl = labels[i] != null ? labels[i] : "";
            double tw = Math.ceil(fActive.width(lbl)) + 20.0;
            tabX[i] = cursor;
            tabW[i] = tw;
            cursor += tw + 6.0;
        }
        // 当总宽度超出容器可用宽度时按比例均匀压缩各标签间距
        double totalNeeded = cursor - 6.0 - x;
        if (totalNeeded > w && totalNeeded > 1.0) {
            double scale = w / totalNeeded;
            cursor = x;
            for (int i = 0; i < n; i++) {
                tabX[i] = cursor;
                tabW[i] = tabW[i] * scale;
                cursor += tabW[i] + 4.0 * scale;
            }
        }

        // 推进底部强调色滑条平滑位移动画
        SliderAnimState anim = sliderAnims.get("tab:" + id);
        if (anim == null) {
            anim = new SliderAnimState();
            sliderAnims.put("tab:" + id, anim);
        }
        double targetX = tabX[safeIdx] + 8.0;
        double targetW = Math.max(14.0, tabW[safeIdx] - 16.0);
        if (!anim.initialized) {
            anim.curX = targetX;
            anim.curW = targetW;
            anim.initialized = true;
        } else {
            anim.curX = approach(anim.curX, targetX, 19.0);
            anim.curW = approach(anim.curW, targetW, 19.0);
        }

        for (int i = 0; i < n; i++) {
            final int idx = i;
            double tx = tabX[i];
            double tw = tabW[i];
            boolean active = i == safeIdx;
            boolean hov = mx >= tx && mx < tx + tw && my >= y && my < y + h;
            if (active && pal.isChamfer()) {
                LiquidGlassRenderer.chamferFillGradient(tx, y + 1, tw, h - 3, 0, 0,
                        RtsTheme.withAlpha(pal.accent, 0.0f), pal.accentSoft());
            } else if (hov && !active && !pal.isChamfer()) {
                LiquidGlassRenderer.drawRoundedRect(tx, y + 2, tw, h - 6, 7.0, pal.trmInkHover());
            }
            RtsTrueTypeFont font = active ? fActive : fIdle;
            int fg = active ? (pal.isChamfer() ? pal.trmAccentText() : pal.ink) : (hov ? pal.ink : pal.muted);
            String trimmed = font.trim(labels[i] != null ? labels[i] : "", (float) Math.max(12.0, tw - 8.0));
            font.drawCentered(trimmed, tx + tw * 0.5, y + (h - 3 - font.height()) * 0.5, fg);
            if (hov && !trimmed.equals(labels[i])) deferTooltip(labels[i], mx, my);

            addHit((int) Math.floor(tx), y, (int) Math.ceil(tw), h, new Runnable() {
                @Override
                public void run() {
                    if (onSelect != null) onSelect.accept(idx);
                }
            });
        }

        // 贴合底边的 3px 45° 切角强调条
        if (pal.isChamfer()) {
            LiquidGlassRenderer.drawChamferBar(anim.curX, y + h - 3.0, anim.curW, 3.0, true, pal.accent);
        } else {
            LiquidGlassRenderer.drawRoundedRect(anim.curX, y + h - 2.5, anim.curW, 2.5, 1.25, pal.accent);
        }
    }

    /**
     * 带平滑旋转箭头与顶层传送门弹出列表的 TRM-UI 动画下拉选择器 {@code Dropdown}。
     */
    public void drawDropdown(final String id, final int x, final int y, final int w, final int h,
                             String currentLabel, final String[] optionLabels, final int selectedIdx,
                             int mx, int my, final IntConsumer onSelect) {
        final List<MenuOption> opts = new ArrayList<>();
        if (optionLabels != null) {
            for (int i = 0; i < optionLabels.length; i++) {
                final int idx = i;
                opts.add(MenuOption.item(optionLabels[i], i == selectedIdx, new Runnable() {
                    @Override
                    public void run() {
                        closePopup();
                        if (onSelect != null) onSelect.accept(idx);
                    }
                }));
            }
        }
        drawMenuTrigger(id, x, y, w, h, null, currentLabel, false, false, false, null, null, null, opts, mx, my, null);
    }

    /**
     * TRM-UI 菜单 / 气泡窗触发按钮（供顶栏主题菜单、AI 服务商预设菜单、底栏任务队列气泡窗等复用），
     * 自带箭头平滑旋转与弹出层进出场过渡动画。
     */
    public void drawMenuTrigger(final String id, final int x, final int y, final int w, final int h,
                                RtsIcons.Icon leadingIcon, String label, boolean primaryStyle,
                                boolean preferAbove, boolean quiet,
                                final String popoverTitle, final String headerActionLabel, final Runnable onHeaderAction,
                                final List<MenuOption> options, int mx, int my, Runnable onRightClick) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        boolean open = isPopupOpen(id);
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;

        // 0..180 度箭头平滑旋转插值
        float targetRot = open ? 1.0f : 0.0f;
        float curRot = chevronAnims.getOrDefault(id, targetRot);
        curRot = approachF(curRot, targetRot, 18.0f);
        chevronAnims.put(id, curRot);

        // 在气泡窗保持展开期间实时同步最新锚点位置与菜单项列表
        if (activePopup != null && id.equals(activePopup.id) && activePopup.open) {
            activePopup.anchorX = x;
            activePopup.anchorY = y;
            activePopup.anchorW = w;
            activePopup.anchorH = h;
            activePopup.preferAbove = preferAbove;
            activePopup.title = popoverTitle;
            activePopup.headerActionLabel = headerActionLabel;
            activePopup.onHeaderAction = onHeaderAction;
            activePopup.options = options != null ? options : new ArrayList<MenuOption>();
        }

        int fg;
        if (primaryStyle) {
            CommanderSkin.primary(pal, x, y, w, h, hover || open);
            fg = pal.onAccent();
        } else {
            if (quiet) {
                if (hover || open) LiquidGlassRenderer.drawRoundedRect(x, y, w, h, 5, pal.hover);
            } else {
                CommanderSkin.outline(pal, x, y, w, h, hover || open);
            }
            fg = open ? pal.trmAccentText() : pal.ink;
        }

        RtsTrueTypeFont font = primaryStyle ? RtsTrueTypeFont.bold(12.5f) : RtsTrueTypeFont.regular(12.5f);
        double leftPad = 10.0;
        if (leadingIcon != null) {
            RtsIcons.draw(leadingIcon, x + leftPad + 6.5, y + h * 0.5, 13.0, fg);
            leftPad += 19.0;
        }
        String safe = label != null ? label : "";
        double maxTextW = Math.max(12.0, w - leftPad - 22.0);
        String trimmed = font.trim(safe, (float) maxTextW);
        font.draw(trimmed, x + leftPad, y + (h - font.height()) * 0.5, fg);

        // 平滑旋转的 TRM-UI 展开箭头（preferAbove 且未展开时朝上，展开后顺时针旋转 180°！）
        float baseDeg = preferAbove ? 180.0f : 0.0f;
        float deg = baseDeg + curRot * 180.0f;
        int chevCol = primaryStyle ? pal.onAccent() : (open ? pal.trmAccentText() : pal.muted);
        RtsIcons.drawRotated(RtsIcons.Icon.CHEVRON_DOWN, x + w - 12.0, y + h * 0.5, 9.5, chevCol, deg);

        addHit(x, y, w, h, new Runnable() {
            @Override
            public void run() {
                if (isPopupOpen(id)) {
                    closePopup();
                } else {
                    PopupState ps = new PopupState();
                    ps.id = id;
                    ps.anchorX = x;
                    ps.anchorY = y;
                    ps.anchorW = w;
                    ps.anchorH = h;
                    ps.minWidth = Math.max(w, popoverTitle != null ? 286 : 168);
                    ps.preferAbove = preferAbove;
                    ps.title = popoverTitle;
                    ps.headerActionLabel = headerActionLabel;
                    ps.onHeaderAction = onHeaderAction;
                    ps.options = options != null ? new ArrayList<>(options) : new ArrayList<MenuOption>();
                    ps.open = true;
                    ps.progress = 0.02f;
                    activePopup = ps;
                }
            }
        }, onRightClick);
    }

    /**
     * 在所有窗口表面最上方渲染处于展开或收起过渡中的 TRM-UI 悬浮下拉框或气泡窗，
     * 带平滑缩放、纵向微移与淡入淡出动效。必须在 {@code drawScreen} 末尾调用。
     */
    public void renderPopups(int vw, int vh, int mx, int my) {
        lastKnownMouseX = mx;
        lastKnownMouseY = my;
        if (activePopup == null || activePopup.progress <= 0.004f) return;

        final PopupState ps = activePopup;
        deferredTooltipText = null;
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fItem = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fItemBold = RtsTrueTypeFont.bold(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);

        boolean hasHeader = ps.title != null && !ps.title.isEmpty();
        int pad = 6;
        int headerH = hasHeader ? 34 : 0;

        // 计算弹出面板的自然内容宽度与高度
        int contentW = Math.max(ps.minWidth, ps.anchorW);
        if (ps.recipeActions == null) {
            for (MenuOption opt : ps.options) {
                double labelW = fItemBold.width(opt.label) + (opt.icon != null ? 24 : 0) + 42;
                if (labelW > contentW) contentW = (int) Math.ceil(labelW);
            }
        }
        int clampMinX = Math.max(8, popupClampMinX);
        int clampMaxX = Math.min(vw - 8, popupClampMaxX);
        int maxPopW = Math.min(360, Math.max(168, clampMaxX - clampMinX));
        int popW = Math.max(168, Math.min(maxPopW, contentW));
        if (ps.recipeActions != null && popW < 116 + ps.recipeActions.size() * 26) headerH += 28;
        int modeBarH = (ps.recipeModeLabels != null && ps.recipeModeLabels.length > 0) ? 30 : 0;
        int filterBarH = (ps.recipeFilterLabels != null && ps.recipeFilterLabels.length > 0) ? 28 : 0;
        int footerHintH = (ps.recipeFooterHint != null && !ps.recipeFooterHint.isEmpty()) ? 20 : 0;
        headerH += modeBarH + filterBarH;
        int listH = ps.options.isEmpty() ? 38 : 0;
        for (MenuOption opt : ps.options) {
            if (opt.dividerBefore) listH += 9;
            listH += opt.height(popW - pad * 2 - 7);
        }
        int maxPopH = Math.min(340, vh - 24);
        int popH = Math.min(maxPopH, headerH + listH + footerHintH + pad * 2);

        int gap = 6;
        boolean openUp = ps.preferAbove || (ps.anchorY + ps.anchorH + gap + popH > vh - 8 && ps.anchorY - gap - popH >= 8);
        int px = ps.anchorX;
        if (px + popW > clampMaxX) px = clampMaxX - popW;
        if (px < clampMinX) px = clampMinX;
        int py = openUp ? (ps.anchorY - gap - popH) : (ps.anchorY + ps.anchorH + gap);
        py = Math.max(8, Math.min(vh - popH - 8, py));

        int listViewportH = Math.max(24, popH - pad * 2 - headerH - footerHintH);
        ps.maxScrollPx = Math.max(0, listH - listViewportH);
        ps.scrollPx = Math.max(0, Math.min(ps.maxScrollPx, ps.scrollPx));
        ps.popX = px;
        ps.popY = py;
        ps.popW = popW;
        ps.popH = popH;

        float eased = easeOutCubic(ps.progress);
        float slideY = (openUp ? 6.0f : -6.0f) * (1.0f - eased);
        float scale = 0.972f + 0.028f * eased;
        float pivotX = px + popW * 0.5f;
        float pivotY = openUp ? (py + popH) : py;

        if (eased < 0.996f) {
            LiquidGlassRenderer.pushAlpha(eased);
            GL11.glPushMatrix();
            try {
                GL11.glTranslatef(0f, slideY, 0f);
                GL11.glTranslatef(pivotX, pivotY, 0f);
                GL11.glScalef(scale, scale, 1.0f);
                GL11.glTranslatef(-pivotX, -pivotY, 0f);
                drawPopupSurfaceAndItems(ps, px, py, popW, popH, pad, headerH, hasHeader, pal, fItem, fItemBold, fSub, mx, my);
            } finally {
                GL11.glPopMatrix();
                LiquidGlassRenderer.popAlpha();
            }
            return;
        }
        drawPopupSurfaceAndItems(ps, px, py, popW, popH, pad, headerH, hasHeader, pal, fItem, fItemBold, fSub, mx, my);
    }

    private void drawPopupSurfaceAndItems(final PopupState ps, int px, int py, int popW, int popH,
                                          int pad, int headerH, boolean hasHeader, RtsTheme.Palette pal,
                                          RtsTrueTypeFont fItem, RtsTrueTypeFont fItemBold, RtsTrueTypeFont fSub,
                                          int mx, int my) {
        CommanderSkin.dropdownBox(pal, px, py, popW, popH, hasHeader ? headerH + pad : 0);

        int cy = py + pad;
        if (hasHeader) {
            int modeBarH = (ps.recipeModeLabels != null && ps.recipeModeLabels.length > 0) ? 30 : 0;
            int filterBarH = (ps.recipeFilterLabels != null && ps.recipeFilterLabels.length > 0) ? 28 : 0;
            int topHeaderH = headerH - modeBarH - filterBarH;
            if (ps.recipeActions != null) {
                int buttons = ps.recipeActions.size() * 26;
                int titleW = popW - 24 - (topHeaderH > 34 ? 0 : buttons);
                fItemBold.draw(fItemBold.trim(ps.title, titleW), px + 12, cy + 7, pal.ink);
                if (ps.open && mx >= px + 8 && mx < px + 12 + titleW && my >= cy && my < cy + 28
                        && fItemBold.width(ps.title) > titleW) setTooltip(ps.title, "", mx, my);
                int ax = px + popW - 8 - buttons, ay = cy + topHeaderH - 32;
                for (MenuOption action : ps.recipeActions) {
                    boolean hover = ps.open && mx >= ax && mx < ax + 26 && my >= ay && my < ay + 26;
                    if (hover) {
                        LiquidGlassRenderer.drawRoundedRect(ax, ay, 26, 26, 6, pal.trmInkHover());
                        setTooltip(action.label, action.subLabel, mx, my);
                    }
                    int color = action.danger || action.icon == RtsIcons.Icon.TRASH ? pal.trmDanger()
                            : hover ? pal.trmAccentText() : pal.muted;
                    RtsIcons.draw(action.icon, ax + 13, ay + 13, 15, color);
                    if (ps.open) popupHits.add(new HitZone(ax, ay, 26, 26, action.onSelect, null));
                    ax += 26;
                }
            } else fItemBold.draw(fItemBold.trim(ps.title, popW - 96), px + 12, cy + 7, pal.ink);
            int segY = cy + topHeaderH - 2;
            if (modeBarH > 0) {
                drawPopupSegmentBar(ps, px + 8, segY, popW - 16, 24,
                        ps.recipeModeLabels, ps.recipeModeIcons, ps.recipeModeColors,
                        ps.recipeModeSelected, idx -> {
                            ps.recipeModeSelected = idx;
                            if (ps.onRecipeModeSelect != null) ps.onRecipeModeSelect.accept(idx);
                        }, pal, mx, my);
                segY += modeBarH;
            }
            if (filterBarH > 0) {
                drawPopupSegmentBar(ps, px + 8, segY, popW - 16, 22,
                        ps.recipeFilterLabels, ps.recipeFilterIcons, ps.recipeFilterColors,
                        ps.recipeFilterSelected, idx -> {
                            ps.recipeFilterSelected = idx;
                            if (ps.onRecipeFilterSelect != null) ps.onRecipeFilterSelect.accept(idx);
                        }, pal, mx, my);
            }
            if (ps.headerActionLabel != null && !ps.headerActionLabel.isEmpty() && ps.onHeaderAction != null) {
                RtsTrueTypeFont fAct = RtsTrueTypeFont.regular(11.5f);
                int aw = (int) Math.ceil(fAct.width(ps.headerActionLabel)) + 14;
                int ax = px + popW - aw - 8;
                int ay = cy + 3;
                boolean ahov = mx >= ax && mx < ax + aw && my >= ay && my < ay + 24;
                if (ahov) {
                    LiquidGlassRenderer.drawRoundedRect(ax, ay, aw, 24, 6.0, pal.trmInkHover());
                }
                fAct.drawCentered(ps.headerActionLabel, ax + aw * 0.5, ay + (24 - fAct.height()) * 0.5, pal.trmAccentText());
                if (ps.open) {
                    popupHits.add(new HitZone(ax, ay, aw, 24, new Runnable() {
                        @Override
                        public void run() {
                            closePopup();
                            ps.onHeaderAction.run();
                        }
                    }, null));
                }
            }
            LiquidGlassRenderer.drawRoundedRect(px + 8, cy + headerH - 3, popW - 16, 1.0, 0.5, pal.trmHairline());
            cy += headerH;
        }

        if (ps.options.isEmpty()) {
            fSub.drawCentered(com.gtnhrts.client.RtsI18n.zhEn("暂无条目", "No entries"), px + popW * 0.5, cy + 12, pal.muted);
            return;
        }

        int footerHintH = (ps.recipeFooterHint != null && !ps.recipeFooterHint.isEmpty()) ? 20 : 0;
        int listTop = cy;
        int maxY = py + popH - pad - footerHintH;
        int listViewportH = Math.max(16, maxY - listTop);
        boolean scrollable = ps.maxScrollPx > 0;
        int rx = px + pad;
        int rw = popW - pad * 2 - (scrollable ? 7 : 0);

        Minecraft mc = null;
        try { mc = Minecraft.getMinecraft(); } catch (Throwable ignored) {}
        boolean clipped = false;
        if (mc != null && scrollable) {
            LiquidGlassRenderer.pushClip(mc, px + 2, listTop, popW - 4, listViewportH);
            clipped = true;
        }
        try {
            int itemY = listTop - ps.scrollPx;
            for (final MenuOption opt : ps.options) {
                if (opt.dividerBefore) {
                    if (itemY + 9 >= listTop && itemY <= maxY) {
                        LiquidGlassRenderer.drawRoundedRect(px + 10, itemY + 4, popW - 20 - (scrollable ? 7 : 0), 1.0, 0.5, pal.trmHairline());
                    }
                    itemY += 9;
                }
                int rowH = opt.height(popW - pad * 2 - 7);
                int rowBot = itemY + rowH;
                if (rowBot > listTop && itemY < maxY) {
                    int hitTop = Math.max(listTop, itemY);
                    int hitBot = Math.min(maxY, rowBot);
                    boolean hov = ps.open && mx >= rx && mx < rx + rw && my >= hitTop && my < hitBot;
                    if (opt.selected) {
                        LiquidGlassRenderer.drawRoundedRect(rx, itemY, rw, rowH, 7.0, hov ? RtsTheme.withAlpha(pal.accent, 0.22f) : pal.trmAccentSoft());
                    } else if (hov) {
                        LiquidGlassRenderer.drawRoundedRect(rx, itemY, rw, rowH, 7.0, pal.trmInkHover());
                    }

                    if (opt.recipe != null) {
                        String label = opt.recipe.draw(rx, itemY, popW - pad * 2 - 7, hov ? mx : -1, my, ps::icon);
                        if (hov) setTooltip(label, opt.recipe.details(), mx, my);
                    } else {
                        double tx = rx + 10.0;
                        if (opt.selected && pal.isChamfer()) {
                            LiquidGlassRenderer.chamferFill(rx + 6.0, itemY + rowH * 0.5 - 2.0, 4.0, 4.0, 0, 0, pal.accent);
                            tx = rx + 15.0;
                        }
                        int fg = opt.danger ? pal.trmDanger() : (opt.selected ? pal.trmAccentText() : pal.ink);
                        if (opt.icon != null) {
                            RtsIcons.draw(opt.icon, tx + 6.5, itemY + rowH * 0.5, 13.0, opt.selected ? pal.trmAccentText() : (opt.danger ? pal.trmDanger() : pal.muted));
                            tx += 21.0;
                        }
                        double textMaxW = Math.max(24.0, (rx + rw) - tx - (opt.selected ? 26.0 : 10.0));
                        RtsTrueTypeFont lf = opt.selected ? fItemBold : fItem;
                        if (opt.subLabel.isEmpty()) {
                            lf.draw(lf.trim(opt.label, (float) textMaxW), tx, itemY + (rowH - lf.height()) * 0.5, fg);
                        } else {
                            lf.draw(lf.trim(opt.label, (float) textMaxW), tx, itemY + 5.5, fg);
                            fSub.draw(fSub.trim(opt.subLabel, (float) textMaxW), tx, itemY + 23.0,
                                    opt.danger ? pal.trmDanger() : pal.muted);
                        }
                        if (hov && ps.recipeActions != null && lf.width(opt.label) > textMaxW)
                            setTooltip(opt.label, opt.subLabel, mx, my);
                    }
                    if (opt.selected) {
                        RtsIcons.draw(RtsIcons.Icon.CHECK, rx + rw - 13.0, itemY + rowH * 0.5, 11.5, pal.trmAccentText());
                    }
                    if (ps.open && opt.onSelect != null && hitBot > hitTop) {
                        popupHits.add(new HitZone(rx, hitTop, rw, hitBot - hitTop, opt.onSelect, null));
                    }
                }
                itemY += rowH;
            }
        } finally {
            if (clipped) {
                LiquidGlassRenderer.popClip();
            }
        }
        if (scrollable) {
            drawPopupThinScrollBar(px + popW - 7, listTop + 2, listViewportH - 4,
                    ps.scrollPx, listViewportH, listViewportH + ps.maxScrollPx);
        }
        if (footerHintH > 0) {
            int fy = py + popH - pad - footerHintH + 2;
            LiquidGlassRenderer.drawRoundedRect(px + 8, fy - 2, popW - 16, 1.0, 0.5, pal.trmHairline());
            fSub.drawCentered(fSub.trim(ps.recipeFooterHint, popW - 16), px + popW * 0.5, fy + 2, pal.muted);
        }
    }

    private void drawPopupSegmentBar(PopupState ps, int barX, int barY, int barW, int barH,
                                     String[] labels, RtsIcons.Icon[] icons, int[] colors, int selected,
                                     IntConsumer onSelect, RtsTheme.Palette pal, int mx, int my) {
        int n = labels.length;
        int segW = barW / n;
        LiquidGlassRenderer.drawRoundedRect(barX, barY, barW, barH, 6.0, pal.trmWorkspaceBg());
        for (int i = 0; i < n; i++) {
            int sx = barX + i * segW;
            int sw = (i == n - 1) ? (barX + barW - sx) : segW;
            boolean sel = i == selected;
            boolean hov = ps.open && mx >= sx && mx < sx + sw && my >= barY && my < barY + barH;
            int col = (colors != null && i < colors.length && colors[i] != 0) ? colors[i] : pal.accent;
            if (sel) {
                LiquidGlassRenderer.drawRoundedRect(sx + 1, barY + 1, sw - 2, barH - 2, 5.0, RtsTheme.withAlpha(col, 0.24f));
                LiquidGlassRenderer.drawRoundedOutline(sx + 1, barY + 1, sw - 2, barH - 2, 5.0, 1.0f, col);
            } else if (hov) {
                LiquidGlassRenderer.drawRoundedRect(sx + 1, barY + 1, sw - 2, barH - 2, 5.0, pal.trmInkHover());
            }
            RtsIcons.Icon ic = (icons != null && i < icons.length) ? icons[i] : null;
            String lbl = labels[i];
            RtsTrueTypeFont mf = sel ? RtsTrueTypeFont.bold(11.0f) : RtsTrueTypeFont.regular(11.0f);
            double tw = mf.width(lbl) + (ic != null ? 15 : 0);
            double tx = sx + (sw - tw) * 0.5;
            int fg = sel ? col : (hov ? pal.ink : pal.muted);
            if (ic != null) {
                RtsIcons.draw(ic, tx + 5.5, barY + barH * 0.5, 11.0, fg);
                tx += 15;
            }
            mf.draw(lbl, tx, barY + (barH - mf.height()) * 0.5, fg);
            if (ps.open && onSelect != null) {
                final int idx = i;
                popupHits.add(new HitZone(sx, barY, sw, barH, () -> onSelect.accept(idx), null));
            }
        }
    }

    // =========================================================================
    //  分组与控件
    // =========================================================================

    public void drawCard(int x, int y, int w, int h, boolean accentHero) {
        var pal = CommanderSkin.palette();
        CommanderSkin.surface(pal, x, y, w, h, accentHero);
        CommanderSkin.section(pal, x, y, w, h);
    }

    public void drawRow(int x, int y, int w, int h, boolean selected, boolean hovered) {
        if (w <= 0 || h <= 0) return;
        RtsTheme.Palette pal = CommanderSkin.palette();
        if (!pal.isChamfer()) {
            if (!selected && !hovered) {
                if (w > 32) LiquidGlassRenderer.drawRoundedRect(x + 10, y + h - 1, w - 20, 1, 0,
                        RtsTheme.withAlpha(pal.ink, 0.07f));
                return;
            }
            LiquidGlassRenderer.drawRoundedRect(x, y, w, h, 5, selected
                    ? RtsTheme.withAlpha(pal.accent, hovered ? 0.22f : 0.15f) : pal.trmInkHover());
            if (selected && h >= 20) LiquidGlassRenderer.drawRoundedRect(x, y + 6, 3, h - 12, 1.5, pal.accent);
            return;
        }
        if (selected) {
            CommanderSkin.selected(pal, x, y, w, h, hovered, false);
        } else if (hovered) {
            LiquidGlassRenderer.chamferFill(x, y, w, h, 0, 0, pal.trmInkHover());
        }
        if (w > 16) {
            LiquidGlassRenderer.chamferFill(x, y + h - 1, w, 1, 0, 0, RtsTheme.withAlpha(pal.frameOuter(), 0.50f));
        }
    }

    /** 图标和提示共用同一块点击区域。 */
    public void icon(int x, int y, int size, RtsIcons.Icon icon, String variant, String tip,
                     int mx, int my, Runnable action) {
        if (drawIconButton(x, y, size, size, icon, variant, mx, my, action)) deferTooltip(tip, mx, my);
    }

    public boolean drawButton(FontRenderer ignoredFr, int x, int y, int w, int h, String label, String variant,
                              int mx, int my, Runnable onLeft) {
        return drawButton(ignoredFr, x, y, w, h, label, variant, mx, my, onLeft, null);
    }

    public boolean drawButton(FontRenderer ignoredFr, int x, int y, int w, int h, String label, String variant,
                              int mx, int my, Runnable onLeft, Runnable onRight) {
        return drawIconTextButton(x, y, w, h, null, label, variant, mx, my, onLeft, onRight);
    }

    public boolean drawIconButton(int x, int y, int w, int h, RtsIcons.Icon icon, String variant,
                                  int mx, int my, Runnable onLeft) {
        return drawIconTextButton(x, y, w, h, icon, "", variant, mx, my, onLeft, null);
    }

    /** 与主窗口共用按钮状态和圆角。 */
    public boolean drawIconTextButton(int x, int y, int w, int h, RtsIcons.Icon icon, String label, String variant,
                                      int mx, int my, Runnable onLeft, Runnable onRight) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = CommanderSkin.palette();
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;
        boolean iconOnly = icon != null && (label == null || label.isEmpty());
        int textCol;
        if ("primary".equals(variant)) {
            CommanderSkin.primary(pal, x, y, w, h, hover);
            textCol = pal.onAccent();
        } else if ("on".equals(variant)) {
            if (iconOnly) CommanderSkin.iconButton(pal, x, y, w, h, hover, true, true);
            else CommanderSkin.tile(pal, x, y, w, h, hover, true);
            textCol = pal.trmAccentText();
        } else if ("danger".equals(variant)) {
            CommanderSkin.danger(pal, x, y, w, h, hover, true);
            textCol = pal.trmDanger();
        } else if ("text".equals(variant) || iconOnly) {
            if (iconOnly) CommanderSkin.iconButton(pal, x, y, w, h, hover, false, true);
            else CommanderSkin.textButton(pal, x, y, w, h, hover, true);
            textCol = hover || iconOnly ? pal.ink : pal.muted;
        } else {
            CommanderSkin.outline(pal, x, y, w, h, hover);
            textCol = pal.ink;
        }

        String safeLbl = label != null ? label : "";
        RtsTrueTypeFont font = ("primary".equals(variant) || "on".equals(variant))
                ? RtsTrueTypeFont.bold(12.5f) : RtsTrueTypeFont.regular(12.5f);
        double icoSize = iconOnly ? Math.min(20, Math.min(w, h) * 0.58) : Math.min(15, h * 0.5);

        if (icon != null && safeLbl.isEmpty()) {
            RtsIcons.draw(icon, x + w * 0.5, y + h * 0.5, icoSize, textCol);
        } else if (icon != null) {
            double maxText = Math.max(12.0, w - icoSize - 20.0);
            String trimmed = font.trim(safeLbl, (float) maxText);
            double totalW = icoSize + 6.0 + font.width(trimmed);
            double sx = x + Math.max(8.0, (w - totalW) * 0.5);
            RtsIcons.draw(icon, sx + icoSize * 0.5, y + h * 0.5, icoSize, textCol);
            if (theme.trueGlass && !"primary".equals(variant)) {
                font.drawShadow(trimmed, sx + icoSize + 6.0, y + (h - font.height()) * 0.5, textCol);
            } else {
                font.draw(trimmed, sx + icoSize + 6.0, y + (h - font.height()) * 0.5, textCol);
            }
        } else if (!safeLbl.isEmpty()) {
            String trimmed = font.trim(safeLbl, Math.max(12, w - 14));
            if (theme.trueGlass && !"primary".equals(variant)) {
                font.drawCenteredShadow(trimmed, x + w * 0.5, y + (h - font.height()) * 0.5, textCol);
            } else {
                font.drawCentered(trimmed, x + w * 0.5, y + (h - font.height()) * 0.5, textCol);
            }
        }

        if (onLeft != null || onRight != null) {
            addHit(x, y, w, h, onLeft, onRight);
        }
        return hover;
    }

    /** 与设置窗口共用开关，保留原来更大的点击区。 */
    public void drawSwitch(int x, int y, boolean on, Runnable onToggle) {
        drawSwitch("sw@" + x + ":" + y, x, y, on, onToggle);
    }

    public void drawSwitch(String id, int x, int y, boolean on, Runnable onToggle) {
        int w = 36, h = 20;
        RtsTheme.Palette pal = CommanderSkin.palette();
        float target = on ? 1.0f : 0.0f;
        float cur = switchAnims.getOrDefault(id, target);
        cur = approachF(cur, target, 20.0f);
        switchAnims.put(id, cur);

        CommanderSkin.toggle(pal, x, y + h / 2d, cur, onToggle != null);
        if (onToggle != null) {
            addHit(x - 4, y - 4, w + 8, h + 8, onToggle);
        }
    }

    /** 清晰的 GT 铭牌连续/步进滑块控件。 */
    public void drawSlider(String id, int x, int y, int w, double min, double max, double value, DoubleConsumer onChange) {
        int h = 16;
        RtsTheme.Palette pal = CommanderSkin.palette();
        double frac = Math.max(0.0, Math.min(1.0, (value - min) / Math.max(1e-6, max - min)));
        boolean hovered = id != null && id.equals(draggingSliderId)
                || (lastKnownMouseX >= x - 4 && lastKnownMouseX <= x + w + 4
                && lastKnownMouseY >= y - 4 && lastKnownMouseY <= y + h + 4);
        CommanderSkin.slider(pal, x, y, w, h, frac, hovered);
        if (onChange != null) {
            sliders.add(new SliderZone(id, x, y, w, h, min, max, onChange));
        }
    }

    public void drawTextInput(FontRenderer ignoredFr, TextInput input, int x, int y, int w, int h) {
        drawTextInputWithIcon(input, x, y, w, h, null);
    }

    /** 清晰的 TRM-UI 单行文本输入框（圆角 r=8px --rs，O(N) 光标视窗裁剪，支持右键清空与点击 × 图标清空）。 */
    public void drawTextInputWithIcon(TextInput input, int x, int y, int w, int h, RtsIcons.Icon leadingIcon) {
        drawTextInputInternal(input, x, y, w, h, leadingIcon, null);
    }

    void compositionAnchor(TextInput input, double caretX, double caretY, double width, double height) {
        boolean enabled = input.isEffectiveImeEnabled();
        imeBridge.setActive(enabled);
        if (enabled) imeBridge.updateCandidateRectVirtual(caretX,caretY,width,height);
    }

    public void drawTextInputWithPixelIcon(TextInput input, int x, int y, int w, int h, RtsPixelIcons.PixelIcon pixelIcon) {
        drawTextInputInternal(input, x, y, w, h, null, pixelIcon);
    }

    private void drawTextInputInternal(TextInput input, int x, int y, int w, int h,
                                       RtsIcons.Icon leadingIcon, RtsPixelIcons.PixelIcon pixelIcon) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = CommanderSkin.palette();
        input.syncCaret();
        input.lastX = x; input.lastY = y; input.lastW = w; input.lastH = h;
        input.visibleThisFrame = true;
        input.blockedByModal = false;
        boolean focused = input.id.equals(focusedInputId);
        boolean empty = input.value.isEmpty();
        boolean showClearBtn = !empty && w >= 64;
        input.clearButtonVisible = showClearBtn;

        boolean hovered = lastKnownMouseX >= x && lastKnownMouseX < x + w
                && lastKnownMouseY >= y && lastKnownMouseY < y + h;
        CommanderSkin.inputBox(pal, x, y, w, h, hovered, focused);

        double textX = x + 11.0;
        if (pixelIcon != null) {
            RtsPixelIcons.draw(pixelIcon, x + 16.0, y + h * 0.5, 16.0, focused ? 0xFFFFFFFF : 0xDCE4ECF6);
            textX = x + 30.0;
        } else if (leadingIcon != null) {
            RtsIcons.draw(leadingIcon, x + 16.0, y + h * 0.5, 13.0, focused ? pal.trmAccentText() : pal.muted);
            textX = x + 28.0;
        }

        double rightPad = showClearBtn ? 24.0 : 11.0;
        if (showClearBtn) {
            boolean clearHov = lastKnownMouseX >= x + w - 24 && lastKnownMouseX < x + w
                    && lastKnownMouseY >= y && lastKnownMouseY < y + h;
            if (clearHov) {
                LiquidGlassRenderer.drawRoundedRect(x + w - 21.0, y + (h - 16.0) * 0.5, 16.0, 16.0, 8.0, pal.trmInkHover());
            }
            RtsIcons.draw(RtsIcons.Icon.CLOSE, x + w - 13.0, y + h * 0.5, 9.5, clearHov ? pal.ink : pal.muted);
        }

        RtsTrueTypeFont font = RtsTrueTypeFont.regular(12.5f);
        double availW = Math.max(16.0, x + w - textX - rightPad);
        String rawShown = empty ? input.placeholder : (input.password ? input.maskedText() : input.value);
        int col = empty ? pal.muted : pal.ink;

        String shown;
        double caretOffsetPx = 0.0;
        if (!empty && focused) {
            int caret = Math.max(0, Math.min(rawShown.length(), input.caretPos));
            double maxTailW = Math.max(12.0, availW - 4.0);
            long slice = font.computeVisibleSlice(rawShown, caret, (float) maxTailW);
            int visStart = (int) (slice >>> 32);
            int visEnd = (int) slice;
            shown = (visStart == 0 && visEnd == rawShown.length())
                    ? rawShown
                    : rawShown.substring(visStart, visEnd);
            caretOffsetPx = font.widthRange(rawShown, visStart, Math.max(visStart, Math.min(visEnd, caret)));
        } else {
            shown = font.trim(rawShown, (float) availW);
        }

        double ty = y + (h - font.height()) * 0.5;
        if (focused && !empty && input.allSelected) {
            double selW = Math.min(availW, font.width(shown) + 3.0);
            LiquidGlassRenderer.drawRoundedRect(textX - 1.5, y + 5.0, selW, h - 10.0, 4.0, pal.trmAccentSoft());
        }
        if (theme.trueGlass) {
            font.drawShadow(shown, textX, ty, col);
        } else {
            font.draw(shown, textX, ty, col);
        }

        if (focused) {
            compositionAnchor(input, textX + (empty ? 0.0 : caretOffsetPx) + 1.0, ty, availW, font.height());
            if ((System.currentTimeMillis() / 520L) % 2L == 0L) {
                double cx = textX + (empty ? 0.0 : caretOffsetPx) + 1.0;
                if (cx < x + w - (showClearBtn ? 22.0 : 6.0)) {
                    LiquidGlassRenderer.drawRoundedRect(cx, y + 7.0, 1.5, h - 14.0, 0.75, pal.accent);
                }
            }
        }
    }

    /** 清晰的 TRM-UI 状态胶囊标签（圆角 r=8px --rs，在深色与浅色主题下均保证 100% 清晰对比度）。 */
    public int drawChip(FontRenderer ignoredFr, int x, int y, String label, String tone) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        int bg, fg;
        if ("ok".equals(tone)) {
            bg = pal.trmOkSoft();
            fg = pal.trmOk();
        } else if ("warn".equals(tone)) {
            bg = pal.trmWarnSoft();
            fg = pal.trmWarn();
        } else if ("err".equals(tone)) {
            bg = pal.trmDangerSoft();
            fg = pal.trmDanger();
        } else if ("accent".equals(tone)) {
            bg = pal.trmAccentSoft();
            fg = pal.trmAccentText();
        } else {
            bg = pal.trmChipNeutralBg();
            fg = pal.muted;
        }

        RtsTrueTypeFont font = RtsTrueTypeFont.bold(11.0f);
        int w = (int) Math.ceil(font.width(label)) + 16;
        int h = 22;
        CommanderSkin.badge(pal, x, y, w, h, bg);
        font.drawCentered(label, x + w * 0.5, y + (h - font.height()) * 0.5, fg);
        return w;
    }

    public int drawVoltageBadge(FontRenderer ignoredFr, int x, int y, int tierIdx) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        int idx = Math.max(0, Math.min(RtsTheme.GT_TIER_NAMES.length - 1, tierIdx));
        String name = RtsTheme.GT_TIER_NAMES[idx];
        RtsTrueTypeFont font = RtsTrueTypeFont.mono(10.5f, true);
        int w = (int) Math.ceil(font.width(name)) + 14;
        int h = 20;
        int gtCol = RtsTheme.gtTierColor(idx);
        int bg = gtCol != 0 ? gtCol : RtsTheme.GT_TIER_BG[idx];
        int fg = gtCol != 0 ? pal.onAccent() : RtsTheme.GT_TIER_FG[idx];
        CommanderSkin.badge(pal, x, y, w, h, bg);
        font.drawCentered(name, x + w * 0.5, y + (h - font.height()) * 0.5, fg);
        return w;
    }

    public void drawProgressBar(int x, int y, int w, int h, double ratio01, int fillArgb) {
        CommanderSkin.progressBar(CommanderSkin.palette(), x, y, w, h, ratio01, fillArgb, ratio01 > 0.005 && ratio01 < 0.999);
    }

    /** 将真实的 Minecraft ItemStack 干净缩放并渲染至 Hi-DPI 虚拟像素空间（24x24）。 */
    public static void drawItemStack(Minecraft mc, FontRenderer fr, ItemStack stack, int x, int y) {
        if (mc == null || stack == null || stack.getItem() == null) return;
        if (UiScaleFrame.deferItemStack(mc, fr, stack, x, y)) {
            return;
        }
        if (itemRenderer == null) itemRenderer = new RenderItem();
        float oldZ = itemRenderer.zLevel;
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_COLOR_BUFFER_BIT
                | GL11.GL_CURRENT_BIT | GL11.GL_LIGHTING_BIT | GL11.GL_TEXTURE_BIT
                | GL11.GL_POLYGON_BIT | GL11.GL_TRANSFORM_BIT);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef(x, y, 0.0f);
            GL11.glScalef(1.5f, 1.5f, 1.0f);
            // UiScaleFrame 的平面控件关闭了深度写入，三维物品需要完整的面遮挡和透明像素裁剪。
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(true);
            if (UiScaleFrame.isActive()) resetIconDepth();
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1F);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(GL11.GL_BACK);
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
            GL11.glEnable(GL12.GL_RESCALE_NORMAL);
            RenderHelper.enableGUIStandardItemLighting();
            itemRenderer.renderItemAndEffectIntoGUI(fr, mc.getTextureManager(), stack, 0, 0);
        } catch (Throwable ignored) {
        } finally {
            itemRenderer.zLevel = oldZ;
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }

    /** 弹层可盖住底层物品。只重置当前图标内的深度，沿用界面缩放和裁剪。 */
    private static void resetIconDepth() {
        GL11.glColorMask(false, false, false, false);
        GL11.glDepthFunc(GL11.GL_ALWAYS);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        // UiScaleFrame 的正交投影在局部 z = -1000 处到达远裁剪面。
        t.addVertex(0, 16, -999);
        t.addVertex(16, 16, -999);
        t.addVertex(16, 0, -999);
        t.addVertex(0, 0, -999);
        t.draw();
        GL11.glColorMask(true, true, true, true);
    }
}
