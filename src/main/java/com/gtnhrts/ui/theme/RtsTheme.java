package com.gtnhrts.ui.theme;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.ui.kit.theme.ClassicColors;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.kit.theme.UiTone;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;

import java.awt.Color;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToIntFunction;

/**
 * 经典暗色、STONEBORN 深铁、CozyUI+、晴空浅色与 10 槽位 HSB 自定义调色板。
 * 保留已有主题 ID、渲染接口和 GT 电压色，旧存档的自定义颜色仍按原 ID 生效。
 */
public final class RtsTheme {

    /** 主题决定资源和语义色，明暗只决定前景对比度。 */
    public enum UiStyle {
        CLASSIC("TRM UI", "classic", UiTone::classic, ClassicColors.SHADOW, ClassicColors.DANGER_BUTTON),
        STONEBORN("STONEBORN", "dark", UiTone::stoneborn, ForgePalette.ON_GOLD, ForgePalette.DANGER_BUTTON),
        COZY("CozyUI+", "light", UiTone::cozy, CozyColors.BUTTON_INK, CozyColors.LIGHT_RED),
        CLEAR("Clear", "clear", RtsTheme::clearTone, 0xFF1B2736, 0xFFB63427);

        public final String displayName;
        private final String modularId, resourcePath;
        private final ToIntFunction<UiTone> colors;
        private final int onAccent, dangerFill;

        UiStyle(String displayName, String resource, ToIntFunction<UiTone> colors, int onAccent, int dangerFill) {
            this.displayName = displayName;
            this.modularId = "gtnhrts." + resource;
            this.resourcePath = "themes/commander_" + resource + ".json";
            this.colors = colors;
            this.onAccent = onAccent;
            this.dangerFill = dangerFill;
        }
    }

    private static int clearTone(UiTone tone) {
        return switch (tone) {
            case BACKGROUND -> 0xFFEEF1F5;
            case TITLE -> 0xFFE8EDF3;
            case PANEL -> 0xFFFAFBFD;
            case RAISED, EDGE, FOCUSED_INPUT, WHITE -> 0xFFFFFFFF;
            case INPUT -> 0xFFF4F7FA;
            case WELL -> 0xFFEFF3F8;
            case HOVER -> 0xFFE3EFFC;
            case BORDER -> 0xFFBFCBDA;
            case SHADOW -> 0xFF95A6BB;
            case DISABLED -> 0xFFDFE5ED;
            case TEXT -> 0xFF1B2736;
            case SECONDARY -> 0xFF36485C;
            case MUTED -> 0xFF516174;
            case DISABLED_TEXT -> 0xFF748397;
            case ACCENT -> 0xFF0863AF;
            case ACCENT_EDGE, PRESSED -> 0xFF07589F;
            case ACCENT_FILL, SELECTED -> 0xFFDCECFD;
            case SELECTED_HOVER -> 0xFFC8E3FF;
            case OK, OK_EDGE -> 0xFF066740;
            case OK_FILL -> 0xFFDAF3E6;
            case OK_HOVER -> 0xFFC6E9D9;
            case WARN -> 0xFF814300;
            case WARN_FILL -> 0xFFFFF1D5;
            case WARN_HOVER -> 0xFFFFE4AF;
            case DANGER -> 0xFFA02D24;
            case DANGER_FILL -> 0xFFFDE7E4;
            case DANGER_HOVER -> 0xFFFFD9D4;
            case EXTRACT -> 0xFFA12D61;
            case EXTRACT_FILL -> 0xFFFDE7F2;
            case INFO -> 0xFF006E92;
            case COUNT_PLATE, COUNT, COUNT_OK, COUNT_WARN, COUNT_DANGER, COUNT_FLUID -> tone.classic();
        };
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
        /** Foreground contrast, independent of the active pack's name. */
        public final boolean dark;
        public final NameplateTokens tokens;
        private final UiStyle style;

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
            this.style = this.tokens.style != null ? this.tokens.style : dark ? UiStyle.STONEBORN : UiStyle.COZY;
            double luminance = .2126 * channel(accent >> 16) + .7152 * channel(accent >> 8) + .0722 * channel(accent);
            // For midtone custom accents there is a narrow band where only pure black reaches 4.5:1.
            this.contrastInk = luminance <= 1.05 / 4.5 - .05 ? ForgePalette.WHITE
                    : luminance < .21 ? 0xFF000000 : style.onAccent;
        }

        /** 资源包可覆盖默认材质色，手动修改的面板、悬停和输入框颜色优先。 */
        public boolean isChamfer() { return tokens.chamfer; }
        public boolean clearStyle() { return style == UiStyle.CLEAR; }
        public int disabledText() { return style.colors.applyAsInt(UiTone.DISABLED_TEXT); }
        public int frameOuter() { return tokens.frameOuter; }
        public int bevelLight() { return tokens.bevelLight; }
        public int bevelDark() { return tokens.bevelDark; }
        public int plate() {
            return surface == style.colors.applyAsInt(UiTone.PANEL) ? tokens.plate : surface;
        }
        public int plateRaised() {
            return hover == style.colors.applyAsInt(UiTone.HOVER) ? tokens.plateRaised : hover;
        }
        public int well() {
            return input == style.colors.applyAsInt(UiTone.INPUT) ? tokens.well : input;
        }
        public int rivet() { return tokens.rivet; }
        public int accentSoft() {
            int defaultAccent = style.colors.applyAsInt(UiTone.ACCENT);
            if ((accent & 0x00FFFFFF) == (defaultAccent & 0x00FFFFFF)) return tokens.accentSoft;
            return withAlpha(accent, dark ? 0.16f : 0.12f);
        }
        public int accentGlow() {
            int defaultAccent = style.colors.applyAsInt(UiTone.ACCENT);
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
            return dark || clearStyle() ? accentHover : accent;
        }

        /** 成功、警告、错误与选中态各用独立颜色。 */
        public int trmOk() { return style.colors.applyAsInt(UiTone.OK); }
        public int trmOkSoft() { return statusTint(trmOk(), ClassicColors.OK_EDGE); }
        public int trmWarn() { return style.colors.applyAsInt(UiTone.WARN); }
        public int trmWarnSoft() { return statusTint(trmWarn(), 0xFFFF9500); }
        public int trmDanger() { return style.colors.applyAsInt(UiTone.DANGER); }
        public int trmDangerFill() { return style.dangerFill; }
        public int trmDangerSoft() { return statusTint(trmDanger(), 0xFFD0533F); }
        private int statusTint(int text, int classic) {
            return style == UiStyle.CLASSIC ? withAlpha(classic, 0.18f) : withAlpha(text, dark ? 0.11f : 0.08f);
        }
        public int trmChipNeutralBg() { return blendColor(trmSurface(), ink, dark ? 0.10f : 0.075f); }
    }

    /** 各套主题的材质色回退值与相应的 commander_*.json 保持一致。 */
    public static final class NameplateTokens {
        // 减淡选中底色，保证最亮的悬停底叠上它时，经典次文字仍达到 4.5:1。
        public static final NameplateTokens DEFAULT_CLASSIC = new NameplateTokens(
                UiStyle.CLASSIC, null, true, ClassicColors.SHADOW, 0x12FFFFFF, 0x59000000,
                0xFF1E232C, ClassicColors.RAISED, ClassicColors.WELL, 0xFF3A4454,
                0x104AA3F0, 0x4D4AA3F0, ClassicColors.WARN, ClassicColors.BACKGROUND, 0x08FFFFFF);
        public static final NameplateTokens DEFAULT_DARK = new NameplateTokens(
                UiStyle.STONEBORN, null, true, ForgePalette.SHADOW, ForgePalette.BRASS, 0xA0130D08,
                ForgePalette.PANEL, ForgePalette.RAISED, ForgePalette.INPUT, ForgePalette.BRONZE,
                0x20F0BD65, 0x4DF0BD65, ForgePalette.AMBER, ForgePalette.BACKGROUND, 0x0FF8E4BE);
        public static final NameplateTokens DEFAULT_LIGHT = new NameplateTokens(
                UiStyle.COZY, null, true, CozyColors.ALT_SLOT, CozyColors.WHITE, 0x42000000,
                CozyColors.LIGHT_PANEL, CozyColors.LIGHT_HOVER, CozyColors.LIGHT_WELL, CozyColors.LIGHT_BORDER,
                0x1940357A, 0x3840357A, CozyColors.LIGHT_AMBER, CozyColors.LIGHT_BACKGROUND, 0x00000000);

        public static final NameplateTokens DEFAULT_CLEAR = new NameplateTokens(
                UiStyle.CLEAR, null, false, 0xFFBCC9D7, 0xFFFFFFFF, 0x25314965,
                0xFFFAFBFD, 0xFFFFFFFF, 0xFFF4F7FA, 0xFF9DABBB,
                0x20096CC2, 0x40096CC2, 0xFF915000, 0xFFEEF1F5, 0x070C315A);

        private static final Map<UiStyle, NameplateTokens> CACHE = new EnumMap<>(UiStyle.class);
        private final UiStyle style;
        private final JsonObject document;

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
            this(null, null, chamfer, frameOuter, bevelLight, bevelDark, plate, plateRaised, well, rivet,
                    accentSoft, accentGlow, hazardA, hazardB, gridDot);
        }

        private NameplateTokens(UiStyle style, JsonObject document, boolean chamfer, int frameOuter, int bevelLight, int bevelDark,
                                int plate, int plateRaised, int well, int rivet,
                                int accentSoft, int accentGlow, int hazardA, int hazardB, int gridDot) {
            this.style = style;
            this.document = document;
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

        public static synchronized void invalidateCache() {
            CACHE.clear();
        }

        /** 保留旧的深铁和浅色二选一接口。新调用直接指定风格。 */
        public static NameplateTokens forTheme(boolean dark) {
            return forTheme(dark ? UiStyle.STONEBORN : UiStyle.COZY);
        }

        public static synchronized NameplateTokens forTheme(UiStyle style) {
            return CACHE.computeIfAbsent(style, NameplateTokens::loadFromJson);
        }

        private static NameplateTokens loadFromJson(UiStyle theme) {
            NameplateTokens fallback = switch (theme) {
                case CLASSIC -> DEFAULT_CLASSIC;
                case STONEBORN -> DEFAULT_DARK;
                case COZY -> DEFAULT_LIGHT;
                case CLEAR -> DEFAULT_CLEAR;
            };
            JsonObject obj = readThemeJson(theme.resourcePath);
            if (obj == null) return fallback;
            String style = readString(obj, "cornerStyle", "chamfer");
            boolean chamfer = !"round".equalsIgnoreCase(style);
            return new NameplateTokens(
                    theme, obj, chamfer,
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

        /** 没有 ModularUI 实例的控件也读取同一份资源，部分覆盖的 JSON 按槽回退。 */
        private int widget(String group, String key, int fallback) {
            JsonElement widget = document == null ? null : document.get(group);
            return widget != null && widget.isJsonObject() ? readColor(widget.getAsJsonObject(), key, fallback) : fallback;
        }

        private Palette fallback(Palette p) {
            var result = new Palette(widget("panel", "color", p.bg), widget("button", "color", p.surface),
                    widget("button:hover", "color", p.hover), widget("panel", "textColor", p.ink),
                    widget("panel", "iconColor", p.muted), widget("button", "iconColor", p.accent),
                    widget("button:hover", "iconColor", p.accentHover), widget("textField", "color", p.input),
                    widget("toggleButton", "color", p.nav), widget("scrollbar", "color", p.border), p.dark, this);
            // 默认主题保持原有引用，避免切换自定义或重载相同内容时无谓重建控件。
            if (!Objects.equals(document, p.tokens.document)) return result;
            for (String key : PALETTE_SLOTS) if (p.slot(key) != result.slot(key)) return result;
            return p;
        }

        private static JsonObject readThemeJson(String relPath) {
            // 直接调用资源管理器，让重映射后的客户端也能读取玩家启用的资源包。
            try {
                var mc = Minecraft.getMinecraft();
                if (mc != null && mc.getResourceManager() != null) {
                    var location = new ResourceLocation("gtnhrts", relPath);
                    try (var in = mc.getResourceManager().getResource(location).getInputStream()) {
                        var obj = parseObject(in);
                        if (obj != null) return obj;
                    }
                }
            } catch (IOException | LinkageError | RuntimeException ignored) {
                // 无客户端的测试、初始化或资源包不完整时使用内置文件。
            }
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
            this(base.style, id, name, nameEn, shortName, shortNameEn,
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

        public String modularId() {
            return style.modularId;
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

    public static final String[] PALETTE_SLOTS = SavedPalettes.SLOTS.toArray(String[]::new);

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
    private static String overridesSource;
    private static boolean overridesEnabled;

    static {
        // 保留存档及自定义色使用的 ID，材质选择由风格字段决定。
        THEMES.add(new ThemeDef(UiStyle.CLASSIC, RtsConfig.DEFAULT_UI_THEME_ID,
                "TRM UI · 经典暗色", "TRM UI · Classic Dark",
                "经典暗色", "Classic Dark", "经典暗色", "Classic Dark",
                GlassEngineMode.TRM, false, 0f, 1f, 0f, 0f,
                new Palette(ClassicColors.BACKGROUND, ClassicColors.PANEL, ClassicColors.HOVER,
                        ClassicColors.TEXT, ClassicColors.MUTED, ClassicColors.ACCENT, ClassicColors.ACCENT_HOVER,
                        ClassicColors.INPUT, ClassicColors.TITLE, ClassicColors.BORDER, true,
                        NameplateTokens.forTheme(UiStyle.CLASSIC))));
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
        THEMES.add(new ThemeDef(UiStyle.CLEAR, "trm-clear",
                "晴空 · 浅色", "Clear · Light", "晴空浅色", "Clear Light", "晴空浅色", "Clear Light",
                GlassEngineMode.TRM, false, 0f, 1f, 0f, 0f,
                new Palette(clearTone(UiTone.BACKGROUND), clearTone(UiTone.PANEL), clearTone(UiTone.HOVER),
                        clearTone(UiTone.TEXT), clearTone(UiTone.MUTED), clearTone(UiTone.ACCENT),
                        clearTone(UiTone.ACCENT_EDGE), clearTone(UiTone.INPUT), clearTone(UiTone.TITLE),
                        clearTone(UiTone.BORDER), false, NameplateTokens.forTheme(UiStyle.CLEAR))));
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

    /** 资源重载只丢弃派生色板。此处不读材质、不触发绘制，下一次访问再解析。 */
    public static void invalidateResources() {
        NameplateTokens.invalidateCache();
        RESOLVED_CACHE.clear();
    }

    public static boolean hasCustomColors(String themeId) {
        ensureOverridesLoaded();
        var overrides = CUSTOM_OVERRIDES.get(themeId);
        return overrides != null && !overrides.isEmpty();
    }

    public static Palette resolvedPalette(ThemeDef t) {
        if (overridesEnabled != RtsConfig.uiUsePaletteOverrides) {
            overridesEnabled = RtsConfig.uiUsePaletteOverrides;
            RESOLVED_CACHE.clear();
        }
        if (overridesEnabled) ensureOverridesLoaded();
        Palette cached = RESOLVED_CACHE.get(t.id);
        if (cached != null) return cached;
        Palette preset = NameplateTokens.forTheme(t.style).fallback(t.base);
        var ov = overridesEnabled ? CUSTOM_OVERRIDES.get(t.id) : null;
        Palette out = ov == null || ov.isEmpty() ? preset : applyColors(preset, ov);
        RESOLVED_CACHE.put(t.id, out);
        return out;
    }

    /** 调用方缓存合成结果。只覆盖玩家实际保存的槽，其余颜色和材质取当前资源包。 */
    public static Palette withOverrides(Palette resource) {
        if (!RtsConfig.uiUsePaletteOverrides) return resource;
        ensureOverridesLoaded();
        var colors = CUSTOM_OVERRIDES.get(active().id);
        return colors == null || colors.isEmpty() ? resource : applyColors(resource, colors);
    }

    private static Palette applyColors(Palette base, Map<String, Integer> colors) {
        return new Palette(colors.getOrDefault("bg", base.bg), colors.getOrDefault("surface", base.surface),
                colors.getOrDefault("hover", base.hover), colors.getOrDefault("ink", base.ink),
                colors.getOrDefault("muted", base.muted), colors.getOrDefault("accent", base.accent),
                colors.getOrDefault("accentHover", base.accentHover), colors.getOrDefault("input", base.input),
                colors.getOrDefault("nav", base.nav), colors.getOrDefault("border", base.border), base.dark, base.tokens);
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
        String raw = RtsConfig.uiCustomPaletteJson;
        if (Objects.equals(raw, overridesSource)) return;
        // 控件可能比配置更早创建，加载配置后也要重新绑定已有的颜色引用。
        CUSTOM_OVERRIDES.clear();
        RESOLVED_CACHE.clear();
        CUSTOM_OVERRIDES.putAll(SavedPalettes.read(raw));
        overridesSource = raw;
    }

    private static void persistOverrides() {
        try {
            overridesSource = RtsConfig.uiCustomPaletteJson = CUSTOM_OVERRIDES.isEmpty() ? "" : GSON.toJson(CUSTOM_OVERRIDES);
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
