package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * High-DPI 2x oversampled TrueType glyph atlas rendered with JDK Java2D and uploaded incrementally via
 * {@code GL11.glTexSubImage2D} dirty rectangles (100% OpenGL &amp; Angelica Vulkan {@code SDL_GPU} native,
 * zero Skija/JNI dependencies, zero 16MB per-upload heap churn, full CJK + Latin + Monospace support).
 */
public final class RtsTrueTypeFont {

    private static final int BODY_ATLAS_SIZE = 1024;
    private static final int COMPACT_ATLAS_SIZE = 512;
    private static final int PAD = 3;
    private static final float OVERSAMPLE = 2.0f;
    private static final int MAX_FAST_SIZE_KEY = 128;
    private static final int WIDTH_GEN_LIMIT = 2048;

    private static final Object FAMILY_LOCK = new Object();
    private static volatile Set<String> cachedFamilies;
    private static volatile String primaryFamily;
    private static volatile String cjkFamily;
    private static volatile String monoFamily;
    private static volatile Font cachedDirectOsCjkBaseFont;
    private static volatile boolean directOsCjkFontProbed;

    private static final String[] CJK_FAMILY_PREFS = {
            "Microsoft YaHei UI", "微软雅黑 UI",
            "Microsoft YaHei", "微软雅黑",
            "PingFang SC", "苹方-简",
            "HarmonyOS Sans SC", "MiSans",
            "Hiragino Sans GB", "冬青黑体简体中文", "STHeiti", "华文黑体",
            "Noto Sans CJK SC", "Noto Sans SC",
            "Source Han Sans SC", "思源黑体", "思源黑体 CN",
            "WenQuanYi Micro Hei", "文泉驿微米黑",
            "WenQuanYi Zen Hei", "文泉驿正黑",
            "DengXian", "等线",
            "SimHei", "黑体",
            "YouYuan", "幼圆",
            "SimSun", "宋体", "NSimSun", "新宋体",
            "KaiTi", "楷体", "FangSong", "仿宋",
            "Arial Unicode MS",
            Font.DIALOG, Font.SANS_SERIF
    };

    // Lazy-loaded Minecraft built-in unicode_page_XX.png + glyph_sizes.bin 100% tofu-proof fallback
    private static final Object UNICODE_BITMAP_LOCK = new Object();
    private static volatile byte[] unicodeGlyphSizes;
    private static volatile boolean unicodeGlyphSizesLoaded;
    private static final BufferedImage[] UNICODE_PAGE_IMAGES = new BufferedImage[256];
    private static final boolean[] UNICODE_PAGE_PROBED = new boolean[256];

    private static final Object TABLE_LOCK = new Object();
    // Slots 0..3 = primaryFamily (style 0..3), Slots 4..7 = monoFamily (style 0..3)
    private static final RtsTrueTypeFont[][] FAST_TABLE = new RtsTrueTypeFont[8][MAX_FAST_SIZE_KEY + 1];
    private static final ConcurrentHashMap<String, RtsTrueTypeFont> FALLBACK_CACHE = new ConcurrentHashMap<>(16);
    private static final CopyOnWriteArrayList<RtsTrueTypeFont> ALL_FONTS = new CopyOnWriteArrayList<>();

    // Render-thread-only scratch buffer for single-lookup glyph resolution in drawInternal
    private static Glyph[] drawGlyphScratch = new Glyph[256];

    public static RtsTrueTypeFont regular(float cssSize) {
        return getFast(Font.PLAIN, Font.PLAIN, cssSize, false);
    }

    public static RtsTrueTypeFont bold(float cssSize) {
        return getFast(Font.BOLD, Font.BOLD, cssSize, false);
    }

    public static RtsTrueTypeFont mono(float cssSize, boolean bold) {
        int style = bold ? Font.BOLD : Font.PLAIN;
        return getFast(4 + style, style, cssSize, true);
    }

    /** Pure-CPU background warm-up for system font family discovery (eliminates AWT FontManager stall on frame 0). */
    public static void prewarmFontFamilies() {
        ensureFamiliesResolved();
    }

    /** Returns true if {@code f} can natively display common Simplified Chinese UI characters (not {@code .notdef} tofu). */
    public static boolean canDisplayCjkSample(Font f) {
        return f != null
                && f.canDisplay('中')
                && f.canDisplay('文')
                && f.canDisplay('基')
                && f.canDisplay('储');
    }

    /**
     * Pure-Java headless-testable CJK family selector across both English and localized AWT family names
     * (e.g. {@code "微软雅黑"} on Chinese Windows OpenJDK where {@code "Microsoft YaHei"} is absent and
     * {@code "Segoe UI"} is Latin-only).
     */
    public static String selectBestCjkFamily(Set<String> availableNames, Predicate<String> cjkCapable) {
        if (availableNames == null || availableNames.isEmpty() || cjkCapable == null) {
            return null;
        }
        Map<String, String> byLower = new HashMap<>(availableNames.size() * 2);
        for (String name : availableNames) {
            if (name != null && !name.isEmpty()) {
                byLower.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
            }
        }
        for (String pref : CJK_FAMILY_PREFS) {
            String exact = availableNames.contains(pref) ? pref : byLower.get(pref.toLowerCase(Locale.ROOT));
            if (exact != null && cjkCapable.test(exact)) {
                return exact;
            }
        }
        // Layer 3: scan any other installed CJK-capable font (e.g. Sarasa UI SC, LXGW WenKai, Droid Sans Fallback)
        for (String name : availableNames) {
            if (name != null && cjkCapable.test(name)) {
                return name;
            }
        }
        return null;
    }

    private static void ensureFamiliesResolved() {
        if (primaryFamily != null && cjkFamily != null && monoFamily != null) return;
        synchronized (FAMILY_LOCK) {
            if (primaryFamily != null && cjkFamily != null && monoFamily != null) return;
            Set<String> avail = availableFamiliesLocked();
            Predicate<String> canCjk = fam -> {
                try {
                    return canDisplayCjkSample(new Font(fam, Font.PLAIN, 20));
                } catch (Throwable ignored) {
                    return false;
                }
            };

            String resolvedCjk = selectBestCjkFamily(avail, canCjk);
            if (resolvedCjk == null) {
                // Check logical Dialog / SansSerif directly even if absent from getAvailableFontFamilyNames()
                if (canCjk.test(Font.DIALOG)) {
                    resolvedCjk = Font.DIALOG;
                } else if (canCjk.test(Font.SANS_SERIF)) {
                    resolvedCjk = Font.SANS_SERIF;
                }
            }

            // Prefer a CJK-capable UI font as primaryFamily so metrics & baseline stay uniform across mixed Chinese+English UI;
            // NEVER let Latin-only "Segoe UI" shadow an available CJK font!
            String chosenPrimary = resolvedCjk;
            if (chosenPrimary == null) {
                String[] latinFallbacks = { "Segoe UI", Font.DIALOG, Font.SANS_SERIF };
                chosenPrimary = Font.SANS_SERIF;
                for (String p : latinFallbacks) {
                    if (avail.contains(p)) {
                        chosenPrimary = p;
                        break;
                    }
                }
            }

            String[] monoPrefs = {
                    "JetBrains Mono", "Cascadia Code", "Consolas", "SF Mono",
                    "Microsoft YaHei UI", "微软雅黑 UI", Font.MONOSPACED
            };
            String chosenMono = chosenPrimary;
            for (String p : monoPrefs) {
                if (avail.contains(p)) {
                    chosenMono = p;
                    break;
                }
            }
            cjkFamily = resolvedCjk != null ? resolvedCjk : Font.DIALOG;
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

    private static String cjkFamily() {
        String cached = cjkFamily;
        if (cached != null) return cached;
        ensureFamiliesResolved();
        return cjkFamily;
    }

    private static Font directOsCjkBaseFont() {
        if (directOsCjkFontProbed) return cachedDirectOsCjkBaseFont;
        synchronized (FAMILY_LOCK) {
            if (directOsCjkFontProbed) return cachedDirectOsCjkBaseFont;
            List<String> paths = new ArrayList<>();
            String windir = System.getenv("WINDIR");
            if (windir == null || windir.isEmpty()) windir = "C:\\Windows";
            String[] winFonts = {
                    "msyh.ttc", "msyh.ttf", "msyhl.ttc",
                    "deng.ttf", "simhei.ttf", "simsun.ttc", "simkai.ttf"
            };
            for (String wf : winFonts) {
                paths.add(windir + File.separator + "Fonts" + File.separator + wf);
            }
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isEmpty()) {
                for (String wf : winFonts) {
                    paths.add(localAppData + "\\Microsoft\\Windows\\Fonts\\" + wf);
                }
            }
            Collections.addAll(paths,
                    "/System/Library/Fonts/PingFang.ttc",
                    "/System/Library/Fonts/STHeiti Light.ttc",
                    "/System/Library/Fonts/STHeiti Medium.ttc",
                    "/Library/Fonts/Arial Unicode.ttf",
                    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
                    "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
                    "/usr/share/fonts/google-noto-cjk/NotoSansCJK-Regular.ttc",
                    "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
                    "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
                    "/usr/share/fonts/wenquanyi/wqy-microhei/wqy-microhei.ttc",
                    "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
                    "/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf"
            );
            for (String p : paths) {
                try {
                    File f = new File(p);
                    if (!f.isFile() || !f.canRead()) continue;
                    Font created = Font.createFont(Font.TRUETYPE_FONT, f);
                    Font derived = created.deriveFont(Font.PLAIN, 20.0f);
                    if (canDisplayCjkSample(derived)) {
                        cachedDirectOsCjkBaseFont = created;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            directOsCjkFontProbed = true;
            return cachedDirectOsCjkBaseFont;
        }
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
            GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
            String[] defNames = ge.getAvailableFontFamilyNames();
            if (defNames != null) {
                Collections.addAll(set, defNames);
            }
            String[] enNames = ge.getAvailableFontFamilyNames(Locale.ENGLISH);
            if (enNames != null) {
                Collections.addAll(set, enNames);
            }
            String[] zhNames = ge.getAvailableFontFamilyNames(Locale.SIMPLIFIED_CHINESE);
            if (zhNames != null) {
                Collections.addAll(set, zhNames);
            }
        } catch (Throwable ignored) {
        }
        Set<String> immutable = Collections.unmodifiableSet(set);
        cachedFamilies = immutable;
        return immutable;
    }

    private static RtsTrueTypeFont getFast(int slot, int style, float cssSize, boolean isMono) {
        int sizeKey = Math.max(8, Math.round(cssSize * 2.0f));
        if (slot >= 0 && slot < FAST_TABLE.length && sizeKey <= MAX_FAST_SIZE_KEY) {
            RtsTrueTypeFont inst = FAST_TABLE[slot][sizeKey];
            if (inst != null) return inst;
            synchronized (TABLE_LOCK) {
                inst = FAST_TABLE[slot][sizeKey];
                if (inst == null) {
                    String fam = isMono ? monoFamily() : primaryFamily();
                    inst = new RtsTrueTypeFont(fam, style, sizeKey * 0.5f, isMono);
                    ALL_FONTS.add(inst);
                    FAST_TABLE[slot][sizeKey] = inst;
                }
                return inst;
            }
        }
        return get(isMono ? monoFamily() : primaryFamily(), style, cssSize, isMono);
    }

    private static RtsTrueTypeFont get(String family, int style, float cssSize, boolean isMono) {
        int sizeKey = Math.max(8, Math.round(cssSize * 2.0f));
        int safeStyle = style & 3;
        if (sizeKey <= MAX_FAST_SIZE_KEY) {
            if (!isMono && family.equals(primaryFamily())) {
                return getFast(safeStyle, safeStyle, cssSize, false);
            }
            if (isMono && family.equals(monoFamily())) {
                return getFast(4 + safeStyle, safeStyle, cssSize, true);
            }
        }
        String key = family + "|" + style + "|" + sizeKey + (isMono ? "|m" : "");
        RtsTrueTypeFont inst = FALLBACK_CACHE.get(key);
        if (inst == null) {
            RtsTrueTypeFont created = new RtsTrueTypeFont(family, style, sizeKey * 0.5f, isMono);
            RtsTrueTypeFont prev = FALLBACK_CACHE.putIfAbsent(key, created);
            if (prev != null) {
                inst = prev;
            } else {
                ALL_FONTS.add(created);
                inst = created;
            }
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
        final int size;
        final BufferedImage img;
        final Graphics2D g;
        int texId = 0; // Render-thread only
        int cursorX = PAD;
        int cursorY = PAD;
        int rowHeight = 0;
        // Dirty rect [dirtyMinX..dirtyMaxX) x [dirtyMinY..dirtyMaxY), guarded by parent rasterLock
        volatile boolean dirty = false;
        int dirtyMinX;
        int dirtyMinY;
        int dirtyMaxX = 0;
        int dirtyMaxY = 0;

        AtlasPage(int size) {
            this.size = size;
            this.dirtyMinX = size;
            this.dirtyMinY = size;
            this.img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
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
            int x1 = Math.min(size, gx + drawW + 1);
            int y1 = Math.min(size, gy + drawH + 1);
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
    private final boolean mono;
    private final int atlasSize;
    private final Object rasterLock = new Object();
    private final Object widthCacheLock = new Object();

    private volatile boolean initialized;
    private Font awtFont;
    private Font fallbackCjkFont;
    private Font fallbackDirectCjkFont;
    private Font fallbackDialogFont;
    private Font fallbackSymbolFont;
    private Font fallbackSansFont;
    private volatile float lineHeight;
    private int ascentPx;
    private int cellHeightPx;
    private final CopyOnWriteArrayList<AtlasPage> pages = new CopyOnWriteArrayList<>();
    // Lock-free 2-level paged glyph table (256 high pages x 256 low entries = full BMP with zero Character auto-boxing!)
    private final Glyph[][] glyphPages = new Glyph[256][];
    private volatile int cachedGlyphCount;
    private volatile char cachedWidestDigit;
    // 2-generation width cache eliminating the >2048 clear() cliff while keeping hot strings warm
    private volatile ConcurrentHashMap<String, Float> widthGenCurrent = new ConcurrentHashMap<>(256);
    private volatile ConcurrentHashMap<String, Float> widthGenPrev = new ConcurrentHashMap<>(16);

    private RtsTrueTypeFont(String family, int style, float cssSize, boolean mono) {
        this.family = family;
        this.style = style;
        this.cssSize = cssSize;
        this.mono = mono;
        this.atlasSize = (mono || cssSize >= 14.5f) ? COMPACT_ATLAS_SIZE : BODY_ATLAS_SIZE;
        this.lineHeight = cssSize * 1.32f;
    }

    private void ensureInitialized() {
        if (initialized) return;
        synchronized (rasterLock) {
            if (initialized) return;
            int px = Math.max(16, Math.round(cssSize * OVERSAMPLE));
            this.awtFont = new Font(family, style, px);
            this.fallbackCjkFont = new Font(cjkFamily(), style, px);
            this.fallbackDialogFont = new Font(Font.DIALOG, style, px);
            this.fallbackSymbolFont = new Font("Segoe UI Symbol", style, px);
            this.fallbackSansFont = new Font(Font.SANS_SERIF, style, px);
            if (!canDisplayCjkSample(this.awtFont)
                    && !canDisplayCjkSample(this.fallbackCjkFont)
                    && !canDisplayCjkSample(this.fallbackDialogFont)
                    && !canDisplayCjkSample(this.fallbackSansFont)) {
                Font baseOsCjk = directOsCjkBaseFont();
                if (baseOsCjk != null) {
                    this.fallbackDirectCjkFont = baseOsCjk.deriveFont(style, (float) px);
                }
            }
            AtlasPage first = new AtlasPage(atlasSize);
            first.g.setFont(this.awtFont);
            FontMetrics fm = first.g.getFontMetrics();
            this.ascentPx = Math.max(2, fm.getAscent());
            this.cellHeightPx = Math.max(px + 6, fm.getHeight() + 4);
            this.lineHeight = this.cellHeightPx / OVERSAMPLE;
            pages.add(first);
            initialized = true;
        }
    }

    private Glyph lookupGlyph(char ch) {
        Glyph[] block = glyphPages[ch >>> 8];
        return block != null ? block[ch & 0xFF] : null;
    }

    private void putGlyphLocked(char ch, Glyph gl) {
        int hi = ch >>> 8;
        int lo = ch & 0xFF;
        Glyph[] block = glyphPages[hi];
        if (block == null) {
            block = new Glyph[256];
            block[lo] = gl;
            glyphPages[hi] = block;
            cachedGlyphCount++;
        } else if (block[lo] == null) {
            block[lo] = gl;
            cachedGlyphCount++;
        } else {
            block[lo] = gl;
        }
    }

    private float glyphAdvance(char c) {
        if (c == '\n' || c == '\r') return 0f;
        Glyph[] block = glyphPages[c >>> 8];
        Glyph gl = block != null ? block[c & 0xFF] : null;
        if (gl == null) {
            gl = ensureGlyph(c);
        }
        return gl.advance;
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
            if (lookupGlyph(c) == null) {
                ensureGlyph(c);
                newlyRasterized++;
            }
        }
        return newlyRasterized;
    }

    /** True if any cached font has CPU-rasterized dirty atlas regions waiting for render-thread GL upload. */
    public static boolean hasPendingGpuUploads() {
        for (int i = 0, n = ALL_FONTS.size(); i < n; i++) {
            RtsTrueTypeFont f = ALL_FONTS.get(i);
            for (int j = 0, pn = f.pages.size(); j < pn; j++) {
                if (f.pages.get(j).dirty) return true;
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
        for (int i = 0, n = ALL_FONTS.size(); i < n; i++) {
            RtsTrueTypeFont f = ALL_FONTS.get(i);
            for (int j = 0, pn = f.pages.size(); j < pn; j++) {
                AtlasPage p = f.pages.get(j);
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
        return font == null ? 0 : font.cachedGlyphCount;
    }

    public int getAtlasSizeForTest() {
        return atlasSize;
    }

    /**
     * Headless test helper: creates an isolated {@link RtsTrueTypeFont} where all AWT fonts are forced to
     * {@code forcedLatinFont} (e.g. a font without CJK glyphs), allowing unit tests to verify the Layer-4
     * {@code unicode_page_XX.png} bitmap fallback on any OS.
     */
    public static RtsTrueTypeFont createForcedFallbackFontForTest(Font forcedLatinFont, float cssSize) {
        RtsTrueTypeFont inst = new RtsTrueTypeFont(forcedLatinFont.getFamily(), forcedLatinFont.getStyle(), cssSize, false);
        synchronized (inst.rasterLock) {
            int px = Math.max(16, Math.round(cssSize * OVERSAMPLE));
            Font sized = forcedLatinFont.deriveFont(forcedLatinFont.getStyle(), (float) px);
            inst.awtFont = sized;
            inst.fallbackCjkFont = sized;
            inst.fallbackDirectCjkFont = null;
            inst.fallbackDialogFont = sized;
            inst.fallbackSymbolFont = sized;
            inst.fallbackSansFont = sized;
            AtlasPage first = new AtlasPage(inst.atlasSize);
            first.g.setFont(sized);
            FontMetrics fm = first.g.getFontMetrics();
            inst.ascentPx = Math.max(2, fm.getAscent());
            inst.cellHeightPx = Math.max(px + 6, fm.getHeight() + 4);
            inst.lineHeight = inst.cellHeightPx / OVERSAMPLE;
            inst.pages.add(first);
            inst.initialized = true;
        }
        return inst;
    }

    /** Headless test helper: counts non-transparent pixels rasterized on page 0 for {@code ch}. */
    public static int countOpaqueAtlasPixelsForTest(RtsTrueTypeFont font, char ch) {
        if (font == null) return 0;
        Glyph gl = font.ensureGlyph(ch);
        if (gl == null || gl.w <= 0f) return 0;
        synchronized (font.rasterLock) {
            AtlasPage p = font.pages.get(gl.pageIdx);
            int x0 = Math.max(0, Math.round(gl.u0 * p.size));
            int y0 = Math.max(0, Math.round(gl.v0 * p.size));
            int x1 = Math.min(p.size, Math.round(gl.u1 * p.size));
            int y1 = Math.min(p.size, Math.round(gl.v1 * p.size));
            int opaque = 0;
            for (int y = y0; y < y1; y++) {
                for (int x = x0; x < x1; x++) {
                    if (((p.img.getRGB(x, y) >>> 24) & 0xFF) > 16) {
                        opaque++;
                    }
                }
            }
            return opaque;
        }
    }

    /** Cached widest ASCII digit ('0'..'9') for zero-allocation Dynamic Island telemetry slot sizing. */
    public char widestDigitChar() {
        char c = cachedWidestDigit;
        if (c != 0) return c;
        ensureInitialized();
        char best = '8';
        float bestW = -1f;
        for (char d = '0'; d <= '9'; d++) {
            float w = glyphAdvance(d);
            if (w > bestW) {
                bestW = w;
                best = d;
            }
        }
        cachedWidestDigit = best;
        return best;
    }

    public float height() {
        ensureInitialized();
        return lineHeight;
    }

    public float width(String text) {
        if (text == null || text.isEmpty()) return 0f;
        int len = text.length();
        if (len == 1) {
            ensureInitialized();
            return glyphAdvance(text.charAt(0));
        }
        ConcurrentHashMap<String, Float> curGen = widthGenCurrent;
        Float cached = curGen.get(text);
        if (cached != null) return cached.floatValue();

        Float prevCached = widthGenPrev.get(text);
        if (prevCached != null) {
            putWidthCache(text, prevCached);
            return prevCached.floatValue();
        }

        ensureInitialized();
        float w = 0f;
        for (int i = 0; i < len; i++) {
            w += glyphAdvance(text.charAt(i));
        }
        putWidthCache(text, Float.valueOf(w));
        return w;
    }

    private void putWidthCache(String text, Float val) {
        ConcurrentHashMap<String, Float> cur = widthGenCurrent;
        if (cur.size() >= WIDTH_GEN_LIMIT) {
            synchronized (widthCacheLock) {
                cur = widthGenCurrent;
                if (cur.size() >= WIDTH_GEN_LIMIT) {
                    widthGenPrev = cur;
                    cur = new ConcurrentHashMap<>(512);
                    widthGenCurrent = cur;
                }
            }
        }
        cur.put(text, val);
    }

    /** Zero-allocation horizontal advance sum over {@code text[start..end)}. */
    public float widthRange(String text, int start, int end) {
        if (text == null || text.isEmpty()) return 0f;
        int len = text.length();
        int s = Math.max(0, Math.min(len, start));
        int e = Math.max(s, Math.min(len, end));
        if (s >= e) return 0f;
        ensureInitialized();
        float w = 0f;
        for (int i = s; i < e; i++) {
            w += glyphAdvance(text.charAt(i));
        }
        return w;
    }

    /**
     * Computes a visible {@code [start, end)} slice around {@code caretPos} fitting inside {@code maxWidth}
     * in a single {@code O(N)} pass over {@code glyphPages} (eliminates per-frame {@code O(N^2)} substring loops!).
     *
     * @return packed {@code (((long) start) << 32) | (end & 0xFFFFFFFFL)}
     */
    public long computeVisibleSlice(String text, int caretPos, float maxWidth) {
        if (text == null || text.isEmpty()) return 0L;
        int len = text.length();
        if (maxWidth <= 4f) {
            int c = Math.max(0, Math.min(len - 1, caretPos));
            return (((long) c) << 32) | ((c + 1) & 0xFFFFFFFFL);
        }
        ensureInitialized();
        float totalW = 0f;
        for (int i = 0; i < len; i++) {
            totalW += glyphAdvance(text.charAt(i));
        }
        if (totalW <= maxWidth) {
            return (long) len & 0xFFFFFFFFL;
        }
        int caret = Math.max(0, Math.min(len, caretPos));
        float leftBudget = (caret >= len) ? maxWidth : (maxWidth * 0.68f);
        int start = caret;
        float used = 0f;
        while (start > 0) {
            float adv = glyphAdvance(text.charAt(start - 1));
            if (used + adv > leftBudget) break;
            used += adv;
            start--;
        }
        int end = caret;
        while (end < len) {
            float adv = glyphAdvance(text.charAt(end));
            if (used + adv > maxWidth) break;
            used += adv;
            end++;
        }
        while (start > 0) {
            float adv = glyphAdvance(text.charAt(start - 1));
            if (used + adv > maxWidth) break;
            used += adv;
            start--;
        }
        if (end <= start) {
            if (start < len) end = start + 1;
            else start = Math.max(0, len - 1);
        }
        return (((long) start) << 32) | (end & 0xFFFFFFFFL);
    }

    public String trim(String text, float maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 4f) return "";
        if (width(text) <= maxWidth) return text;
        return trimSlice(text, 0, text.length(), maxWidth);
    }

    private String trimSlice(String text, int start, int end, float maxWidth) {
        if (start >= end || maxWidth <= 4f) return "";
        ensureInitialized();
        if (widthRange(text, start, end) <= maxWidth) {
            return (start == 0 && end == text.length()) ? text : text.substring(start, end);
        }
        float ellipsisW = glyphAdvance('…');
        float limit = maxWidth - ellipsisW;
        if (limit <= 0f) return "";

        float acc = 0f;
        int lo = start;
        for (int i = start; i < end; i++) {
            float adv = glyphAdvance(text.charAt(i));
            if (acc + adv > limit) break;
            acc += adv;
            lo = i + 1;
        }
        return lo <= start ? "" : text.substring(start, lo) + "…";
    }

    /** Wraps text across up to {@code maxLines} lines fitting within {@code maxWidth} CSS px (zero regex/split!). */
    public List<String> wrap(String text, float maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty() || maxWidth <= 8f || maxLines <= 0) {
            return lines;
        }
        ensureInitialized();
        int len = text.length();
        int pStart = 0;
        while (lines.size() < maxLines) {
            int pEnd = pStart;
            while (pEnd < len) {
                char ch = text.charAt(pEnd);
                if (ch == '\r' || ch == '\n') break;
                pEnd++;
            }
            boolean sawNewline = pEnd < len;
            int nextPStart = pEnd;
            if (sawNewline) {
                if (text.charAt(pEnd) == '\r' && pEnd + 1 < len && text.charAt(pEnd + 1) == '\n') {
                    nextPStart = pEnd + 2;
                } else {
                    nextPStart = pEnd + 1;
                }
            }

            if (pStart == pEnd) {
                lines.add("");
            } else {
                int idx = pStart;
                while (idx < pEnd && lines.size() < maxLines) {
                    boolean lastAllowed = (lines.size() == maxLines - 1);
                    if (widthRange(text, idx, pEnd) <= maxWidth) {
                        lines.add(text.substring(idx, pEnd));
                        break;
                    }
                    if (lastAllowed) {
                        lines.add(trimSlice(text, idx, pEnd, maxWidth));
                        return lines;
                    }
                    float acc = 0f;
                    int splitEnd = idx;
                    for (int i = idx; i < pEnd; i++) {
                        float adv = glyphAdvance(text.charAt(i));
                        if (acc + adv > maxWidth) break;
                        acc += adv;
                        splitEnd = i + 1;
                    }
                    if (splitEnd <= idx) splitEnd = idx + 1;
                    // Prefer breaking at ASCII whitespace if splitting inside an ASCII word
                    if (splitEnd < pEnd && text.charAt(splitEnd) < 128 && !Character.isWhitespace(text.charAt(splitEnd))) {
                        int back = splitEnd;
                        while (back > idx + 1 && text.charAt(back - 1) < 128 && !Character.isWhitespace(text.charAt(back - 1))) {
                            back--;
                        }
                        if (back > idx + 1 && Character.isWhitespace(text.charAt(back - 1))) {
                            splitEnd = back;
                        }
                    }
                    int trimEnd = splitEnd;
                    while (trimEnd > idx && Character.isWhitespace(text.charAt(trimEnd - 1))) {
                        trimEnd--;
                    }
                    lines.add(text.substring(idx, trimEnd));
                    idx = splitEnd;
                    while (idx < pEnd && text.charAt(idx) == ' ') idx++;
                }
            }

            if (!sawNewline) {
                break;
            }
            pStart = nextPStart;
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
        Glyph[] scratch = drawGlyphScratch;
        if (scratch.length < len) {
            scratch = new Glyph[Math.max(len, scratch.length * 2)];
            drawGlyphScratch = scratch;
        }
        // Single lock-free glyphPages lookup per char into render-thread scratch array
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                scratch[i] = null;
                continue;
            }
            Glyph[] block = glyphPages[c >>> 8];
            Glyph gl = block != null ? block[c & 0xFF] : null;
            if (gl == null) {
                gl = ensureGlyph(c);
            }
            scratch[i] = gl;
        }
        for (int pIdx = 0, pCount = pages.size(); pIdx < pCount; pIdx++) {
            AtlasPage p = pages.get(pIdx);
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
            Glyph gl = scratch[i];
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

    private Font chooseDisplayableFontLocked(char ch) {
        if (awtFont != null && awtFont.canDisplay(ch)) return awtFont;
        if (fallbackCjkFont != null && fallbackCjkFont.canDisplay(ch)) return fallbackCjkFont;
        if (fallbackDirectCjkFont != null && fallbackDirectCjkFont.canDisplay(ch)) return fallbackDirectCjkFont;
        if (fallbackDialogFont != null && fallbackDialogFont.canDisplay(ch)) return fallbackDialogFont;
        if (fallbackSymbolFont != null && fallbackSymbolFont.canDisplay(ch)) return fallbackSymbolFont;
        if (fallbackSansFont != null && fallbackSansFont.canDisplay(ch)) return fallbackSansFont;
        // Lazy-probe direct OS CJK font file on first missing non-ASCII glyph (e.g. rare symbol/CJK extension)
        if (ch >= 0x0080 && fallbackDirectCjkFont == null && !directOsCjkFontProbed) {
            Font baseOsCjk = directOsCjkBaseFont();
            if (baseOsCjk != null) {
                int px = Math.max(16, Math.round(cssSize * OVERSAMPLE));
                fallbackDirectCjkFont = baseOsCjk.deriveFont(style, (float) px);
                if (fallbackDirectCjkFont.canDisplay(ch)) {
                    return fallbackDirectCjkFont;
                }
            }
        }
        return null;
    }

    private static byte[] getUnicodeGlyphSizes() {
        if (unicodeGlyphSizesLoaded) return unicodeGlyphSizes;
        synchronized (UNICODE_BITMAP_LOCK) {
            if (unicodeGlyphSizesLoaded) return unicodeGlyphSizes;
            String[] paths = {
                    "/assets/minecraft/font/glyph_sizes.bin",
                    "assets/minecraft/font/glyph_sizes.bin"
            };
            for (String p : paths) {
                try (InputStream in = openClasspathResource(p)) {
                    if (in == null) continue;
                    ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
                    byte[] buf = new byte[8192];
                    int r;
                    while ((r = in.read(buf)) != -1) {
                        bos.write(buf, 0, r);
                    }
                    if (bos.size() >= 65536) {
                        unicodeGlyphSizes = bos.toByteArray();
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            unicodeGlyphSizesLoaded = true;
            return unicodeGlyphSizes;
        }
    }

    private static BufferedImage getUnicodePageImage(int hiPage) {
        if (hiPage < 0 || hiPage > 255) return null;
        if (UNICODE_PAGE_PROBED[hiPage]) return UNICODE_PAGE_IMAGES[hiPage];
        synchronized (UNICODE_BITMAP_LOCK) {
            if (UNICODE_PAGE_PROBED[hiPage]) return UNICODE_PAGE_IMAGES[hiPage];
            String hex = String.format(Locale.ROOT, "%02x", hiPage);
            String[] paths = {
                    "/assets/minecraft/textures/font/unicode_page_" + hex + ".png",
                    "assets/minecraft/textures/font/unicode_page_" + hex + ".png"
            };
            for (String p : paths) {
                try (InputStream in = openClasspathResource(p)) {
                    if (in == null) continue;
                    BufferedImage img = ImageIO.read(in);
                    if (img != null && img.getWidth() >= 16 && img.getHeight() >= 16) {
                        UNICODE_PAGE_IMAGES[hiPage] = img;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            UNICODE_PAGE_PROBED[hiPage] = true;
            return UNICODE_PAGE_IMAGES[hiPage];
        }
    }

    private static InputStream openClasspathResource(String path) {
        InputStream in = RtsTrueTypeFont.class.getResourceAsStream(path);
        if (in != null) return in;
        String rel = path.startsWith("/") ? path.substring(1) : path;
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl != null) {
            in = cl.getResourceAsStream(rel);
            if (in != null) return in;
        }
        return ClassLoader.getSystemResourceAsStream(rel);
    }

    /**
     * Computes scaled horizontal advance (in 2x oversampled atlas px) from Minecraft's {@code glyph_sizes.bin},
     * or {@code -1} if {@code ch} has no bitmap entry.
     */
    public static int measureUnicodeBitmapAdvancePx(int px, char ch) {
        byte[] sizes = getUnicodeGlyphSizes();
        int hi = (ch >>> 8) & 0xFF;
        if (getUnicodePageImage(hi) == null) return -1;
        int packed = (sizes != null && ch < sizes.length) ? (sizes[ch] & 0xFF) : 0x0F;
        if (packed == 0) return -1;
        int startCol = (packed >>> 4) & 0x0F;
        int endCol = packed & 0x0F;
        if (endCol < startCol) {
            startCol = 0;
            endCol = 15;
        }
        int srcCols = Math.max(1, (endCol - startCol) + 1);
        int targetH = Math.max(12, Math.round(px * 0.92f));
        int targetW = Math.max(2, Math.round(srcCols * (targetH / 16.0f)));
        return targetW + Math.max(2, Math.round(px * 0.10f));
    }

    /**
     * Blits a crisp scaled white glyph from Minecraft's built-in {@code unicode_page_XX.png} into {@code dstImg}
     * whenever the OS/JRE has zero CJK TrueType fonts installed, guaranteeing zero {@code □} tofu boxes.
     */
    public static boolean renderUnicodeBitmapGlyph(BufferedImage dstImg, int dstX, int dstY,
                                                   int cellHeightPx, int px, int style, char ch) {
        if (dstImg == null) return false;
        int hi = (ch >>> 8) & 0xFF;
        BufferedImage pageImg = getUnicodePageImage(hi);
        if (pageImg == null) return false;
        byte[] sizes = getUnicodeGlyphSizes();
        int packed = (sizes != null && ch < sizes.length) ? (sizes[ch] & 0xFF) : 0x0F;
        if (packed == 0) return false;

        int startCol = (packed >>> 4) & 0x0F;
        int endCol = packed & 0x0F;
        if (endCol < startCol) {
            startCol = 0;
            endCol = 15;
        }
        int cellW = Math.max(1, pageImg.getWidth() / 16);
        int cellH = Math.max(1, pageImg.getHeight() / 16);
        int lo = ch & 0xFF;
        int gridX = lo & 0x0F;
        int gridY = (lo >>> 4) & 0x0F;

        int sx0 = gridX * cellW + (startCol * cellW) / 16;
        int sx1 = Math.min((gridX + 1) * cellW, gridX * cellW + ((endCol + 1) * cellW + 15) / 16);
        int sy0 = gridY * cellH;
        int sy1 = Math.min(pageImg.getHeight(), sy0 + cellH);
        int srcW = Math.max(1, sx1 - sx0);
        int srcH = Math.max(1, sy1 - sy0);

        int targetH = Math.max(12, Math.round(px * 0.92f));
        int srcCols = Math.max(1, (endCol - startCol) + 1);
        int targetW = Math.max(2, Math.round(srcCols * (targetH / 16.0f)));
        int yOff = dstY + Math.max(1, (cellHeightPx - targetH) / 2);
        boolean boldStyle = (style & Font.BOLD) != 0;

        boolean anyOpaque = false;
        int imgW = dstImg.getWidth();
        int imgH = dstImg.getHeight();
        for (int ty = 0; ty < targetH; ty++) {
            int py = yOff + ty;
            if (py < 0 || py >= imgH) continue;
            int sy = sy0 + Math.min(srcH - 1, (ty * srcH) / targetH);
            for (int tx = 0; tx < targetW; tx++) {
                int pxDest = dstX + tx;
                if (pxDest < 0 || pxDest >= imgW) continue;
                int sx = sx0 + Math.min(srcW - 1, (tx * srcW) / targetW);
                int alpha = (pageImg.getRGB(sx, sy) >>> 24) & 0xFF;
                if (boldStyle && tx > 0) {
                    int prevSx = sx0 + Math.min(srcW - 1, ((tx - 1) * srcW) / targetW);
                    int prevAlpha = (pageImg.getRGB(prevSx, sy) >>> 24) & 0xFF;
                    if (prevAlpha > alpha) {
                        alpha = Math.min(255, Math.max(alpha, (prevAlpha * 3) / 4));
                    }
                }
                if (alpha > 8) {
                    dstImg.setRGB(pxDest, py, (alpha << 24) | 0x00FFFFFF);
                    anyOpaque = true;
                }
            }
        }
        return anyOpaque;
    }

    private Glyph ensureGlyph(char ch) {
        Glyph existing = lookupGlyph(ch);
        if (existing != null) return existing;

        ensureInitialized();
        synchronized (rasterLock) {
            existing = lookupGlyph(ch);
            if (existing != null) return existing;

            int pageIdx = pages.size() - 1;
            AtlasPage page = pages.get(pageIdx);
            int px = Math.max(16, Math.round(cssSize * OVERSAMPLE));
            Font chosen = chooseDisplayableFontLocked(ch);
            boolean useUnicodeBitmap = (chosen == null);
            Font metricFont = chosen != null ? chosen : awtFont;
            page.g.setFont(metricFont);
            FontMetrics fm = page.g.getFontMetrics();
            String s = String.valueOf(ch);

            int advPx;
            if (useUnicodeBitmap) {
                int bmpAdv = measureUnicodeBitmapAdvancePx(px, ch);
                if (bmpAdv > 0) {
                    advPx = bmpAdv;
                } else {
                    advPx = Math.max(2, fm.charWidth(ch));
                    if (ch >= 0x2E80) {
                        advPx = Math.max(advPx, px);
                    }
                }
            } else {
                advPx = Math.max(2, fm.charWidth(ch));
            }
            int drawW = useUnicodeBitmap
                    ? (advPx + 4)
                    : Math.max(advPx + 4, fm.stringWidth(s) + 4);
            int drawH = cellHeightPx;

            if (ch == ' ') {
                Glyph space = new Glyph(pageIdx, 0f, 0f, 0f, 0f,
                        0f, drawH / OVERSAMPLE, advPx / OVERSAMPLE, 0f);
                putGlyphLocked(ch, space);
                return space;
            }

            if (page.cursorX + drawW + PAD >= page.size) {
                page.cursorX = PAD;
                page.cursorY += Math.max(page.rowHeight, drawH) + PAD;
                page.rowHeight = 0;
            }
            if (page.cursorY + drawH + PAD >= page.size) {
                page = new AtlasPage(atlasSize);
                pages.add(page);
                pageIdx = pages.size() - 1;
                page.g.setFont(metricFont);
            }

            int gx = page.cursorX;
            int gy = page.cursorY;
            boolean renderedBitmap = false;
            if (useUnicodeBitmap) {
                renderedBitmap = renderUnicodeBitmapGlyph(page.img, gx + 2, gy, drawH, px, style, ch);
            }
            if (!renderedBitmap) {
                page.g.setFont(metricFont);
                page.g.setColor(Color.WHITE);
                page.g.drawString(s, gx + 2, gy + ascentPx);
            }
            page.cursorX += drawW + PAD;
            if (drawH > page.rowHeight) page.rowHeight = drawH;

            // JMM ordering: markDirtyLocked (volatile dirty=true) MUST happen-before putGlyphLocked!
            page.markDirtyLocked(gx, gy, drawW, drawH);

            float inv = 1.0f / page.size;
            Glyph gl = new Glyph(pageIdx,
                    gx * inv, gy * inv, (gx + drawW) * inv, (gy + drawH) * inv,
                    drawW / OVERSAMPLE, drawH / OVERSAMPLE,
                    advPx / OVERSAMPLE, -2.0f / OVERSAMPLE);
            putGlyphLocked(ch, gl);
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
            page.dirtyMinX = page.size;
            page.dirtyMinY = page.size;
            page.dirtyMaxX = 0;
            page.dirtyMaxY = 0;
            if (w <= 0 || h <= 0) return false;
            pixels = LiquidGlassRenderer.extractSubPixels(page.img, x, y, w, h, true);
        }
        if (page.texId == 0) {
            page.texId = LiquidGlassRenderer.allocateLinearClampTexture(page.size, page.size);
        }
        LiquidGlassRenderer.uploadSubImagePixels(page.texId, x, y, w, h, pixels);
        return true;
    }
}
