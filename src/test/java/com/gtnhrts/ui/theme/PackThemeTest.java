package com.gtnhrts.ui.theme;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.core.control.UiControlRole;
import com.gtnhrts.ui.core.control.UiControlState;
import com.gtnhrts.ui.kit.theme.BlueprintLibraryStyle;
import com.gtnhrts.ui.kit.theme.BottomPanelCraftStyle;
import com.gtnhrts.ui.kit.theme.BottomPanelGridStyle;
import com.gtnhrts.ui.kit.theme.BottomPanelToolStyle;
import com.gtnhrts.ui.kit.theme.ClassicColors;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.kit.theme.RtsMainlineTheme;
import com.gtnhrts.ui.kit.theme.UiControlVisualStyle;
import com.gtnhrts.ui.kit.theme.UiTone;
import com.gtnhrts.ui.kit.theme.WindowButtonStyle;
import com.gtnhrts.ui.kit.theme.WindowTextBoxStyle;
import com.gtnhrts.ui.planner.PlannerTheme;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PackThemeTest {
    @Test void lightIsTheDefaultAndTheTwoPackIdsKeepTheirColors() {
        assertEquals(List.of("trm-clear", "classic-dark", "trm-dark", "trm-light"), RtsTheme.all().stream().map(t -> t.id).toList());
        assertEquals(List.of("浅色", "暗色", "深铁", "像素"), RtsTheme.all().stream().map(t -> t.name).toList());
        assertEquals(List.of("Light", "Dark", "Dark Iron", "Pixel"), RtsTheme.all().stream().map(t -> t.nameEn).toList());
        var first = RtsTheme.all().get(0);
        assertEquals(RtsConfig.DEFAULT_UI_THEME_ID, first.id);
        assertSame(first, RtsTheme.byId(null));
        assertSame(first, RtsTheme.byId("unknown-legacy-id"));
        checkPreset("classic-dark", RtsTheme.UiStyle.CLASSIC, "gtnhrts.classic", 0xFF171B22, 0xFF4AA3F0,
                RtsTheme.NameplateTokens.DEFAULT_CLASSIC);
        checkPreset("trm-dark", RtsTheme.UiStyle.STONEBORN, "gtnhrts.dark", 0xFF211C19, 0xFFF0BD65,
                RtsTheme.NameplateTokens.DEFAULT_DARK);
        checkPreset("trm-light", RtsTheme.UiStyle.COZY, "gtnhrts.light", 0xFFBBBCBF, 0xFF40357A,
                RtsTheme.NameplateTokens.DEFAULT_LIGHT);
        checkPreset("trm-clear", RtsTheme.UiStyle.CLEAR, "gtnhrts.clear", 0xFFEEF1F5, 0xFF0863AF,
                RtsTheme.NameplateTokens.DEFAULT_CLEAR);
        assertFalse(RtsTheme.byId("trm-clear").base.isChamfer());
    }

    private static void checkPreset(String id, RtsTheme.UiStyle style, String modularId, int bg, int accent,
                                    RtsTheme.NameplateTokens fallback) {
        var theme = RtsTheme.byId(id);
        assertEquals(style, theme.style);
        assertEquals(theme.nameEn, theme.style.displayName);
        assertEquals(modularId, theme.modularId());
        assertFalse(theme.trueGlass);
        var p = theme.base;
        assertEquals(style == RtsTheme.UiStyle.CLASSIC || style == RtsTheme.UiStyle.STONEBORN, p.dark);
        assertEquals(bg, p.bg);
        assertEquals(accent, p.accent);
        assertEquals(fallback.plate, p.plate());
        assertEquals(fallback.plateRaised, p.plateRaised());
        assertEquals(fallback.well, p.well());
        assertEquals(fallback.accentGlow, p.accentGlow());
        assertEquals(fallback.accentSoft, p.trmAccentSoft());
    }

    @Test void modularThemesMatchAllTenPaletteSlotsAcrossResourceReloads() throws IOException {
        var catalog = resource("themes.json");
        RtsTheme.NameplateTokens.invalidateCache();
        for (var theme : RtsTheme.all()) {
            var file = catalog.get(theme.modularId()).getAsString();
            assertTrue(file.startsWith("gtnhrts:commander_"));
            var document = resource("themes/" + file.substring("gtnhrts:".length()) + ".json");
            var p = theme.base;
            checkColor(document, "panel", "color", p.bg);
            checkColor(document, "panel", "textColor", p.ink);
            checkColor(document, "panel", "iconColor", p.muted);
            checkColor(document, "button", "color", p.surface);
            checkColor(document, "button", "iconColor", p.accent);
            checkColor(document, "button:hover", "color", p.hover);
            checkColor(document, "button:hover", "iconColor", p.accentHover);
            checkColor(document, "textField", "color", p.input);
            checkColor(document, "toggleButton", "color", p.nav);
            checkColor(document, "scrollbar", "color", p.border);
            var tokens = RtsTheme.NameplateTokens.forTheme(theme.style);
            assertEquals(p.frameOuter(), tokens.frameOuter);
            assertEquals(p.plateRaised(), tokens.plateRaised);
            assertEquals(p.accentSoft(), tokens.accentSoft);
        }
    }

    private static JsonObject resource(String path) throws IOException {
        try (var in = PackThemeTest.class.getResourceAsStream("/assets/gtnhrts/" + path)) {
            assertNotNull(in, path);
            return new JsonParser().parse(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static void checkColor(JsonObject document, String widget, String key, int expected) {
        String hex = document.getAsJsonObject(widget).get(key).getAsString();
        assertEquals(expected, Long.decode(hex).intValue(), widget + "." + key);
    }

    private static URL[] themePaths() {
        return new URL[]{RtsTheme.class.getProtectionDomain().getCodeSource().getLocation(),
                UiTone.class.getProtectionDomain().getCodeSource().getLocation(),
                JsonParser.class.getProtectionDomain().getCodeSource().getLocation()};
    }

    @Test void uiKitAndClientCanInitializeInEitherOrder() throws Exception {
        // 使用全新的静态字段，避免其他测试已加载的类掩盖初始化顺序问题。
        for (boolean kitFirst : new boolean[]{true, false}) {
            try (var loader = new URLClassLoader(themePaths(), ClassLoader.getPlatformClassLoader())) {
                if (!kitFirst) Class.forName(RtsTheme.class.getName(), true, loader);
                var kit = Class.forName(RtsMainlineTheme.class.getName(), true, loader);
                var text = kit.getField("PRIMARY_TEXT").get(null);
                var argb = text.getClass().getMethod("toArgb");
                assertEquals(kitFirst ? ClassicColors.TEXT : RtsTheme.byId("trm-clear").base.ink, argb.invoke(text));
                Class.forName(RtsTheme.class.getName(), true, loader);
                var config = Class.forName(RtsConfig.class.getName(), true, loader);
                assertEquals(RtsTheme.byId("trm-clear").base.ink, argb.invoke(text));
                config.getField("uiThemeId").set(null, "trm-light");
                assertEquals(CozyColors.LIGHT_TEXT, argb.invoke(text));
            }
        }
    }

    @Test void reloadingAPartialPackRefreshesOnlyUnmodifiedSlotsAndReadsOnce() throws Exception {
        var reads = new AtomicInteger();
        try (var loader = new URLClassLoader(themePaths(), ClassLoader.getPlatformClassLoader()) {
            @Override public InputStream getResourceAsStream(String name) {
                if (!name.equals("assets/gtnhrts/themes/commander_classic.json")) return super.getResourceAsStream(name);
                String color = reads.incrementAndGet() == 1 ? "#132435" : "#364758";
                String json = "{\"frameOuter\":\"" + color + "\",\"panel\":{\"color\":\"" + color
                        + "\"},\"button\":{\"iconColor\":\"#123456\"}}";
                return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
            }
        }) {
            var config = Class.forName(RtsConfig.class.getName(), true, loader);
            config.getField("uiThemeId").set(null, "classic-dark");
            config.getField("uiCustomPaletteJson").set(null, "{\"classic-dark\":{\"accent\":-111}}");
            var themes = Class.forName(RtsTheme.class.getName(), true, loader);
            var resolve = themes.getMethod("resolvedPalette");
            var initial = resolve.invoke(null);
            var type = initial.getClass();
            assertEquals(0xFF132435, type.getField("bg").getInt(initial));
            assertEquals(-111, type.getField("accent").getInt(initial));
            assertSame(initial, resolve.invoke(null));
            var invalidate = themes.getMethod("invalidateResources");
            invalidate.invoke(null);
            invalidate.invoke(null);
            assertEquals(1, reads.get());
            var current = resolve.invoke(null);
            assertNotSame(initial, current);
            assertEquals(0xFF364758, type.getField("bg").getInt(current));
            assertEquals(0xFF364758, type.getMethod("frameOuter").invoke(current));
            assertEquals(ClassicColors.INPUT, type.getField("input").getInt(current));
            assertEquals(-111, type.getField("accent").getInt(current));
            assertSame(current, resolve.invoke(null));
            config.getField("uiUsePaletteOverrides").setBoolean(null, false);
            var preset = resolve.invoke(null);
            assertEquals(0xFF364758, type.getField("bg").getInt(preset));
            assertEquals(0xFF123456, type.getField("accent").getInt(preset));
            assertSame(preset, resolve.invoke(null));
            config.getField("uiUsePaletteOverrides").setBoolean(null, true);
            assertEquals(-111, type.getField("accent").getInt(resolve.invoke(null)));
            assertEquals(2, reads.get());
        }
    }

    @Test void modularPaletteKeepsEveryResourceSlotExceptSavedOverrides() {
        var originalId = RtsConfig.uiThemeId;
        var originalJson = RtsConfig.uiCustomPaletteJson;
        boolean enabled = RtsConfig.uiUsePaletteOverrides;
        try {
            RtsConfig.uiThemeId = "classic-dark";
            RtsConfig.uiCustomPaletteJson = "{\"classic-dark\":{\"accent\":-123}}";
            var resource = new RtsTheme.Palette(-1, -2, -3, -4, -5, -6, -7, -8, -9, -10, true,
                    RtsTheme.NameplateTokens.forTheme(RtsTheme.UiStyle.CLASSIC));
            RtsConfig.uiUsePaletteOverrides = true;
            var result = RtsTheme.withOverrides(resource);
            assertSame(resource.tokens, result.tokens);
            for (String key : RtsTheme.PALETTE_SLOTS) {
                assertEquals(key.equals("accent") ? -123 : resource.slot(key), result.slot(key), key);
            }
            RtsConfig.uiUsePaletteOverrides = false;
            assertSame(resource, RtsTheme.withOverrides(resource));
        } finally {
            RtsConfig.uiThemeId = originalId;
            RtsConfig.uiCustomPaletteJson = originalJson;
            RtsConfig.uiUsePaletteOverrides = enabled;
        }
    }

    @Test void loadedOverridesFollowEachStyleAndPresetSwitchWithoutRecreatingWidgets() {
        String previous = RtsConfig.uiThemeId;
        String previousColors = RtsConfig.uiCustomPaletteJson;
        boolean enabled = RtsConfig.uiUsePaletteOverrides;
        try {
            var accent = UiTone.ACCENT.color;
            RtsConfig.uiUsePaletteOverrides = true;
            RtsConfig.uiCustomPaletteJson = "";
            assertEquals(RtsTheme.active().base.accent, accent.toArgb());
            RtsConfig.uiCustomPaletteJson = "{\"classic-dark\":{\"accent\":-111,\"hover\":-444},"
                    + "\"trm-dark\":{\"accent\":-222,\"hover\":-555},\"trm-light\":{\"accent\":-333,\"hover\":-666}}";
            for (int i : new int[]{0, 1, 2, 0, 2, 1}) {
                var theme = RtsTheme.byId(List.of("classic-dark", "trm-dark", "trm-light").get(i));
                RtsConfig.uiThemeId = theme.id;
                assertTrue(RtsTheme.hasCustomColors(theme.id));
                assertEquals(-111 * (i + 1), accent.toArgb());
                assertEquals(-111 * (i + 4), UiTone.RAISED.color.toArgb());
                assertEquals(theme.base.frameOuter(), RtsTheme.resolvedPalette().frameOuter());
                assertEquals(theme.base.trmOk(), UiTone.OK.color.toArgb());
                RtsConfig.uiUsePaletteOverrides = false;
                assertSame(theme.base, RtsTheme.resolvedPalette());
                assertEquals(theme.base.accent, accent.toArgb());
                RtsConfig.uiUsePaletteOverrides = true;
            }
        } finally {
            RtsConfig.uiCustomPaletteJson = previousColors;
            RtsConfig.uiThemeId = previous;
            RtsConfig.uiUsePaletteOverrides = enabled;
        }
    }

    @Test void classicOverridesKeepTheBlueGrayFrameAndLeavePackIdsUntouched() {
        String previous = RtsConfig.uiThemeId;
        String previousColors = RtsConfig.uiCustomPaletteJson;
        boolean overrides = RtsConfig.uiUsePaletteOverrides;
        try {
            RtsConfig.uiUsePaletteOverrides = true;
            RtsConfig.uiThemeId = "classic-dark";
            RtsConfig.uiCustomPaletteJson = "";
            var iron = RtsTheme.resolvedPalette(RtsTheme.byId("trm-dark"));
            var light = RtsTheme.resolvedPalette(RtsTheme.byId("trm-light"));
            RtsTheme.setCustomSlot("classic-dark", "accent", 0xFF77DDEE);
            var p = RtsTheme.resolvedPalette();
            assertEquals(0xFF77DDEE, UiTone.ACCENT.color.toArgb());
            assertEquals(0x77DDEE, p.accentSoft() & 0xFFFFFF);
            assertEquals(0xFF1E232C, p.plate());
            assertEquals(0xFF262D38, p.plateRaised());
            assertEquals(0xFF12161C, p.well());
            assertEquals(0xFF3FD08B, p.trmOk());
            assertEquals(0xFFFFB240, p.trmWarn());
            assertEquals(0xFFF18C7D, p.trmDanger());
            assertSame(iron, RtsTheme.resolvedPalette(RtsTheme.byId("trm-dark")));
            assertSame(light, RtsTheme.resolvedPalette(RtsTheme.byId("trm-light")));
        } finally {
            RtsTheme.resetCustomSlots("classic-dark");
            RtsConfig.uiCustomPaletteJson = previousColors;
            RtsConfig.uiThemeId = previous;
            RtsConfig.uiUsePaletteOverrides = overrides;
        }
    }

    @Test void textAndStatusColorsRemainLegibleOverNeutralAndTintedSurfaces() {
        for (var theme : RtsTheme.all()) {
            var p = theme.base;
            for (int back : new int[]{p.bg, p.surface, p.hover, p.input, p.nav, p.plateRaised(), p.well(), p.trmSurface()}) {
                readable(back, p.ink, p.muted, p.accent, p.accentHover, p.trmOk(), p.trmWarn(), p.trmDanger());
                readable(over(back, p.trmAccentSoft()), p.ink, p.muted, p.trmAccentText());
                readable(over(back, p.trmOkSoft()), p.ink, p.trmOk());
                readable(over(back, p.trmWarnSoft()), p.ink, p.trmWarn());
                readable(over(back, p.trmDangerSoft()), p.ink, p.trmDanger());
            }
            readable(p.accent, p.onAccent());
            readable(p.accentHover, p.onAccent());
            readable(p.trmDangerFill(), ForgePalette.WHITE);
        }
    }

    @Test void smallLabelsRemainReadableOverTexturedBackgrounds() {
        // Actual pack texels. The CozyUI+ tab and input include the renderer's tint.
        var light = RtsTheme.byId("trm-light").base;
        int tab = 0xFF9FA0A3, selectedTab = 0xFFB3B2C1, search = 0xFFA9A9AC, panel = 0xFFBBBCBF;
        readable(tab, light.ink, light.muted);
        readable(selectedTab, light.trmAccentText());
        readable(search, RtsTheme.blendColor(search, light.muted, .88f));
        readable(panel, RtsTheme.blendColor(panel, light.muted, .84f),
                RtsTheme.blendColor(panel, light.trmOk(), .76f));

        var dark = RtsTheme.byId("trm-dark").base;
        readable(ForgePalette.TITLE, ForgePalette.BRASS);
        readable(ForgePalette.METAL, dark.ink, dark.muted, dark.accent, dark.trmOk(), dark.trmWarn(), dark.trmDanger());
        for (int back : new int[]{dark.bg, dark.input, dark.hover, dark.trmSurface(), ForgePalette.SLOT}) {
            readable(back, RtsTheme.blendColor(back, dark.muted, .76f),
                    RtsTheme.blendColor(back, dark.trmOk(), .76f));
        }
        readable(ForgePalette.SELECTED, ForgePalette.GOLD, ForgePalette.TEXT);
        readable(ClassicColors.SELECTED, ClassicColors.ACCENT, ClassicColors.TEXT);
        readable(ClassicColors.SELECTED_HOVER, ClassicColors.ACCENT_HOVER, ClassicColors.DISABLED_TEXT);
        readable(ClassicColors.OK_HOVER, ClassicColors.OK);
        readable(ClassicColors.WARN_HOVER, ClassicColors.WARN);
        readable(ClassicColors.DANGER_HOVER, ClassicColors.DANGER);
    }

    @Test void customColorsAlsoReachRaisedSurfacesAndMidtoneAccentsKeepReadableText() {
        var p = RtsTheme.byId("trm-dark").base;
        for (int gray = 0; gray <= 255; gray++) {
            int accent = 0xFF000000 | gray * 0x010101;
            var custom = new RtsTheme.Palette(p.bg, 0xFF43112D, 0xFF672747, p.ink, p.muted,
                    accent, p.accentHover, 0xFF140A11, p.nav, p.border, p.dark);
            assertEquals(custom.surface, custom.plate());
            assertEquals(custom.hover, custom.plateRaised());
            assertEquals(custom.input, custom.well());
            assertEquals(gray * 0x010101, custom.accentSoft() & 0xFFFFFF);
            readable(accent, custom.onAccent());
        }
    }

    @Test void buttonGradientsAndSecondaryWindowsUseTheCorrectForeground() {
        for (int base : new int[]{ForgePalette.BUTTON, ForgePalette.BUTTON_BASE,
                ForgePalette.BUTTON_HOVER, ForgePalette.BUTTON_HOVER_BASE}) {
            readable(base, ForgePalette.BUTTON_INK);
        }
        readable(ForgePalette.BUTTON_DISABLED, ForgePalette.DISABLED_TEXT);
        for (int base : new int[]{CozyColors.BUTTON, CozyColors.BUTTON_BASE,
                CozyColors.BUTTON_HOVER, CozyColors.BUTTON_HOVER_BASE}) {
            readable(base, CozyColors.BUTTON_INK);
        }
        readable(CozyColors.BUTTON_DISABLED, CozyColors.DISABLED_TEXT);
        for (int base : new int[]{PlannerTheme.FRAME, PlannerTheme.TILE, PlannerTheme.KEY, PlannerTheme.KEY_HOVER})
            readable(base, PlannerTheme.INK, PlannerTheme.MUTED, PlannerTheme.GOLD, PlannerTheme.SELECTION,
                    PlannerTheme.OK_INK, PlannerTheme.RED_INK, PlannerTheme.AMBER_INK);
    }

    @Test void liveWidgetsResolveTheCurrentStyleEvenAfterMultipleSwitches() {
        String oldId = RtsConfig.uiThemeId;
        boolean custom = RtsConfig.uiUsePaletteOverrides;
        var text = WindowButtonStyle.text(true);
        var faded = text.withAlpha(0x77);
        int hash = text.hashCode();
        try {
            RtsConfig.uiUsePaletteOverrides = false;
            for (String id : List.of("classic-dark", "trm-dark", "trm-light", "trm-dark", "classic-dark")) {
                RtsConfig.uiThemeId = id;
                var p = RtsTheme.active().base;
                assertEquals(id.equals("trm-dark"), RtsTheme.isStoneborn());
                assertEquals(p.ink, text.toArgb());
                assertEquals(p.ink & 0xFFFFFF | 0x77000000, faded.toArgb());
                assertEquals(hash, text.hashCode());
                assertEquals(p.accent, UiTone.ACCENT.color.toArgb());
                assertEquals(p.trmDanger(), UiTone.DANGER.color.toArgb());
                checkActiveControls();
            }
        } finally {
            RtsConfig.uiThemeId = oldId;
            RtsConfig.uiUsePaletteOverrides = custom;
        }
    }

    private static void checkActiveControls() {
        for (boolean hover : new boolean[]{false, true})
            readable(WindowButtonStyle.background(hover).toArgb(), WindowButtonStyle.text(true).toArgb(),
                    WindowButtonStyle.text(false).toArgb());
        readable(WindowTextBoxStyle.BACKGROUND.toArgb(), WindowTextBoxStyle.TEXT.toArgb(),
                WindowTextBoxStyle.PLACEHOLDER.toArgb());
        readable(BlueprintLibraryStyle.SEARCH_FOCUSED_BACKGROUND.toArgb(),
                BlueprintLibraryStyle.SEARCH_TEXT.toArgb(), BlueprintLibraryStyle.SEARCH_PLACEHOLDER_TEXT.toArgb());
        // A white item is the worst case for the dark count plate on any theme.
        readable(over(0xFFFFFFFF, RtsMainlineTheme.SLOT_COUNT_BACKGROUND.toArgb()),
                BottomPanelCraftStyle.SLOT_COUNT.toArgb(), BottomPanelGridStyle.STORAGE.countText.toArgb(),
                BottomPanelGridStyle.RECENT_FLUID_COUNT.toArgb(), BottomPanelToolStyle.PIN_COUNT_EMPTY.toArgb(),
                BottomPanelToolStyle.PIN_COUNT_AVAILABLE.toArgb());
        for (var role : UiControlRole.values()) {
            for (var state : List.of(UiControlState.enabled(), new UiControlState(true, true, false, false, ""),
                    UiControlState.enabled().withInteraction(true, false, false),
                    UiControlState.enabled().withInteraction(true, false, true))) {
                var style = UiControlVisualStyle.resolve(role, state);
                readable(style.getBackground().toArgb(), style.getText().toArgb());
            }
        }
    }

    private static int over(int background, int tint) {
        return RtsTheme.blendColor(background, tint | 0xFF000000, (tint >>> 24) / 255f);
    }

    private static void readable(int background, int... foregrounds) {
        double b = luminance(background);
        for (int foreground : foregrounds) {
            double f = luminance(foreground);
            double contrast = (Math.max(b, f) + .05) / (Math.min(b, f) + .05);
            assertTrue(contrast >= 4.5, () -> String.format("%08X on %08X = %.3f", foreground, background, contrast));
        }
    }

    private static double luminance(int rgb) {
        return .2126 * channel(rgb >> 16) + .7152 * channel(rgb >> 8) + .0722 * channel(rgb);
    }

    private static double channel(int value) {
        double x = (value & 255) / 255d;
        return x <= .04045 ? x / 12.92 : Math.pow((x + .055) / 1.055, 2.4);
    }
}
