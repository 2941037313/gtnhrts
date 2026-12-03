package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.RenderHelper;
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
 * High-DPI TRM-UI &amp; Skija widget library rendered in 1:1 CSS virtual pixels.
 *
 * <p>Implements Turing-Mirror TRM-UI's signature visual grammar and smooth frame-independent motion:
 * <ul>
 *   <li>Layered flat surfaces ({@code --shell-bg}, {@code --workspace-bg}, {@code --group}, {@code --surface})
 *       with 2-tier radii ({@code --r = 14px}, {@code --rs = 8px}) — 100% identical on Vulkan and OpenGL;</li>
 *   <li>Horizontal {@link #drawSegmentControl} and {@link #drawTabs} with smoothly gliding active indicator thumbs;</li>
 *   <li>Top-layer portal {@link #drawDropdown} and {@link #openCustomPopover} with rotating chevron icons,
 *       auto above/below flipping, and smooth enter/exit scale + slide + fade animations;</li>
 *   <li>Smoothly sliding toggle switches ({@link #drawSwitch}) and crisp accessible Light/Dark tones.</li>
 * </ul></p>
 */
public final class LiquidWidgets {

    public static final class HitZone {
        public final int x, y, w, h;
        public final Runnable onLeftClick;
        public final Runnable onRightClick;

        public HitZone(int x, int y, int w, int h, Runnable onLeftClick, Runnable onRightClick) {
            this.x = x; this.y = y; this.w = w; this.h = h;
            this.onLeftClick = onLeftClick;
            this.onRightClick = onRightClick;
        }

        public boolean contains(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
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

    /** Independent wheel-scrollable rectangular region registered each frame (zero cross-panel collisions!). */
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
        public final String placeholder;
        public final int maxLen;
        public boolean password;
        public boolean allSelected;
        public int lastX, lastY, lastW, lastH;
        public boolean visibleThisFrame;
        public boolean blockedByModal;
        public Runnable onEnter;

        public TextInput(String id, String initial, String placeholder, int maxLen) {
            this.id = id;
            this.value = initial != null ? initial : "";
            this.placeholder = placeholder != null ? placeholder : "";
            this.maxLen = Math.max(8, maxLen);
        }

        public boolean contains(int mx, int my) {
            return visibleThisFrame && !blockedByModal
                    && mx >= lastX && mx < lastX + lastW && my >= lastY && my < lastY + lastH;
        }
    }

    /** Custom action item for rich TRM-UI Popover / Dropdown menus (supporting dividers and tones). */
    public static final class MenuOption {
        public final String label;
        public final String subLabel;
        public final RtsIcons.Icon icon;
        public final boolean selected;
        public final boolean dividerBefore;
        public final boolean danger;
        public final Runnable onSelect;

        public MenuOption(String label, String subLabel, RtsIcons.Icon icon, boolean selected,
                          boolean dividerBefore, boolean danger, Runnable onSelect) {
            this.label = label != null ? label : "";
            this.subLabel = subLabel != null ? subLabel : "";
            this.icon = icon;
            this.selected = selected;
            this.dividerBefore = dividerBefore;
            this.danger = danger;
            this.onSelect = onSelect;
        }

        public static MenuOption item(String label, boolean selected, Runnable onSelect) {
            return new MenuOption(label, "", null, selected, false, false, onSelect);
        }

        public static MenuOption action(String label, RtsIcons.Icon icon, boolean dividerBefore, Runnable onSelect) {
            return new MenuOption(label, "", icon, false, dividerBefore, false, onSelect);
        }
    }

    /** Sliding indicator geometry state for horizontal SegmentControl / Tabs. */
    private static final class SliderAnimState {
        double curX;
        double curW;
        boolean initialized;
    }

    /** Active or closing top-layer TRM-UI Dropdown / Popover state. */
    private static final class PopupState {
        String id;
        int anchorX, anchorY, anchorW, anchorH;
        int minWidth;
        boolean preferAbove;
        String title;
        String headerActionLabel;
        Runnable onHeaderAction;
        List<MenuOption> options = new ArrayList<>();
        boolean open;
        float progress; // 0 = closed, 1 = fully open
        // Computed panel bounds & scroll state on last rendered frame
        int popX, popY, popW, popH;
        int scrollPx;
        int maxScrollPx;
    }

    private static RenderItem itemRenderer;

    private final List<HitZone> hits = new ArrayList<>(128);
    private final List<HitZone> popupHits = new ArrayList<>(32);
    private final List<SliderZone> sliders = new ArrayList<>(16);
    private final List<ScrollZone> scrollZones = new ArrayList<>(16);
    private final Map<String, Integer> scrollOffsets = new HashMap<>();
    private final List<TextInput> inputs = new ArrayList<>(32);
    private String focusedInputId;
    private String draggingSliderId;

    // Modal click/scroll/input isolation watermarks (prevents clicking through Settings modal into underlying page!)
    private int modalHitStart = 0;
    private int modalSliderStart = 0;
    private int modalScrollStart = 0;
    // Horizontal clamping bounds for top-layer Popups/Dropdowns (keeps popups inside center shell, never over NEI!)
    private int popupClampMinX = 8;
    private int popupClampMaxX = Integer.MAX_VALUE;

    // TRM-UI Frame-independent Motion States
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
        popupHits.clear();
        sliders.clear();
        scrollZones.clear();
        modalHitStart = 0;
        modalSliderStart = 0;
        modalScrollStart = 0;
        popupClampMinX = 8;
        popupClampMaxX = Integer.MAX_VALUE;
        for (TextInput ti : inputs) {
            ti.visibleThisFrame = false;
            ti.blockedByModal = false;
        }

        // Advance active popup enter/exit animation smoothly (enter ~180ms, exit ~220ms)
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

    /** Restricts top-layer popups/dropdowns horizontally (e.g. inside center shell so they never overlap NEI docks). */
    public void setPopupHorizontalBounds(int minX, int maxX) {
        this.popupClampMinX = Math.max(8, minX);
        this.popupClampMaxX = Math.max(this.popupClampMinX + 180, maxX);
    }

    /**
     * Marks the start of an interactive modal overlay layer for this frame: suppresses all previously
     * registered underlying hits, sliders, scroll zones, and text inputs so clicks can never pass through a modal.
     */
    public void beginModalLayer() {
        modalHitStart = hits.size();
        modalSliderStart = sliders.size();
        modalScrollStart = scrollZones.size();
        for (TextInput ti : inputs) {
            ti.blockedByModal = true;
        }
    }

    public float dt() {
        return frameDt;
    }

    /** Critically damped exponential approach matching TRM-UI --ease-nav feel (zero overshoot). */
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
            if (existing.id.equals(id)) return existing;
        }
        TextInput ti = new TextInput(id, initial, placeholder, maxLen);
        inputs.add(ti);
        return ti;
    }

    public String getFocusedInputId() { return focusedInputId; }
    public void setFocusedInputId(String id) { this.focusedInputId = id; }
    public boolean hasFocusedInput() { return focusedInputId != null; }

    public boolean isPopupOpen() {
        return activePopup != null && activePopup.open;
    }

    public boolean isPopupOpen(String id) {
        return activePopup != null && activePopup.open && id != null && id.equals(activePopup.id);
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

    public void addHit(int x, int y, int w, int h, Runnable onLeft) {
        hits.add(new HitZone(x, y, w, h, onLeft, null));
    }

    public void addHit(int x, int y, int w, int h, Runnable onLeft, Runnable onRight) {
        hits.add(new HitZone(x, y, w, h, onLeft, onRight));
    }

    /** Registers a region-aware scrollable area for this frame and returns its clamped scroll offset. */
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

    public void setScrollOffset(String id, int offset) {
        scrollOffsets.put(id, Math.max(0, offset));
    }

    /** Routes a mouse wheel delta to active popup first, then whichever registered scroll region contains {@code (mx, my)}. */
    public boolean handleMouseWheel(int mx, int my, int wheelDelta) {
        if (wheelDelta == 0) return false;
        if (activePopup != null && activePopup.open
                && mx >= activePopup.popX && mx < activePopup.popX + activePopup.popW
                && my >= activePopup.popY && my < activePopup.popY + activePopup.popH) {
            if (activePopup.maxScrollPx > 0) {
                int deltaPx = wheelDelta > 0 ? -36 : 36;
                activePopup.scrollPx = Math.max(0, Math.min(activePopup.maxScrollPx, activePopup.scrollPx + deltaPx));
            }
            return true;
        }
        int step = wheelDelta > 0 ? -1 : 1;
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

    /** Draws a subtle 3.5px TRM-UI rounded scrollbar track &amp; thumb when {@code totalItems > visibleItems}. */
    public void drawThinScrollBar(int x, int y, int h, int scroll, int visibleItems, int totalItems) {
        if (totalItems <= visibleItems || h < 18 || visibleItems <= 0) return;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        LiquidGlassRenderer.drawRoundedRect(x, y, 3.5, h, 1.75, pal.trmHairline());
        double ratio = Math.min(1.0, (double) visibleItems / totalItems);
        double thumbH = Math.max(18.0, h * ratio);
        int maxSc = Math.max(1, totalItems - visibleItems);
        double frac = Math.max(0.0, Math.min(1.0, (double) scroll / maxSc));
        double thumbY = y + (h - thumbH) * frac;
        LiquidGlassRenderer.drawRoundedRect(x, thumbY, 3.5, thumbH, 1.75, RtsTheme.withAlpha(pal.muted, 0.72f));
    }

    public boolean handleMouseClicked(int mx, int my, int button) {
        // 1. Active floating TRM-UI Dropdown/Popover always receives priority!
        if (activePopup != null && activePopup.open) {
            boolean inPop = mx >= activePopup.popX && mx < activePopup.popX + activePopup.popW
                    && my >= activePopup.popY && my < activePopup.popY + activePopup.popH;
            if (inPop) {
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
            // Clicking on the trigger itself closes smoothly without immediately reopening
            boolean onTrigger = mx >= activePopup.anchorX && mx < activePopup.anchorX + activePopup.anchorW
                    && my >= activePopup.anchorY && my < activePopup.anchorY + activePopup.anchorH;
            activePopup.open = false;
            if (onTrigger && button == 0) {
                return true;
            }
            // Fall through if clicked outside so the user can directly interact with the page
        }

        for (TextInput ti : inputs) {
            if (ti.contains(mx, my)) {
                focusedInputId = ti.id;
                ti.allSelected = false;
                return true;
            }
        }
        for (TextInput ti : inputs) ti.allSelected = false;
        focusedInputId = null;

        if (button == 0) {
            for (int i = sliders.size() - 1; i >= modalSliderStart; i--) {
                SliderZone s = sliders.get(i);
                if (s.contains(mx, my)) {
                    draggingSliderId = s.id;
                    s.applyMouseX(mx);
                    return true;
                }
            }
        }
        for (int i = hits.size() - 1; i >= modalHitStart; i--) {
            HitZone hz = hits.get(i);
            if (hz.contains(mx, my)) {
                if (button == 1 && hz.onRightClick != null) { hz.onRightClick.run(); return true; }
                if (button == 0 && hz.onLeftClick != null) { hz.onLeftClick.run(); return true; }
            }
        }
        return false;
    }

    public void handleMouseDragged(int mx) {
        if (draggingSliderId == null) return;
        for (int i = sliders.size() - 1; i >= modalSliderStart; i--) {
            SliderZone s = sliders.get(i);
            if (s.id.equals(draggingSliderId)) { s.applyMouseX(mx); return; }
        }
    }

    public void handleMouseReleased() { draggingSliderId = null; }

    public boolean handleKeyTyped(char ch, int keyCode) {
        if (focusedInputId == null) return false;
        TextInput target = null;
        for (TextInput ti : inputs) {
            if (ti.id.equals(focusedInputId) && ti.visibleThisFrame && !ti.blockedByModal) { target = ti; break; }
        }
        if (target == null) { focusedInputId = null; return false; }
        if (keyCode == Keyboard.KEY_ESCAPE) {
            target.allSelected = false;
            focusedInputId = null;
            return true;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            target.allSelected = false;
            if (target.onEnter != null) target.onEnter.run();
            return true;
        }
        if (keyCode == Keyboard.KEY_BACK || keyCode == Keyboard.KEY_DELETE) {
            if (target.allSelected) {
                target.value = "";
                target.allSelected = false;
            } else if (!target.value.isEmpty()) {
                target.value = target.value.substring(0, target.value.length() - 1);
            }
            return true;
        }
        boolean ctrlDown = false;
        try { ctrlDown = GuiScreen.isCtrlKeyDown(); } catch (Throwable ignored) {}
        // Ctrl+A (Select All: keyCode KEY_A with Ctrl, OR ASCII SOH ch==1)
        if ((ctrlDown && keyCode == Keyboard.KEY_A) || ch == 1) {
            target.allSelected = !target.value.isEmpty();
            return true;
        }
        // Ctrl+C (Copy: keyCode KEY_C with Ctrl, OR ASCII ETX ch==3)
        if ((ctrlDown && keyCode == Keyboard.KEY_C) || ch == 3) {
            if (!target.password && !target.value.isEmpty()) {
                try { GuiScreen.setClipboardString(target.value); } catch (Throwable ignored) {}
            }
            return true;
        }
        // Ctrl+X (Cut: keyCode KEY_X with Ctrl, OR ASCII CAN ch==24)
        if ((ctrlDown && keyCode == Keyboard.KEY_X) || ch == 24) {
            if (!target.password && !target.value.isEmpty()) {
                try { GuiScreen.setClipboardString(target.value); } catch (Throwable ignored) {}
            }
            target.value = "";
            target.allSelected = false;
            return true;
        }
        // Ctrl+V (Paste: keyCode KEY_V with Ctrl, OR ASCII SYN ch==22 matching vanilla GuiTextField + lwjgl3ify!)
        if ((ctrlDown && keyCode == Keyboard.KEY_V) || ch == 22) {
            String clip = null;
            try { clip = GuiScreen.getClipboardString(); } catch (Throwable ignored) {}
            if (clip != null && !clip.isEmpty()) {
                String clean = clip.replace('\n', ' ').replace('\r', ' ');
                String base = target.allSelected ? "" : target.value;
                target.allSelected = false;
                String combined = base + clean;
                target.value = combined.length() > target.maxLen ? combined.substring(0, target.maxLen) : combined;
            }
            return true;
        }
        if (ch >= 32 && ch != 127) {
            if (target.allSelected) {
                target.value = "";
                target.allSelected = false;
            }
            if (target.value.length() < target.maxLen) target.value += ch;
            return true;
        }
        return true;
    }

    // =========================================================================
    //  Signature TRM-UI Interactive Controls (Horizontal Sliding & Dropdowns)
    // =========================================================================

    /**
     * TRM-UI Horizontal {@code SegmentControl} with a smoothly gliding elevated pill thumb.
     */
    public void drawSegmentControl(String id, int x, int y, int w, int h,
                                   String[] labels, RtsIcons.Icon[] icons, int selectedIdx,
                                   int mx, int my, final IntConsumer onSelect) {
        if (labels == null || labels.length == 0) return;
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
        int n = labels.length;
        int safeIdx = Math.max(0, Math.min(n - 1, selectedIdx));

        // Recessed pill track (--rail / subtle translucent track on trueGlass)
        double trackRad = 10.0;
        int trackBg = theme.trueGlass
                ? RtsTheme.withAlpha(pal.bg, 0.34f)
                : pal.trmSegTrack();
        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, trackRad, trackBg, trackBg,
                pal.trmHairline(), 1.0f, 0f, 0f, 0f, 0f, -1f);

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
        if (!anim.initialized) {
            anim.curX = targetX;
            anim.curW = targetW;
            anim.initialized = true;
        } else {
            anim.curX = approach(anim.curX, targetX, 18.0);
            anim.curW = approach(anim.curW, targetW, 18.0);
        }

        // Hover preview tint for hovered unselected segments
        double thumbH = Math.max(12.0, h - pad * 2.0);
        double thumbY = y + pad;
        for (int i = 0; i < n; i++) {
            double sx = x + pad + i * segW;
            boolean hov = mx >= sx && mx < sx + segW && my >= y && my < y + h;
            if (hov && i != safeIdx) {
                LiquidGlassRenderer.drawRoundedRect(sx + 1.0, thumbY, segW - 2.0, thumbH, 7.0, pal.trmInkHover());
            }
        }

        // Gliding elevated TRM-UI thumb (--seg-thumb + subtle glass top inner rim)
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

        // Segment labels & icons
        RtsTrueTypeFont fActive = RtsTrueTypeFont.bold(12.0f);
        RtsTrueTypeFont fIdle = RtsTrueTypeFont.regular(12.0f);
        for (int i = 0; i < n; i++) {
            final int idx = i;
            double sx = x + pad + i * segW;
            boolean active = i == safeIdx;
            boolean hov = mx >= sx && mx < sx + segW && my >= y && my < y + h;
            int fg = active ? pal.ink : (hov ? pal.ink : pal.muted);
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
     * TRM-UI Horizontal {@code Tabs} bar with baseline hairline and smoothly gliding {@code --accent} underline.
     */
    public void drawTabs(String id, int x, int y, int w, int h,
                         String[] labels, int selectedIdx, int mx, int my, final IntConsumer onSelect) {
        if (labels == null || labels.length == 0) return;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        int n = labels.length;
        int safeIdx = Math.max(0, Math.min(n - 1, selectedIdx));

        // Subtle baseline across full width
        LiquidGlassRenderer.drawRoundedRect(x, y + h - 1.0, w, 1.0, 0.5, pal.trmHairline());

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
        // Shrink proportionally if wider than available container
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

        // Gliding accent bar animation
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
            if (hov && !active) {
                LiquidGlassRenderer.drawRoundedRect(tx, y + 2, tw, h - 6, 7.0, pal.trmInkHover());
            }
            RtsTrueTypeFont font = active ? fActive : fIdle;
            int fg = active ? pal.ink : (hov ? pal.ink : pal.muted);
            String trimmed = font.trim(labels[i] != null ? labels[i] : "", (float) Math.max(12.0, tw - 8.0));
            font.drawCentered(trimmed, tx + tw * 0.5, y + (h - 3 - font.height()) * 0.5, fg);

            addHit((int) Math.floor(tx), y, (int) Math.ceil(tw), h, new Runnable() {
                @Override
                public void run() {
                    if (onSelect != null) onSelect.accept(idx);
                }
            });
        }

        // Crisp sliding accent bar at bottom edge
        LiquidGlassRenderer.drawRoundedRect(anim.curX, y + h - 2.5, anim.curW, 2.5, 1.25, pal.accent);
    }

    /**
     * TRM-UI Animated {@code Dropdown} select control with smoothly rotating chevron &amp; portal popup list.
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
     * TRM-UI Menu / Popover trigger button (used by Header Theme Dropdown, AI Provider Preset Dropdown,
     * Bottom Queue Popover, etc.) with smoothly rotating chevron and animated enter/exit popup.
     */
    public void drawMenuTrigger(final String id, final int x, final int y, final int w, final int h,
                                RtsIcons.Icon leadingIcon, String label, boolean primaryStyle,
                                boolean preferAbove, boolean quiet,
                                final String popoverTitle, final String headerActionLabel, final Runnable onHeaderAction,
                                final List<MenuOption> options, int mx, int my, Runnable onRightClick) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
        boolean open = isPopupOpen(id);
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;

        // Smooth chevron rotation 0..180 deg
        float targetRot = open ? 1.0f : 0.0f;
        float curRot = chevronAnims.getOrDefault(id, targetRot);
        curRot = approachF(curRot, targetRot, 18.0f);
        chevronAnims.put(id, curRot);

        // Keep anchor & options fresh while popup is open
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

        int bg, border, fg;
        float bw = 1.0f;
        if (primaryStyle) {
            bg = hover || open ? pal.accentHover : pal.accent;
            border = 0;
            bw = 0f;
            fg = pal.onAccent();
        } else if (quiet) {
            bg = (open || hover) ? pal.trmInkHover() : 0;
            border = 0;
            bw = 0f;
            fg = open ? pal.trmAccentText() : pal.ink;
        } else {
            bg = open ? pal.trmAccentSoft()
                    : (hover ? pal.trmInkHover() : (theme.trueGlass ? RtsTheme.withAlpha(pal.surface, 0.28f) : 0));
            border = open ? pal.accent : (hover ? pal.trmFocusLine() : pal.trmLine());
            fg = open ? pal.trmAccentText() : pal.ink;
        }

        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, 8.0, bg, bg, border, bw, 0f, 0f, 0f, 0f, -1f);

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

        // Smoothly rotating TRM-UI chevron (points up when preferAbove & closed, rotates 180° when open!)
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
     * Renders the active/closing TRM-UI floating Dropdown or Popover above all window surfaces with
     * smooth scale, vertical slide, and fade animations. Must be invoked at the end of {@code drawScreen}.
     */
    public void renderPopups(int vw, int vh, int mx, int my) {
        if (activePopup == null || activePopup.progress <= 0.004f) return;

        final PopupState ps = activePopup;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fItem = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fItemBold = RtsTrueTypeFont.bold(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);

        boolean hasHeader = ps.title != null && !ps.title.isEmpty();
        int pad = 6;
        int headerH = hasHeader ? 34 : 0;

        // Compute natural popup width & height
        int contentW = Math.max(ps.minWidth, ps.anchorW);
        int listH = 0;
        for (MenuOption opt : ps.options) {
            if (opt.dividerBefore) listH += 9;
            int rowH = opt.subLabel.isEmpty() ? 30 : 42;
            listH += rowH;
            double labelW = fItemBold.width(opt.label) + (opt.icon != null ? 24 : 0) + 42;
            if (labelW > contentW) contentW = (int) Math.ceil(labelW);
        }
        if (ps.options.isEmpty()) listH = 38;

        int clampMinX = Math.max(8, popupClampMinX);
        int clampMaxX = Math.min(vw - 8, popupClampMaxX);
        int maxPopW = Math.min(360, Math.max(168, clampMaxX - clampMinX));
        int popW = Math.max(168, Math.min(maxPopW, contentW));
        int maxPopH = Math.min(320, vh - 24);
        int popH = Math.min(maxPopH, headerH + listH + pad * 2);

        int gap = 6;
        boolean openUp = ps.preferAbove || (ps.anchorY + ps.anchorH + gap + popH > vh - 8 && ps.anchorY - gap - popH >= 8);
        int px = ps.anchorX;
        if (px + popW > clampMaxX) px = clampMaxX - popW;
        if (px < clampMinX) px = clampMinX;
        int py = openUp ? (ps.anchorY - gap - popH) : (ps.anchorY + ps.anchorH + gap);
        py = Math.max(8, Math.min(vh - popH - 8, py));

        int listViewportH = Math.max(24, popH - pad * 2 - headerH);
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
        int surf = pal.trmSurface();
        LiquidGlassRenderer.drawSdfPanel(px, py, popW, popH, 12.0,
                surf, surf, pal.trmHairline(), 1.0f,
                pal.dark ? 0.62f : 0.24f, 26.0f, 10.0f, 0f, -1f);

        int cy = py + pad;
        if (hasHeader) {
            fItemBold.draw(fItemBold.trim(ps.title, popW - 96), px + 12, cy + 7, pal.ink);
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
            fSub.drawCentered("暂无条目", px + popW * 0.5, cy + 12, pal.muted);
            return;
        }

        int listTop = cy;
        int maxY = py + popH - pad;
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
                int rowH = opt.subLabel.isEmpty() ? 30 : 42;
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

                    double tx = rx + 10.0;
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
                        fSub.draw(fSub.trim(opt.subLabel, (float) textMaxW), tx, itemY + 23.0, pal.muted);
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
            drawThinScrollBar(px + popW - 7, listTop + 2, listViewportH - 4,
                    ps.scrollPx, listViewportH, listViewportH + ps.maxScrollPx);
        }
    }

    // =========================================================================
    //  Core TRM-UI Primitives (Flat Layered Surfaces, Crisp Hairlines)
    // =========================================================================

    /** TRM-UI Card / Group surface (r=14px --r, --group fill + 1px --hairline). */
    public void drawCard(int x, int y, int w, int h, boolean accentHero) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
        if (theme.trueGlass) {
            float washed = RtsTheme.mpInteriorFactor(RtsConfig.uiGlassTintStrength);
            float alpha = Math.min(0.42f, washed + (accentHero ? 0.07f : 0.025f));
            int fill = accentHero ? RtsTheme.blendColor(pal.surface, pal.accent, 0.20f) : pal.surface;
            int border = accentHero ? RtsTheme.withAlpha(pal.accent, 0.52f) : RtsTheme.withAlpha(0xFFFFFFFF, 0.16f);
            LiquidGlassRenderer.drawSdfPanel(x, y, w, h, 14.0,
                    RtsTheme.withAlpha(fill, alpha), RtsTheme.withAlpha(fill, alpha),
                    border, 0.9f, 0f, 0f, 0f, 0f, -1f);
            return;
        }
        int fill = accentHero
                ? RtsTheme.blendColor(pal.trmGroupBg(), pal.accent, pal.dark ? 0.10f : 0.06f)
                : pal.trmGroupBg();
        int border = accentHero
                ? RtsTheme.withAlpha(pal.accent, pal.dark ? 0.44f : 0.36f)
                : pal.trmHairline();
        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, 14.0,
                fill, fill, border, 1.0f, 0f, 0f, 0f, 0f, -1f);
    }

    /** TRM-UI Row item inside a card or list (r=8px --rs, subtle inset surface). */
    public void drawRow(int x, int y, int w, int h, boolean selected, boolean hovered) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
        int bg, border;
        if (selected) {
            bg = pal.trmAccentSoft();
            border = RtsTheme.withAlpha(pal.accent, 0.52f);
        } else if (hovered) {
            bg = theme.trueGlass
                    ? RtsTheme.withAlpha(pal.hover, 0.30f)
                    : RtsTheme.blendColor(pal.trmWorkspaceBg(), pal.ink, pal.dark ? 0.07f : 0.045f);
            border = pal.trmFocusLine();
        } else {
            bg = theme.trueGlass
                    ? RtsTheme.withAlpha(pal.surface, 0.22f)
                    : pal.trmWorkspaceBg();
            border = pal.trmHairline();
        }
        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, 8.0, bg, bg, border, 0.9f, 0f, 0f, 0f, 0f, -1f);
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

    /** TRM-UI Button (r=8px --rs; clean flat fills & hairline outlines, zero glossy gradients). */
    public boolean drawIconTextButton(int x, int y, int w, int h, RtsIcons.Icon icon, String label, String variant,
                                      int mx, int my, Runnable onLeft, Runnable onRight) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;
        boolean circularIcon = (icon != null && (label == null || label.isEmpty()) && w == h && w >= 36);
        double rad = circularIcon ? (h * 0.5) : 8.0;

        int bgCol, borderCol, textCol;
        float bw = 1.0f;
        float shadowA = 0f;

        if ("primary".equals(variant)) {
            bgCol = hover ? pal.accentHover : pal.accent;
            borderCol = 0;
            bw = 0f;
            textCol = pal.onAccent();
            shadowA = hover ? (pal.dark ? 0.24f : 0.14f) : 0f;
        } else if ("on".equals(variant)) {
            bgCol = hover ? RtsTheme.withAlpha(pal.accent, pal.dark ? 0.24f : 0.18f) : pal.trmAccentSoft();
            borderCol = RtsTheme.withAlpha(pal.accent, 0.56f);
            textCol = pal.trmAccentText();
        } else if ("danger".equals(variant)) {
            bgCol = hover ? pal.trmDangerFill() : pal.trmDangerSoft();
            borderCol = hover ? 0 : RtsTheme.withAlpha(0xFFD0533F, 0.44f);
            bw = hover ? 0f : 1.0f;
            textCol = hover ? 0xFFFFFFFF : pal.trmDanger();
        } else if ("text".equals(variant)) {
            bgCol = hover ? pal.trmInkHover() : 0;
            borderCol = 0;
            bw = 0f;
            textCol = hover ? pal.ink : pal.muted;
        } else {
            // TRM-UI default ghost/outline button
            bgCol = hover
                    ? (theme.trueGlass ? RtsTheme.withAlpha(pal.hover, 0.34f) : pal.trmInkHover())
                    : (theme.trueGlass ? RtsTheme.withAlpha(pal.surface, 0.22f) : 0);
            borderCol = hover ? pal.trmFocusLine() : pal.trmLine();
            textCol = pal.ink;
        }

        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, rad, bgCol, bgCol, borderCol, bw, shadowA, 8.0f, 2.0f, 0f, -1f);

        String safeLbl = label != null ? label : "";
        RtsTrueTypeFont font = ("primary".equals(variant) || "on".equals(variant))
                ? RtsTrueTypeFont.bold(12.5f) : RtsTrueTypeFont.regular(12.5f);
        double icoSize = Math.min(14.0, h * 0.45);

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

    /** Animated TRM-UI Switch (36×20px, smoothly gliding thumb &amp; blended track color). */
    public void drawSwitch(int x, int y, boolean on, Runnable onToggle) {
        drawSwitch("sw@" + x + ":" + y, x, y, on, onToggle);
    }

    public void drawSwitch(String id, int x, int y, boolean on, Runnable onToggle) {
        int w = 36, h = 20;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        float target = on ? 1.0f : 0.0f;
        float cur = switchAnims.getOrDefault(id, target);
        cur = approachF(cur, target, 20.0f);
        switchAnims.put(id, cur);

        int offTrack = pal.dark ? RtsTheme.blendColor(pal.bg, pal.ink, 0.22f) : RtsTheme.blendColor(pal.bg, pal.ink, 0.22f);
        int trackCol = RtsTheme.blendColor(offTrack, pal.accent, cur);
        LiquidGlassRenderer.drawRoundedRect(x, y, w, h, h * 0.5, trackCol);

        double knobD = 16.0;
        double kx = x + 2.0 + (w - knobD - 4.0) * cur;
        double ky = y + (h - knobD) * 0.5;
        int knobFill = pal.dark ? 0xFFF4F7FB : 0xFFFFFFFF;
        LiquidGlassRenderer.drawSdfPanel(kx, ky, knobD, knobD, knobD * 0.5,
                knobFill, knobFill, RtsTheme.withAlpha(0xFF000000, 0.10f), 0.5f,
                0.22f, 4.0f, 1.0f, 0f, -1f);
        if (onToggle != null) {
            addHit(x - 4, y - 4, w + 8, h + 8, onToggle);
        }
    }

    /** Crisp TRM-UI Slider. */
    public void drawSlider(String id, int x, int y, int w, double min, double max, double value, DoubleConsumer onChange) {
        int h = 16;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        double frac = Math.max(0.0, Math.min(1.0, (value - min) / Math.max(1e-6, max - min)));
        int trackY = y + 6;
        int trackBg = pal.dark ? RtsTheme.blendColor(pal.bg, pal.ink, 0.16f) : RtsTheme.blendColor(pal.bg, pal.ink, 0.18f);
        LiquidGlassRenderer.drawRoundedRect(x, trackY, w, 4.0, 2.0, trackBg);

        double knobD = 14.0;
        double kx = x + (w - knobD) * frac;
        double fillW = Math.max(4.0, (kx + knobD * 0.5) - x);
        LiquidGlassRenderer.drawRoundedRect(x, trackY, fillW, 4.0, 2.0, pal.accent);

        int knobCol = pal.dark ? 0xFFEAF0F7 : 0xFFFFFFFF;
        LiquidGlassRenderer.drawSdfPanel(kx, y + 1, knobD, knobD, knobD * 0.5,
                knobCol, knobCol, RtsTheme.withAlpha(pal.accent, 0.85f), 1.4f,
                pal.dark ? 0.34f : 0.18f, 5.0f, 1.5f, 0f, -1f);
        if (onChange != null) {
            sliders.add(new SliderZone(id, x, y, w, h, min, max, onChange));
        }
    }

    public void drawTextInput(FontRenderer ignoredFr, TextInput input, int x, int y, int w, int h) {
        drawTextInputWithIcon(input, x, y, w, h, null);
    }

    /** Crisp TRM-UI TextInput (r=8px --rs, hairline stroke brightening on focus, tail-scrolling &amp; masking). */
    public void drawTextInputWithIcon(TextInput input, int x, int y, int w, int h, RtsIcons.Icon leadingIcon) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
        input.lastX = x; input.lastY = y; input.lastW = w; input.lastH = h;
        input.visibleThisFrame = true;
        input.blockedByModal = false;
        boolean focused = input.id.equals(focusedInputId);

        int bg = theme.trueGlass
                ? RtsTheme.withAlpha(pal.input, focused ? 0.34f : 0.22f)
                : pal.trmWorkspaceBg();
        int border = focused ? pal.accent : pal.trmLine();
        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, 8.0, bg, bg, border, focused ? 1.35f : 1.0f, 0f, 0f, 0f, 0f, -1f);

        double textX = x + 11.0;
        if (leadingIcon != null) {
            RtsIcons.draw(leadingIcon, x + 16.0, y + h * 0.5, 13.0, focused ? pal.trmAccentText() : pal.muted);
            textX = x + 28.0;
        }

        RtsTrueTypeFont font = RtsTrueTypeFont.regular(12.5f);
        boolean empty = input.value.isEmpty();
        double availW = Math.max(16.0, x + w - textX - 11.0);
        String rawShown;
        if (empty) {
            rawShown = input.placeholder;
        } else if (input.password) {
            StringBuilder sb = new StringBuilder(input.value.length());
            for (int i = 0; i < input.value.length(); i++) sb.append('•');
            rawShown = sb.toString();
        } else {
            rawShown = input.value;
        }
        int col = empty ? pal.muted : pal.ink;
        String shown;
        if (!empty && focused) {
            // Tail-scroll when focused so the end of a long URL/key/prompt and caret stay visible!
            shown = rawShown;
            double maxTailW = Math.max(12.0, availW - 4.0);
            while (shown.length() > 1 && font.width(shown) > maxTailW) {
                shown = shown.substring(1);
            }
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

        if (focused && ((System.currentTimeMillis() / 520L) % 2L == 0L)) {
            double cx = textX + (empty ? 0.0 : font.width(shown)) + 1.5;
            if (cx < x + w - 6.0) {
                LiquidGlassRenderer.drawRoundedRect(cx, y + 7.0, 1.5, h - 14.0, 0.75, pal.accent);
            }
        }
    }

    /** Crisp TRM-UI Chip (r=8px --rs, 100% legible contrast in both Light and Dark themes). */
    public int drawChip(FontRenderer ignoredFr, int x, int y, String label, String tone) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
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
        LiquidGlassRenderer.drawRoundedRect(x, y, w, h, 7.0, bg);
        font.drawCentered(label, x + w * 0.5, y + (h - font.height()) * 0.5, fg);
        return w;
    }

    public int drawVoltageBadge(FontRenderer ignoredFr, int x, int y, int tierIdx) {
        int idx = Math.max(0, Math.min(RtsTheme.GT_TIER_NAMES.length - 1, tierIdx));
        String name = RtsTheme.GT_TIER_NAMES[idx];
        RtsTrueTypeFont font = RtsTrueTypeFont.mono(10.5f, true);
        int w = (int) Math.ceil(font.width(name)) + 14;
        int h = 20;
        LiquidGlassRenderer.drawRoundedRect(x, y, w, h, 6.0, RtsTheme.GT_TIER_BG[idx]);
        font.drawCentered(name, x + w * 0.5, y + (h - font.height()) * 0.5, RtsTheme.GT_TIER_FG[idx]);
        return w;
    }

    public void drawProgressBar(int x, int y, int w, int h, double ratio01, int fillArgb) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        double f = Math.max(0.0, Math.min(1.0, ratio01));
        LiquidGlassRenderer.drawRoundedRect(x, y, w, h, h * 0.5, pal.trmHairline());
        if (f > 0.005) {
            LiquidGlassRenderer.drawRoundedRect(x, y, Math.max(h, w * f), h, h * 0.5, fillArgb);
        }
    }

    /** Renders a real Minecraft ItemStack scaled cleanly into Hi-DPI virtual space (24x24). */
    public static void drawItemStack(Minecraft mc, FontRenderer fr, ItemStack stack, int x, int y) {
        if (mc == null || stack == null || stack.getItem() == null) return;
        if (UiScaleFrame.deferItemStack(mc, fr, stack, x, y)) {
            return;
        }
        GL11.glPushMatrix();
        GL11.glTranslatef(x, y, 0.0f);
        GL11.glScalef(1.5f, 1.5f, 1.0f);
        GL11.glEnable(GL12.GL_RESCALE_NORMAL);
        RenderHelper.enableGUIStandardItemLighting();
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        try {
            if (itemRenderer == null) itemRenderer = new RenderItem();
            itemRenderer.renderItemAndEffectIntoGUI(fr, mc.getTextureManager(), stack, 0, 0);
        } catch (Throwable ignored) {}
        RenderHelper.disableStandardItemLighting();
        GL11.glDisable(GL12.GL_RESCALE_NORMAL);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glPopMatrix();
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }
}
