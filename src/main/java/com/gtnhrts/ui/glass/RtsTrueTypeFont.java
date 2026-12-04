package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * High-DPI 2x oversampled TrueType glyph atlas rendered with JDK Java2D and uploaded incrementally via
 * {@code GL11.glTexSubImage2D} dirty rectangles (100% OpenGL &amp; Angelica Vulkan {@code SDL_GPU} native,
 * zero Skija/JNI dependencies, zero 16MB per-upload heap churn, full CJK + Latin + Monospace support).
 */
public final class RtsTrueTypeFont {

    private static final int ATLAS_SIZE = 1024;
    private static final int PAD = 3;
    private static final float OVERSAMPLE = 2.0f;

    private static final Object FAMILY_LOCK = new Object();
    private static volatile Set<String> cachedFamilies;
    private static volatile String primaryFamily;
    private static volatile String monoFamily;

    private static final ConcurrentHashMap<String, RtsTrueTypeFont> CACHE = new ConcurrentHashMap<>(32);

    public static RtsTrueTypeFont regular(float cssSize) {
        return get(primaryFamily(), Font.PLAIN, cssSize);
    }

    public static RtsTrueTypeFont bold(float cssSize) {
        return get(primaryFamily(), Font.BOLD, cssSize);
    }

    public static RtsTrueTypeFont mono(float cssSize, boolean bold) {
        return get(monoFamily(), bold ? Font.BOLD : Font.PLAIN, cssSize);
    }

    /** Pure-CPU background warm-up for system font family discovery (eliminates AWT FontManager stall on frame 0). */
    public static void prewarmFontFamilies() {
        ensureFamiliesResolved();
    }

    private static void ensureFamiliesResolved() {
        if (primaryFamily != null && monoFamily != null) return;
        synchronized (FAMILY_LOCK) {
            if (primaryFamily != null && monoFamily != null) return;
            Set<String> avail = availableFamiliesLocked();
            String[] primaryPrefs = {
                    "Microsoft YaHei UI", "PingFang SC", "Noto Sans CJK SC",
                    "Microsoft YaHei", "Source Han Sans SC", "Segoe UI", "SansSerif"
            };
            String chosenPrimary = Font.SANS_SERIF;
            for (String p : primaryPrefs) {
                if (avail.contains(p)) {
                    chosenPrimary = p;
                    break;
                }
            }
            String[] monoPrefs = {
                    "JetBrains Mono", "Cascadia Code", "Consolas", "SF Mono",
                    "Microsoft YaHei UI", Font.MONOSPACED
            };
            String chosenMono = chosenPrimary;
            for (String p : monoPrefs) {
                if (avail.contains(p)) {
                    chosenMono = p;
                    break;
                }
            }
            primaryFamily = chosenPrimary;
            monoFamily = chosenMono;
        }
    }

    private static String primaryFamily() {
        String cached = primaryFamily;
        if (cached != null) return cached;
        ensureFamiliesResolved();
        return primaryFamily;
    }

    private static String monoFamily() {
        String cached = monoFamily;
        if (cached != null) return cached;
        ensureFamiliesResolved();
        return monoFamily;
    }

    private static Set<String> availableFamiliesLocked() {
        Set<String> existing = cachedFamilies;
        if (existing != null) return existing;
        Set<String> set = new HashSet<>();
        try {
            String[] names = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
            if (names != null) {
                Collections.addAll(set, names);
            }
        } catch (Throwable ignored) {
        }
        Set<String> immutable = Collections.unmodifiableSet(set);
        cachedFamilies = immutable;
        return immutable;
    }

    private static RtsTrueTypeFont get(String family, int style, float cssSize) {
        int sizeKey = Math.max(8, Math.round(cssSize * 2.0f));
        String key = family + "|" + style + "|" + sizeKey;
        RtsTrueTypeFont inst = CACHE.get(key);
        if (inst == null) {
            RtsTrueTypeFont created = new RtsTrueTypeFont(family, style, sizeKey * 0.5f);
            RtsTrueTypeFont prev = CACHE.putIfAbsent(key, created);
            inst = prev != null ? prev : created;
        }
        return inst;
    }

    private static final class Glyph {
        final int pageIdx;
        final float u0, v0, u1, v1;
        final float w, h;
        final float advance;
        final float drawXOff;

        Glyph(int pageIdx, float u0, float v0, float u1, float v1,
              float w, float h, float advance, float drawXOff) {
            this.pageIdx = pageIdx;
            this.u0 = u0; this.v0 = v0; this.u1 = u1; this.v1 = v1;
            this.w = w; this.h = h; this.advance = advance; this.drawXOff = drawXOff;
        }
    }

    private static final class AtlasPage {
        final BufferedImage img;
        final Graphics2D g;
        int texId = 0; // Render-thread only
        int cursorX = PAD;
        int cursorY = PAD;
        int rowHeight = 0;
        // Dirty rect [dirtyMinX..dirtyMaxX) x [dirtyMinY..dirtyMaxY), guarded by parent rasterLock
        volatile boolean dirty = false;
        int dirtyMinX = ATLAS_SIZE;
        int dirtyMinY = ATLAS_SIZE;
        int dirtyMaxX = 0;
        int dirtyMaxY = 0;

        AtlasPage() {
            this.img = new BufferedImage(ATLAS_SIZE, ATLAS_SIZE, BufferedImage.TYPE_INT_ARGB);
            this.g = img.createGraphics();
            this.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            this.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            this.g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            this.g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            this.g.setColor(Color.WHITE);
        }

        void markDirtyLocked(int gx, int gy, int drawW, int drawH) {
            // Expand by 1px inside PAD=3 so GL_LINEAR neighbors are always uploaded as transparent white (0x00FFFFFF)
            int x0 = Math.max(0, gx - 1);
            int y0 = Math.max(0, gy - 1);
            int x1 = Math.min(ATLAS_SIZE, gx + drawW + 1);
            int y1 = Math.min(ATLAS_SIZE, gy + drawH + 1);
            if (x0 < dirtyMinX) dirtyMinX = x0;
            if (y0 < dirtyMinY) dirtyMinY = y0;
            if (x1 > dirtyMaxX) dirtyMaxX = x1;
            if (y1 > dirtyMaxY) dirtyMaxY = y1;
            dirty = true;
        }
    }

    private final String family;
    private final int style;
    private final float cssSize;
    private final Object rasterLock = new Object();

    private volatile boolean initialized;
    private Font awtFont;
    private Font fallbackCjkFont;
    private Font fallbackSymbolFont;
    private Font fallbackSansFont;
    private volatile float lineHeight;
    private int ascentPx;
    private int cellHeightPx;
    private final CopyOnWriteArrayList<AtlasPage> pages = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<Character, Glyph> glyphs = new ConcurrentHashMap<>(256);
    private final ConcurrentHashMap<String, Float> widthCache = new ConcurrentHashMap<>(256);

    private RtsTrueTypeFont(String family, int style, float cssSize) {
        this.family = family;
        this.style = style;
        this.cssSize = cssSize;
        this.lineHeight = cssSize * 1.32f;
    }

    private void ensureInitialized() {
        if (initialized) return;
        synchronized (rasterLock) {
            if (initialized) return;
            int px = Math.max(16, Math.round(cssSize * OVERSAMPLE));
            this.awtFont = new Font(family, style, px);
            this.fallbackCjkFont = new Font(primaryFamily(), style, px);
            this.fallbackSymbolFont = new Font("Segoe UI Symbol", style, px);
            this.fallbackSansFont = new Font(Font.SANS_SERIF, style, px);
            AtlasPage first = new AtlasPage();
            first.g.setFont(this.awtFont);
            FontMetrics fm = first.g.getFontMetrics();
            this.ascentPx = Math.max(2, fm.getAscent());
            this.cellHeightPx = Math.max(px + 6, fm.getHeight() + 4);
            this.lineHeight = this.cellHeightPx / OVERSAMPLE;
            pages.add(first);
            initialized = true;
        }
    }

    /**
     * Pure-CPU background pre-rasterization of all characters in {@code chars} into this font's CPU atlas pages.
     * Never touches OpenGL; thread-safe with concurrent render-thread reads/uploads.
     *
     * @return count of newly rasterized glyphs
     */
    public int prewarmChars(String chars) {
        if (chars == null || chars.isEmpty()) return 0;
        ensureInitialized();
        int newlyRasterized = 0;
        int len = chars.length();
        for (int i = 0; i < len; i++) {
            char c = chars.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') continue;
            if (!glyphs.containsKey(c)) {
                ensureGlyph(c);
                newlyRasterized++;
            }
        }
        return newlyRasterized;
    }

    /** True if any cached font has CPU-rasterized dirty atlas regions waiting for render-thread GL upload. */
    public static boolean hasPendingGpuUploads() {
        for (RtsTrueTypeFont f : CACHE.values()) {
            for (AtlasPage p : f.pages) {
                if (p.dirty) return true;
            }
        }
        return false;
    }

    /**
     * Render-thread only: uploads dirty atlas sub-rectangles across cached fonts until {@code deadlineNs} is reached.
     *
     * @return number of dirty atlas pages flushed to GPU during this frame slice
     */
    public static int uploadPendingBudgeted(long deadlineNs) {
        int uploaded = 0;
        for (RtsTrueTypeFont f : CACHE.values()) {
            for (AtlasPage p : f.pages) {
                if (!p.dirty) continue;
                if (uploaded > 0 && System.nanoTime() >= deadlineNs) {
                    return uploaded;
                }
                if (f.flushDirtyPage(p)) {
                    uploaded++;
                }
            }
        }
        return uploaded;
    }

    /** Headless-safe inspection helper for unit tests: returns {@code [x, y, w, h]} of page 0's pending dirty rect. */
    public static int[] getPage0DirtyRectForTest(RtsTrueTypeFont font) {
        if (font == null) return new int[] { 0, 0, 0, 0 };
        synchronized (font.rasterLock) {
            if (font.pages.isEmpty()) return new int[] { 0, 0, 0, 0 };
            AtlasPage p = font.pages.get(0);
            if (!p.dirty || p.dirtyMaxX <= p.dirtyMinX || p.dirtyMaxY <= p.dirtyMinY) {
                return new int[] { 0, 0, 0, 0 };
            }
            return new int[] { p.dirtyMinX, p.dirtyMinY, p.dirtyMaxX - p.dirtyMinX, p.dirtyMaxY - p.dirtyMinY };
        }
    }

    public static int getCachedGlyphCountForTest(RtsTrueTypeFont font) {
        return font == null ? 0 : font.glyphs.size();
    }

    public float height() {
        ensureInitialized();
        return lineHeight;
    }

    public float width(String text) {
        if (text == null || text.isEmpty()) return 0f;
        Float cached = widthCache.get(text);
        if (cached != null) return cached;

        ensureInitialized();
        float w = 0f;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') continue;
            w += ensureGlyph(c).advance;
        }
        if (widthCache.size() > 2048) widthCache.clear();
        widthCache.put(text, w);
        return w;
    }

    public String trim(String text, float maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 4f) return "";
        if (width(text) <= maxWidth) return text;
        float ellipsisW = ensureGlyph('…').advance;
        float limit = maxWidth - ellipsisW;
        if (limit <= 0f) return "";

        float acc = 0f;
        int lo = 0;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            float adv = (c == '\n' || c == '\r') ? 0f : ensureGlyph(c).advance;
            if (acc + adv > limit) break;
            acc += adv;
            lo = i + 1;
        }
        return lo <= 0 ? "" : text.substring(0, lo) + "…";
    }

    /** Wraps text across up to {@code maxLines} lines fitting within {@code maxWidth} CSS px (handles CJK &amp; newlines). */
    public List<String> wrap(String text, float maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty() || maxWidth <= 8f || maxLines <= 0) {
            return lines;
        }
        ensureInitialized();
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] paragraphs = normalized.split("\n", -1);
        for (int p = 0; p < paragraphs.length && lines.size() < maxLines; p++) {
            String para = paragraphs[p];
            if (para.isEmpty()) {
                lines.add("");
                continue;
            }
            int idx = 0;
            int paraLen = para.length();
            while (idx < paraLen && lines.size() < maxLines) {
                boolean lastAllowed = (lines.size() == maxLines - 1);
                String rem = para.substring(idx);
                if (width(rem) <= maxWidth) {
                    lines.add(rem);
                    break;
                }
                if (lastAllowed) {
                    lines.add(trim(rem, maxWidth));
                    return lines;
                }
                float acc = 0f;
                int split = 0;
                for (int i = 0; i < rem.length(); i++) {
                    float adv = ensureGlyph(rem.charAt(i)).advance;
                    if (acc + adv > maxWidth) break;
                    acc += adv;
                    split = i + 1;
                }
                if (split < 1) split = 1;
                // Prefer breaking at ASCII whitespace if splitting inside an ASCII word
                if (split < rem.length() && rem.charAt(split) < 128 && !Character.isWhitespace(rem.charAt(split))) {
                    int back = split;
                    while (back > 1 && rem.charAt(back - 1) < 128 && !Character.isWhitespace(rem.charAt(back - 1))) {
                        back--;
                    }
                    if (back > 1 && Character.isWhitespace(rem.charAt(back - 1))) {
                        split = back;
                    }
                }
                lines.add(rem.substring(0, split).replaceAll("\\s+$", ""));
                idx += split;
                while (idx < paraLen && para.charAt(idx) == ' ') idx++;
            }
        }
        return lines;
    }

    private static boolean needsGlassAutoShadow(int argb) {
        if (!RtsTheme.active().trueGlass) return false;
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return (0.299 * r + 0.587 * g + 0.114 * b) >= 142.0;
    }

    public void draw(String text, double x, double y, int argb) {
        if (needsGlassAutoShadow(argb)) {
            int a = (argb >>> 24) & 0xFF;
            if (a > 2) {
                int sa = Math.max(32, (int) (a * 0.48f));
                drawInternal(text, x + 0.75, y + 0.95, (sa << 24));
            }
        }
        drawInternal(text, x, y, argb);
    }

    public void drawShadow(String text, double x, double y, int argb) {
        int a = (argb >>> 24) & 0xFF;
        if (a <= 2) return;
        float mult = RtsTheme.active().trueGlass ? 0.58f : 0.42f;
        int shadowAlpha = Math.max(34, (int) (a * mult));
        drawInternal(text, x + 0.85, y + 1.05, (shadowAlpha << 24));
        drawInternal(text, x, y, argb);
    }

    public void drawCentered(String text, double centerX, double y, int argb) {
        if (text == null || text.isEmpty()) return;
        draw(text, centerX - width(text) * 0.5, y, argb);
    }

    public void drawCenteredShadow(String text, double centerX, double y, int argb) {
        if (text == null || text.isEmpty()) return;
        drawShadow(text, centerX - width(text) * 0.5, y, argb);
    }

    private void drawInternal(String text, double x, double y, int argb) {
        if (text == null || text.isEmpty() || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        int col = LiquidGlassRenderer.modulateAlpha(argb);
        int alpha = (col >>> 24) & 0xFF;
        if (alpha <= 1) return;

        ensureInitialized();
        float a = alpha / 255.0f;
        float r = ((col >> 16) & 0xFF) / 255.0f;
        float g = ((col >> 8) & 0xFF) / 255.0f;
        float b = (col & 0xFF) / 255.0f;

        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c != '\n' && c != '\r') ensureGlyph(c);
        }
        for (AtlasPage p : pages) {
            if (p.dirty) flushDirtyPage(p);
        }

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(r, g, b, a);

        double penX = Math.floor(x * 2.0) * 0.5;
        double penY = Math.floor(y * 2.0) * 0.5;
        int boundPage = -1;
        Tessellator t = Tessellator.instance;
        boolean drawing = false;

        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') continue;
            Glyph gl = glyphs.get(c);
            if (gl == null) continue;
            if (gl.w > 0.0f) {
                if (gl.pageIdx != boundPage) {
                    int tid = pages.get(gl.pageIdx).texId;
                    if (tid == 0) {
                        penX += gl.advance;
                        continue;
                    }
                    if (drawing) t.draw();
                    boundPage = gl.pageIdx;
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, tid);
                    t.startDrawingQuads();
                    drawing = true;
                }
                double gx = penX + gl.drawXOff;
                double gy = penY;
                t.addVertexWithUV(gx, gy + gl.h, 0.0, gl.u0, gl.v1);
                t.addVertexWithUV(gx + gl.w, gy + gl.h, 0.0, gl.u1, gl.v1);
                t.addVertexWithUV(gx + gl.w, gy, 0.0, gl.u1, gl.v0);
                t.addVertexWithUV(gx, gy, 0.0, gl.u0, gl.v0);
            }
            penX += gl.advance;
        }
        if (drawing) t.draw();

        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    private Glyph ensureGlyph(char ch) {
        Glyph existing = glyphs.get(ch);
        if (existing != null) return existing;

        ensureInitialized();
        synchronized (rasterLock) {
            existing = glyphs.get(ch);
            if (existing != null) return existing;

            int pageIdx = pages.size() - 1;
            AtlasPage page = pages.get(pageIdx);
            Font chosen = awtFont.canDisplay(ch) ? awtFont
                    : (fallbackCjkFont.canDisplay(ch) ? fallbackCjkFont
                    : (fallbackSymbolFont.canDisplay(ch) ? fallbackSymbolFont
                    : (fallbackSansFont.canDisplay(ch) ? fallbackSansFont : awtFont)));
            page.g.setFont(chosen);
            FontMetrics fm = page.g.getFontMetrics();
            String s = String.valueOf(ch);
            int advPx = Math.max(2, fm.charWidth(ch));
            if (!chosen.canDisplay(ch) && ch >= 0x2E80) {
                advPx = Math.max(advPx, Math.max(16, Math.round(cssSize * OVERSAMPLE)));
            }
            int drawW = Math.max(advPx + 4, fm.stringWidth(s) + 4);
            int drawH = cellHeightPx;

            if (ch == ' ') {
                Glyph space = new Glyph(pageIdx, 0f, 0f, 0f, 0f,
                        0f, drawH / OVERSAMPLE, advPx / OVERSAMPLE, 0f);
                glyphs.put(ch, space);
                return space;
            }

            if (page.cursorX + drawW + PAD >= ATLAS_SIZE) {
                page.cursorX = PAD;
                page.cursorY += Math.max(page.rowHeight, drawH) + PAD;
                page.rowHeight = 0;
            }
            if (page.cursorY + drawH + PAD >= ATLAS_SIZE) {
                page = new AtlasPage();
                pages.add(page);
                pageIdx = pages.size() - 1;
                page.g.setFont(chosen);
            }

            int gx = page.cursorX;
            int gy = page.cursorY;
            page.g.setColor(Color.WHITE);
            page.g.drawString(s, gx + 2, gy + ascentPx);
            page.cursorX += drawW + PAD;
            if (drawH > page.rowHeight) page.rowHeight = drawH;

            // JMM ordering: markDirtyLocked (volatile dirty=true) MUST happen-before glyphs.put(ch, gl)!
            page.markDirtyLocked(gx, gy, drawW, drawH);

            float inv = 1.0f / ATLAS_SIZE;
            Glyph gl = new Glyph(pageIdx,
                    gx * inv, gy * inv, (gx + drawW) * inv, (gy + drawH) * inv,
                    drawW / OVERSAMPLE, drawH / OVERSAMPLE,
                    advPx / OVERSAMPLE, -2.0f / OVERSAMPLE);
            glyphs.put(ch, gl);
            return gl;
        }
    }

    /**
     * Render-thread only: uploads ONLY the dirty sub-rectangle of {@code page} via incremental
     * {@code GL11.glTexSubImage2D}, holding {@code rasterLock} solely for the microsecond CPU copy.
     */
    private boolean flushDirtyPage(AtlasPage page) {
        int x, y, w, h;
        int[] pixels;
        synchronized (rasterLock) {
            if (!page.dirty) return false;
            x = page.dirtyMinX;
            y = page.dirtyMinY;
            w = page.dirtyMaxX - x;
            h = page.dirtyMaxY - y;
            page.dirty = false;
            page.dirtyMinX = ATLAS_SIZE;
            page.dirtyMinY = ATLAS_SIZE;
            page.dirtyMaxX = 0;
            page.dirtyMaxY = 0;
            if (w <= 0 || h <= 0) return false;
            pixels = LiquidGlassRenderer.extractSubPixels(page.img, x, y, w, h, true);
        }
        if (page.texId == 0) {
            page.texId = LiquidGlassRenderer.allocateLinearClampTexture(ATLAS_SIZE, ATLAS_SIZE);
        }
        LiquidGlassRenderer.uploadSubImagePixels(page.texId, x, y, w, h, pixels);
        return true;
    }
}
