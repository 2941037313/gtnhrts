package com.gtnhrts.ui.theme;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.core.control.UiControlRole;
import com.gtnhrts.ui.core.control.UiControlState;
import com.gtnhrts.ui.kit.theme.BlueprintLibraryStyle;
import com.gtnhrts.ui.kit.theme.BottomPanelCraftStyle;
import com.gtnhrts.ui.kit.theme.BottomPanelGridStyle;
import com.gtnhrts.ui.kit.theme.BottomPanelToolStyle;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.kit.theme.RtsMainlineTheme;
import com.gtnhrts.ui.kit.theme.UiControlVisualStyle;
import com.gtnhrts.ui.kit.theme.UiTone;
import com.gtnhrts.ui.kit.theme.WindowButtonStyle;
import com.gtnhrts.ui.kit.theme.WindowTextBoxStyle;
import com.gtnhrts.ui.planner.PlannerTheme;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PackThemeTest {
    @Test void bothSavedIdsKeepTheCorrectArtAndFallbackColors() {
        assertEquals(List.of("trm-dark", "trm-light"), RtsTheme.all().stream().map(t -> t.id).toList());
        for (var theme : RtsTheme.all()) {
            assertEquals(theme.id.equals("trm-dark") ? RtsTheme.UiStyle.STONEBORN : RtsTheme.UiStyle.COZY, theme.style);
            assertTrue(theme.name.startsWith(theme.style.displayName));
            assertTrue(theme.nameEn.startsWith(theme.style.displayName));
            var p = theme.base;
            assertEquals(p.dark ? 0xFF211C19 : 0xFFBBBCBF, p.bg);
            assertEquals(p.dark ? 0xFFF0BD65 : 0xFF40357A, p.accent);
            var fallback = p.dark ? RtsTheme.NameplateTokens.DEFAULT_DARK : RtsTheme.NameplateTokens.DEFAULT_LIGHT;
            assertEquals(fallback.plate, p.plate());
            assertEquals(fallback.plateRaised, p.plateRaised());
            assertEquals(fallback.well, p.well());
            assertEquals(fallback.accentGlow, p.accentGlow());
            assertEquals(fallback.accentSoft, p.trmAccentSoft());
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
            for (String id : List.of("trm-dark", "trm-light", "trm-dark")) {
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
        // A white item is the worst case for the dark count plate on either pack.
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
