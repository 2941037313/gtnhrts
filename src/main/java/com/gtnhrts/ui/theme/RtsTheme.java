package com.gtnhrts.ui.theme;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.kit.theme.UiTone;

import java.awt.Color;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * STONEBORN 深铁、CozyUI+ 浅色与 10 槽位 HSB 自定义调色板。
 * 保留已有主题 ID、渲染接口和 GT 电压色，旧存档的自定义颜色仍按原 ID 生效。
 */
public final class RtsTheme {

    /** A resource pack's art style is independent of any saved palette overrides. */
    public enum UiStyle {
        STONEBORN("STONEBORN", UiTone::stoneborn),
        COZY("CozyUI+", UiTone::cozy);

        public final String displayName;
        private final ToIntFunction<UiTone> colors;

        UiStyle(String displayName, ToIntFunction<UiTone> colors) {
            this.displayName = displayName;
            this.colors = colors;
        }
    }

    public enum GlassEngineMode {
        TRM,
        MUONIUM,
        IOSMUSIC,
        SOLID
    }

    public static final class Palette {
        public final int bg;
        public final int surface;
        public final int hover;
        public final int ink;
        public final int muted;
        public final int accent;
        public final int accentHover;
        public final int input;
        public final int nav;
        public final int border;
        /** Foreground contrast and resource variant, independent of the active pack's name. */
        public final boolean dark;
        public final NameplateTokens tokens;

        public Palette(int bg, int surface, int hover, int ink, int muted,
                       int accent, int accentHover, int input, int nav, int border, boolean dark) {
            this(bg, surface, hover, ink, muted, accent, accentHover, input, nav, border, dark,
                    NameplateTokens.forTheme(dark));
        }

        public Palette(int bg, int surface, int hover, int ink, int muted,
                       int accent, int accentHover, int input, int nav, int border, boolean dark,
                       NameplateTokens tokens) {
            this.bg = bg;
            this.surface = surface;
            this.hover = hover;
            this.ink = ink;
            this.muted = muted;
            this.accent = accent;
            this.accentHover = accentHover;
            this.input = input;
            this.nav = nav;
            this.border = border;
            this.dark = dark;
            this.tokens = tokens != null ? tokens : NameplateTokens.forTheme(dark);
            double luminance = .2126 * channel(accent >> 16) + .7152 * channel(accent >> 8) + .0722 * channel(accent);
            // For midtone custom accents there is a narrow band where only pure black reaches 4.5:1.
            this.contrastInk = luminance <= 1.05 / 4.5 - .05 ? ForgePalette.WHITE
                    : luminance < .21 ? 0xFF000000 : dark ? ForgePalette.ON_GOLD : CozyColors.BUTTON_INK;
        }

        /** 资源包可覆盖默认材质色，手动修改的面板、悬停和输入框颜色优先。 */
        public boolean isChamfer() { return tokens.chamfer; }
        public int frameOuter() { return tokens.frameOuter; }
        public int bevelLight() { return tokens.bevelLight; }
        public int bevelDark() { return tokens.bevelDark; }
        public int plate() {
            return surface == (dark ? ForgePalette.PANEL : CozyColors.LIGHT_PANEL) ? tokens.plate : surface;
        }
        public int plateRaised() {
            return hover == (dark ? ForgePalette.HOVER : CozyColors.LIGHT_HOVER) ? tokens.plateRaised : hover;
        }
        public int well() {
            return input == (dark ? ForgePalette.INPUT : CozyColors.LIGHT_INPUT) ? tokens.well : input;
        }
        public int rivet() { return tokens.rivet; }
        public int accentSoft() {
            int defaultAccent = dark ? ForgePalette.GOLD : CozyColors.LIGHT_ACCENT;
            if ((accent & 0x00FFFFFF) == (defaultAccent & 0x00FFFFFF)) return tokens.accentSoft;
            return withAlpha(accent, dark ? 0.16f : 0.12f);
        }
        public int accentGlow() {
            int defaultAccent = dark ? ForgePalette.GOLD : CozyColors.LIGHT_ACCENT;
            if ((accent & 0x00FFFFFF) == (defaultAccent & 0x00FFFFFF)) return tokens.accentGlow;
            return withAlpha(accent, dark ? 0.30f : 0.22f);
        }
        public int hazardA() { return tokens.hazardA; }
        public int hazardB() { return tokens.hazardB; }
        public int gridDot() { return tokens.gridDot; }

        public int slot(String key) {
            if ("bg".equals(key)) return bg;
            if ("surface".equals(key)) return surface;
            if ("hover".equals(key)) return hover;
            if ("ink".equals(key)) return ink;
            if ("muted".equals(key)) return muted;
            if ("accent".equals(key)) return accent;
            if ("accentHover".equals(key)) return accentHover;
            if ("input".equals(key)) return input;
            if ("nav".equals(key)) return nav;
            if ("border".equals(key)) return border;
            return accent;
        }

        public int onAccent() {
            return contrastInk;
        }

        // Compute once, not per draw. Pick a legible foreground even on user-defined accents.
        private final int contrastInk;

        private static double channel(int value) {
            double c = (value & 255) / 255d;
            return c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
        }

        // 兼容现有界面调用的语义颜色。

        /** 外层主窗口外壳背景色（--shell-bg：侧边栏、顶栏、底栏与气泡窗）。 */
        public int trmShellBg() {
            return nav;
        }

        /** 内嵌圆角工作区背景色（--workspace-bg / --bg）。 */
        public int trmWorkspaceBg() {
            return bg;
        }

        /** 内嵌工作区中凸起的卡片与分组容器填充色（--group）。 */
        public int trmGroupBg() {
            return surface;
        }

        /** 悬浮菜单、气泡窗与模态面板表面色（--surface）。 */
        public int trmSurface() {
            return dark || nav != CozyColors.LIGHT_TITLE ? nav : CozyColors.WHITE;
        }

        /** 水平分段控制器 SegmentControl 的内凹轨道底色（--rail）。 */
        public int trmSegTrack() {
            return dark ? blendColor(bg, ink, 0.055f) : blendColor(bg, ink, 0.06f);
        }

        /** 分段控制器 SegmentControl 内部平滑滑动的激活滑块色（--seg-thumb）。 */
        public int trmSegThumb() {
            return dark ? hover : CozyColors.WHITE;
        }

        /** 1px 柔和细线描边色（--hairline：用于卡片外框与内部分隔线）。 */
        public int trmHairline() {
            return withAlpha(ink, dark ? 0.14f : 0.10f);
        }

        /** 常规交互控件描边色（--line：输入框、幽灵按钮、下拉触发器）。 */
        public int trmLine() {
            return withAlpha(ink, dark ? 0.22f : 0.15f);
        }

        /** 悬停或聚焦状态下的交互控件描边色（--focus-line）。 */
        public int trmFocusLine() {
            return withAlpha(ink, dark ? 0.34f : 0.28f);
        }

        /** 中性列表行或条目在鼠标悬停时的轻柔底色（6% 墨色透明度）。 */
        public int trmInkHover() {
            return withAlpha(ink, dark ? 0.08f : 0.06f);
        }

        /** 柔和的强调色选中态背景填充（--accent-soft）。 */
        public int trmAccentSoft() {
            return accentSoft();
        }

        /** 高对比度可读的强调色文本颜色（--accent-text）。 */
        public int trmAccentText() {
            return dark ? accentHover : accent;
        }

        /** 成功、警告、错误与选中态各用独立颜色。 */
        public int trmOk() { return dark ? ForgePalette.TEAL : CozyColors.LIGHT_TEAL; }
        public int trmOkSoft() { return withAlpha(trmOk(), dark ? 0.11f : 0.08f); }
        public int trmWarn() { return dark ? ForgePalette.AMBER : CozyColors.LIGHT_AMBER; }
        public int trmWarnSoft() { return withAlpha(trmWarn(), dark ? 0.11f : 0.08f); }
        public int trmDanger() { return dark ? ForgePalette.RED : CozyColors.LIGHT_RED; }
        public int trmDangerFill() { return dark ? ForgePalette.DANGER_BUTTON : CozyColors.LIGHT_RED; }
        public int trmDangerSoft() { return withAlpha(trmDanger(), dark ? 0.11f : 0.08f); }
        public int trmChipNeutralBg() { return blendColor(trmSurface(), ink, dark ? 0.10f : 0.075f); }
    }

    /** 与 {@code commander_dark.json} / {@code commander_light.json} 保持一致的资源缺失回退色。 */
    public static final class NameplateTokens {
        public static final NameplateTokens DEFAULT_DARK = new NameplateTokens(
                true, ForgePalette.SHADOW, ForgePalette.BRASS, 0xA0130D08,
                ForgePalette.PANEL, ForgePalette.RAISED, ForgePalette.INPUT, ForgePalette.BRONZE,
                0x20F0BD65, 0x4DF0BD65, ForgePalette.AMBER, ForgePalette.BACKGROUND, 0x0FF8E4BE);
        public static final NameplateTokens DEFAULT_LIGHT = new NameplateTokens(
                true, CozyColors.ALT_SLOT, CozyColors.WHITE, 0x42000000,
                CozyColors.LIGHT_PANEL, CozyColors.LIGHT_HOVER, CozyColors.LIGHT_WELL, CozyColors.LIGHT_BORDER,
                0x1940357A, 0x3840357A, CozyColors.LIGHT_AMBER, CozyColors.LIGHT_BACKGROUND, 0x00000000);

        private static volatile NameplateTokens cachedDark;
        private static volatile NameplateTokens cachedLight;

        public final boolean chamfer;
        public final int frameOuter;
        public final int bevelLight;
        public final int bevelDark;
        public final int plate;
        public final int plateRaised;
        public final int well;
        public final int rivet;
        public final int accentSoft;
        public final int accentGlow;
        public final int hazardA;
        public final int hazardB;
        public final int gridDot;

        public NameplateTokens(boolean chamfer, int frameOuter, int bevelLight, int bevelDark,
                               int plate, int plateRaised, int well, int rivet,
                               int accentSoft, int accentGlow, int hazardA, int hazardB, int gridDot) {
            this.chamfer = chamfer;
            this.frameOuter = frameOuter;
            this.bevelLight = bevelLight;
            this.bevelDark = bevelDark;
            this.plate = plate;
            this.plateRaised = plateRaised;
            this.well = well;
            this.rivet = rivet;
            this.accentSoft = accentSoft;
            this.accentGlow = accentGlow;
            this.hazardA = hazardA;
            this.hazardB = hazardB;
            this.gridDot = gridDot;
        }

        public static void invalidateCache() {
            cachedDark = null;
            cachedLight = null;
        }

        public static NameplateTokens forTheme(boolean dark) {
            NameplateTokens cached = dark ? cachedDark : cachedLight;
            if (cached != null) return cached;
            NameplateTokens loaded = loadFromJson(dark);
            if (dark) cachedDark = loaded;
            else cachedLight = loaded;
            return loaded;
        }

        private static NameplateTokens loadFromJson(boolean dark) {
            NameplateTokens fallback = dark ? DEFAULT_DARK : DEFAULT_LIGHT;
            String path = dark ? "themes/commander_dark.json" : "themes/commander_light.json";
            JsonObject obj = readThemeJson(path);
            if (obj == null) return fallback;
            String style = readString(obj, "cornerStyle", "chamfer");
            boolean chamfer = !"round".equalsIgnoreCase(style);
            return new NameplateTokens(
                    chamfer,
                    readColor(obj, "frameOuter", fallback.frameOuter),
                    readColor(obj, "bevelLight", fallback.bevelLight),
                    readColor(obj, "bevelDark", fallback.bevelDark),
                    readColor(obj, "plate", fallback.plate),
                    readColor(obj, "plateRaised", fallback.plateRaised),
                    readColor(obj, "well", fallback.well),
                    readColor(obj, "rivet", fallback.rivet),
                    readColor(obj, "accentSoft", fallback.accentSoft),
                    readColor(obj, "accentGlow", fallback.accentGlow),
                    readColor(obj, "hazardA", fallback.hazardA),
                    readColor(obj, "hazardB", fallback.hazardB),
                    readColor(obj, "gridDot", fallback.gridDot)
            );
        }

        private static JsonObject readThemeJson(String relPath) {
            try {
                Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
                Object mc = mcClass.getMethod("getMinecraft").invoke(null);
                if (mc != null) {
                    Object mgr = mcClass.getMethod("getResourceManager").invoke(mc);
                    if (mgr != null) {
                        Class<?> rlClass = Class.forName("net.minecraft.util.ResourceLocation");
                        Object loc = rlClass.getConstructor(String.class, String.class).newInstance("gtnhrts", relPath);
                        Object res = mgr.getClass().getMethod("getResource", rlClass).invoke(mgr, loc);
                        if (res != null) {
                            try (InputStream in = (InputStream) res.getClass().getMethod("getInputStream").invoke(res)) {
                                if (in != null) return parseObject(in);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
            try (InputStream in = RtsTheme.class.getResourceAsStream("/assets/gtnhrts/" + relPath)) {
                if (in != null) return parseObject(in);
            } catch (Throwable ignored) {}
            return null;
        }

        private static JsonObject parseObject(InputStream in) {
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                JsonElement el = new JsonParser().parse(reader);
                return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static String readString(JsonObject obj, String key, String fallback) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonPrimitive()) {
                String s = el.getAsString();
                if (s != null && !s.isEmpty()) return s.trim();
            }
            return fallback;
        }

        private static int readColor(JsonObject obj, String key, int fallback) {
            JsonElement el = obj.get(key);
            if (el == null || !el.isJsonPrimitive()) return fallback;
            try {
                if (el.getAsJsonPrimitive().isNumber()) return el.getAsInt();
                String s = el.getAsString().trim();
                if (s.startsWith("0x") || s.startsWith("0X")) {
                    return (int) Long.parseLong(s.substring(2), 16);
                }
                if (s.startsWith("#")) {
                    String hex = s.substring(1);
                    if (hex.length() == 6) return 0xFF000000 | (int) Long.parseLong(hex, 16);
                    if (hex.length() == 8) return (int) Long.parseLong(hex, 16);
                }
                return (int) Long.parseLong(s, 16);
            } catch (Throwable ignored) {
                return fallback;
            }
        }
    }

    /**
     * 直接读取 GT 自带的电压等级颜色常量 {@code gregtech.api.enums.GTValues.TIER_COLORS}，
     * 返回不透明 ARGB；未知或无效电压等级返回 {@code 0}（不绘制电压色带）。
     */
    public static int gtTierColor(int tier) {
        if (tier < 0) return 0;
        String[] gtCodes = loadGtTierColors();
        if (gtCodes == null || tier >= gtCodes.length) return 0;
        String code = gtCodes[tier];
        if (code == null || code.isEmpty()) return 0;
        for (int i = 0; i + 1 < code.length(); i++) {
            if (code.charAt(i) == '\u00A7') {
                int argb = chatFormatCharToArgb(code.charAt(i + 1));
                if (argb != 0) return argb;
            }
        }
        return 0;
    }

    private static volatile String[] cachedGtTierColors;
    private static volatile boolean gtTierColorsLoaded;

    private static String[] loadGtTierColors() {
        if (gtTierColorsLoaded) return cachedGtTierColors;
        gtTierColorsLoaded = true;
        try {
            Class<?> gtValues = Class.forName("gregtech.api.enums.GTValues");
            Field f = gtValues.getField("TIER_COLORS");
            Object val = f.get(null);
            if (val instanceof String[]) {
                cachedGtTierColors = (String[]) val;
            }
        } catch (Throwable ignored) {
            cachedGtTierColors = null;
        }
        return cachedGtTierColors;
    }

    /** GT 电压和界面文字共用 Minecraft 的 §0..§f 颜色。非颜色格式码返回 0。 */
    public static int chatFormatCharToArgb(char c) {
        return switch (Character.toLowerCase(c)) {
            case '0' -> 0xFF000000;
            case '1' -> 0xFF0000AA;
            case '2' -> 0xFF00AA00;
            case '3' -> 0xFF00AAAA;
            case '4' -> 0xFFAA0000;
            case '5' -> 0xFFAA00AA;
            case '6' -> 0xFFFFAA00;
            case '7' -> 0xFFAAAAAA;
            case '8' -> 0xFF555555;
            case '9' -> 0xFF5555FF;
            case 'a' -> 0xFF55FF55;
            case 'b' -> 0xFF55FFFF;
            case 'c' -> 0xFFFF5555;
            case 'd' -> 0xFFFF55FF;
            case 'e' -> 0xFFFFFF55;
            case 'f' -> 0xFFFFFFFF;
            default -> 0;
        };
    }

    public static final class ThemeDef {
        public final UiStyle style;
        public final String id;
        public final String name;
        public final String nameEn;
        public final String shortName;
        public final String shortNameEn;
        public final String badge;
        public final String badgeEn;
        public final GlassEngineMode engine;
        public final boolean trueGlass;
        public final float defaultSigma;
        public final float defaultTint;
        public final float defaultEdgeGlow;
        public final float defaultBloom;
        public final Palette base;

        public ThemeDef(String id, String name, String shortName, String badge,
                        GlassEngineMode engine, boolean trueGlass,
                        float defaultSigma, float defaultTint, float defaultEdgeGlow, float defaultBloom,
                        Palette base) {
            this(id, name, name, shortName, shortName, badge, badge,
                    engine, trueGlass, defaultSigma, defaultTint, defaultEdgeGlow, defaultBloom, base);
        }

        public ThemeDef(String id, String name, String nameEn,
                        String shortName, String shortNameEn,
                        String badge, String badgeEn,
                        GlassEngineMode engine, boolean trueGlass,
                        float defaultSigma, float defaultTint, float defaultEdgeGlow, float defaultBloom,
                        Palette base) {
            this(base.dark ? UiStyle.STONEBORN : UiStyle.COZY, id, name, nameEn, shortName, shortNameEn,
                    badge, badgeEn, engine, trueGlass, defaultSigma, defaultTint, defaultEdgeGlow, defaultBloom, base);
        }

        public ThemeDef(UiStyle style, String id, String name, String nameEn,
                        String shortName, String shortNameEn, String badge, String badgeEn,
                        GlassEngineMode engine, boolean trueGlass, float defaultSigma, float defaultTint,
                        float defaultEdgeGlow, float defaultBloom, Palette base) {
            this.style = style;
            this.id = id;
            this.name = name;
            this.nameEn = nameEn;
            this.shortName = shortName;
            this.shortNameEn = shortNameEn;
            this.badge = badge;
            this.badgeEn = badgeEn;
            this.engine = engine;
            this.trueGlass = trueGlass;
            this.defaultSigma = defaultSigma;
            this.defaultTint = defaultTint;
            this.defaultEdgeGlow = defaultEdgeGlow;
            this.defaultBloom = defaultBloom;
            this.base = base;
        }

        public String name() {
            return RtsI18n.zhEn(name, nameEn);
        }

        public String shortName() {
            return RtsI18n.zhEn(shortName, shortNameEn);
        }

        public String badge() {
            return RtsI18n.zhEn(badge, badgeEn);
        }
    }

    public static final String[] PALETTE_SLOTS = {
            "bg", "surface", "hover", "nav", "input", "border", "ink", "muted", "accent", "accentHover"
    };

    public static final String[] PALETTE_SLOT_LABELS = {
            "内容底色", "卡片底色", "悬停高亮", "侧栏底栏", "输入框底", "边框描边", "主文字", "次文字", "主题强调", "强调悬停"
    };

    public static final String[] PALETTE_SLOT_LABELS_EN = {
            "Workspace BG", "Card Surface", "Hover Fill", "Shell / Nav", "Input BG",
            "Border Stroke", "Primary Text", "Muted Text", "Accent", "Accent Hover"
    };

    public static String paletteSlotLabel(int index) {
        if (index < 0 || index >= PALETTE_SLOT_LABELS.length) {
            return "";
        }
        return RtsI18n.zhEn(PALETTE_SLOT_LABELS[index], PALETTE_SLOT_LABELS_EN[index]);
    }

    public static String paletteSlotLabel(String slotKey) {
        if (slotKey != null) {
            for (int i = 0; i < PALETTE_SLOTS.length; i++) {
                if (PALETTE_SLOTS[i].equals(slotKey)) {
                    return paletteSlotLabel(i);
                }
            }
        }
        return slotKey != null ? slotKey : "";
    }

    // GTNH 官方 15 级电压等级（ULV -> MAX）
    public static final String[] GT_TIER_NAMES = {
            "ULV", "LV", "MV", "HV", "EV", "IV", "LuV", "ZPM", "UV", "UHV", "UEV", "UIV", "UMV", "UXV", "MAX"
    };
    public static final int[] GT_TIER_BG = {
            0xFF525866, 0xFF94A3B8, 0xFFE08E45, 0xFFF5C542, 0xFF38BDF8,
            0xFF22C55E, 0xFFEC4899, 0xFFF43F5E, 0xFF2DD4BF, 0xFFA855F7,
            0xFF818CF8, 0xFF3B82F6, 0xFFEF4444, 0xFFF97316, 0xFFFFFFFF
    };
    public static final int[] GT_TIER_FG = {
            0xFFF8FAFC, 0xFF0F172A, 0xFF1C0F06, 0xFF1A1202, 0xFF031B29,
            0xFF031F0E, 0xFFFFFFFF, 0xFFFFFFFF, 0xFF04221F, 0xFFFFFFFF,
            0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFF090D16
    };

    private static final Gson GSON = new Gson();
    private static final List<ThemeDef> THEMES = new ArrayList<>();
    private static final Map<String, Map<String, Integer>> CUSTOM_OVERRIDES = new LinkedHashMap<>();
    private static final Map<String, Palette> RESOLVED_CACHE = new LinkedHashMap<>();
    private static boolean overridesLoaded;

    static {
        // 保留存档及自定义色使用的 ID，材质选择由风格字段决定。
        THEMES.add(new ThemeDef(UiStyle.STONEBORN, "trm-dark",
                "STONEBORN · 深铁", "STONEBORN · Dark Iron",
                "STONEBORN", "STONEBORN", "STONEBORN 深铁", "STONEBORN Dark Iron",
                GlassEngineMode.TRM, false, 0f, 1f, 0f, 0f,
                new Palette(ForgePalette.BACKGROUND, ForgePalette.PANEL, ForgePalette.HOVER, ForgePalette.TEXT, ForgePalette.MUTED,
                        ForgePalette.GOLD, ForgePalette.GOLD_HOVER, ForgePalette.INPUT, ForgePalette.TITLE, ForgePalette.BORDER, true)));
        THEMES.add(new ThemeDef(UiStyle.COZY, "trm-light",
                "CozyUI+ · 浅色", "CozyUI+ · Light",
                "CozyUI+", "CozyUI+", "CozyUI+ 浅色", "CozyUI+ Light",
                GlassEngineMode.TRM, false, 0f, 1f, 0f, 0f,
                new Palette(CozyColors.LIGHT_BACKGROUND, CozyColors.LIGHT_PANEL, CozyColors.LIGHT_HOVER,
                        CozyColors.LIGHT_TEXT, CozyColors.LIGHT_MUTED, CozyColors.LIGHT_ACCENT, CozyColors.LIGHT_ACCENT_HOVER,
                        CozyColors.LIGHT_INPUT, CozyColors.LIGHT_TITLE, CozyColors.LIGHT_BORDER, false)));
        UiTone.setResolver(RtsTheme::resolveTone);
    }

    private RtsTheme() {}

    public static List<ThemeDef> all() {
        return Collections.unmodifiableList(THEMES);
    }

    public static ThemeDef byId(String id) {
        if (id != null) {
            for (ThemeDef t : THEMES) {
                if (t.id.equals(id)) return t;
            }
        }
        return THEMES.get(0);
    }

    public static ThemeDef active() {
        return byId(RtsConfig.uiThemeId);
    }

    public static UiStyle style() {
        return active().style;
    }

    public static boolean isStoneborn() {
        return style() == UiStyle.STONEBORN;
    }

    private static int resolveTone(UiTone tone) {
        ThemeDef theme = active();
        Palette p = resolvedPalette(theme);
        if (p != theme.base) {
            switch (tone) {
                case BACKGROUND: return p.bg;
                case TITLE: return p.nav;
                case PANEL: return p.surface;
                case RAISED: return p.plateRaised();
                case HOVER: return p.hover;
                case INPUT, FOCUSED_INPUT: return p.input;
                case WELL: return p.well();
                case BORDER: return p.border;
                case TEXT: return p.ink;
                case MUTED: return p.muted;
                case ACCENT: return p.accent;
                case ACCENT_EDGE: return p.accentHover;
            }
        }
        return theme.style.colors.applyAsInt(tone);
    }

    public static void select(String id) {
        ThemeDef t = byId(id);
        RtsConfig.uiThemeId = t.id;
        if (t.trueGlass && t.engine == GlassEngineMode.MUONIUM) {
            RtsConfig.uiGlassBlurSigma = t.defaultSigma;
            RtsConfig.uiGlassTintStrength = t.defaultTint;
            RtsConfig.uiGlassEdgeGlow = t.defaultEdgeGlow;
            RtsConfig.uiGlassBloomStrength = t.defaultBloom;
        }
        RtsConfig.save();
    }

    public static ThemeDef cycle(int delta) {
        int idx = 0;
        String cur = RtsConfig.uiThemeId;
        for (int i = 0; i < THEMES.size(); i++) {
            if (THEMES.get(i).id.equals(cur)) {
                idx = i;
                break;
            }
        }
        int next = (idx + delta % THEMES.size() + THEMES.size()) % THEMES.size();
        ThemeDef chosen = THEMES.get(next);
        select(chosen.id);
        return chosen;
    }

    public static Palette resolvedPalette() {
        return resolvedPalette(active());
    }

    public static boolean hasCustomColors(String themeId) {
        ensureOverridesLoaded();
        var overrides = CUSTOM_OVERRIDES.get(themeId);
        return overrides != null && !overrides.isEmpty();
    }

    public static Palette resolvedPalette(ThemeDef t) {
        if (!RtsConfig.uiUsePaletteOverrides) return t.base;
        ensureOverridesLoaded();
        Palette cached = RESOLVED_CACHE.get(t.id);
        if (cached != null) return cached;
        Map<String, Integer> ov = CUSTOM_OVERRIDES.get(t.id);
        Palette out = (ov == null || ov.isEmpty()) ? t.base : new Palette(
                ov.getOrDefault("bg", t.base.bg),
                ov.getOrDefault("surface", t.base.surface),
                ov.getOrDefault("hover", t.base.hover),
                ov.getOrDefault("ink", t.base.ink),
                ov.getOrDefault("muted", t.base.muted),
                ov.getOrDefault("accent", t.base.accent),
                ov.getOrDefault("accentHover", t.base.accentHover),
                ov.getOrDefault("input", t.base.input),
                ov.getOrDefault("nav", t.base.nav),
                ov.getOrDefault("border", t.base.border),
                t.base.dark
        );
        RESOLVED_CACHE.put(t.id, out);
        return out;
    }

    public static void setCustomSlot(String themeId, String slot, int argb) {
        ensureOverridesLoaded();
        Map<String, Integer> map = CUSTOM_OVERRIDES.get(themeId);
        if (map == null) {
            map = new LinkedHashMap<>();
            CUSTOM_OVERRIDES.put(themeId, map);
        }
        map.put(slot, 0xFF000000 | (argb & 0xFFFFFF));
        RESOLVED_CACHE.remove(themeId);
        persistOverrides();
    }

    public static void resetCustomSlots(String themeId) {
        ensureOverridesLoaded();
        CUSTOM_OVERRIDES.remove(themeId);
        RESOLVED_CACHE.remove(themeId);
        persistOverrides();
    }

    private static void ensureOverridesLoaded() {
        if (overridesLoaded) return;
        overridesLoaded = true;
        String raw = RtsConfig.uiCustomPaletteJson;
        if (raw == null || raw.trim().isEmpty()) return;
        try {
            Type t = new TypeToken<Map<String, Map<String, Integer>>>() {}.getType();
            Map<String, Map<String, Integer>> parsed = GSON.fromJson(raw, t);
            if (parsed != null) {
                CUSTOM_OVERRIDES.putAll(parsed);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void persistOverrides() {
        try {
            RtsConfig.uiCustomPaletteJson = CUSTOM_OVERRIDES.isEmpty() ? "" : GSON.toJson(CUSTOM_OVERRIDES);
            RtsConfig.save();
        } catch (Throwable ignored) {
        }
    }

    // ======================== 精确复刻 MuoniumPlayer GlassLook.java 数学公式（第 447-461 行） ========================

    /** 完整复刻 GlassLook.rootFactor(tint)：0.035 + 0.965 * tint^2（如 0.12 -> 0.0489 = 4.9% 晶透玻璃底色！）。 */
    public static float mpRootFactor(float tintStrength) {
        float t = clamp01(tintStrength);
        return 0.035f + 0.965f * t * t;
    }

    /** 完整复刻 GlassLook.interiorFactor(tint)：rootFactor(tint) * tint^2（如 0.12 -> 0.0007 = 0.07% 内层叠色！）。 */
    public static float mpInteriorFactor(float tintStrength) {
        float t = clamp01(tintStrength);
        return mpRootFactor(t) * t * t;
    }

    public static int withAlpha(int rgb, float alpha01) {
        int a = Math.max(0, Math.min(255, Math.round(clamp01(alpha01) * 255.0f)));
        return (a << 24) | (rgb & 0x00FFFFFF);
    }

    public static int blendColor(int c1, int c2, float ratio) {
        float t = clamp01(ratio);
        int a1 = (c1 >>> 24) & 0xFF, r1 = (c1 >> 16) & 0xFF, g1 = (c1 >> 8) & 0xFF, b1 = c1 & 0xFF;
        int a2 = (c2 >>> 24) & 0xFF, r2 = (c2 >> 16) & 0xFF, g2 = (c2 >> 8) & 0xFF, b2 = c2 & 0xFF;
        int a = Math.round(a1 + (a2 - a1) * t);
        int r = Math.round(r1 + (r2 - r1) * t);
        int g = Math.round(g1 + (g2 - g1) * t);
        int b = Math.round(b1 + (b2 - b1) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static float[] rgbToHsb(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return Color.RGBtoHSB(r, g, b, null);
    }

    public static int hsbToArgb(float h, float s, float b) {
        return 0xFF000000 | (Color.HSBtoRGB(h, clamp01(s), clamp01(b)) & 0x00FFFFFF);
    }

    public static int tierIndexFromName(String text) {
        if (text == null) return 3;
        String u = text.toUpperCase();
        for (int i = GT_TIER_NAMES.length - 1; i >= 0; i--) {
            if (u.contains(GT_TIER_NAMES[i])) return i;
        }
        return 3;
    }

    public static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    public static double smoothStep(double t) {
        double x = Math.max(0.0, Math.min(1.0, t));
        return x * x * (3.0 - 2.0 * x);
    }
}
