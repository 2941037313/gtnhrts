package com.gtnhrts.rts.test.ui.core.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.core.theme.ThemeContrast;
import com.gtnhrts.rts.ui.core.theme.ThemeDefinition;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.core.theme.ThemeResolution;
import com.gtnhrts.rts.ui.core.theme.ThemeResolver;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class UiThemeContrastTest {

    @Test
    void relativeLuminanceRatioVectorsAreExact() {
        assertEquals(1.0d, ThemeContrast.ratio(0xFF123456, 0xFF123456), 1.0e-12d);
        assertEquals(1.0d, ThemeContrast.ratio(0xFF000000, 0xFF000000), 1.0e-12d);
        assertEquals(21.0d, ThemeContrast.ratio(0xFF000000, 0xFFFFFFFF), 1.0e-9d);
        assertEquals(21.0d, ThemeContrast.ratio(0xFFFFFFFF, 0xFF000000), 1.0e-9d);
        assertEquals(ThemeContrast.ratio(0xFF4FA3FF, 0xFF171C24),
                ThemeContrast.ratio(0xFF171C24, 0xFF4FA3FF), 1.0e-12d);
        assertTrue(ThemeContrast.ratio(0xFF171C24, 0xFF10141A) > 1.0d);
        assertEquals(4.5d, ThemeContrast.TEXT_MIN_RATIO);
        assertEquals(3.0d, ThemeContrast.COMPONENT_MIN_RATIO);
        assertTrue(ThemeContrast.ratio(0xFF000000, 0xFFFFFFFF) >= ThemeContrast.TEXT_MIN_RATIO);
        assertTrue(ThemeContrast.ratio(0xFF000000, 0xFFFFFFFF) >= ThemeContrast.COMPONENT_MIN_RATIO);
    }

    @Test
    void defaultAndLightPalettesPassAllFrozenPairs() {
        assertTrue(ThemeContrast.failures(DefaultThemes.defaultTokens()).isEmpty());
        assertTrue(ThemeContrast.failures(DefaultThemes.lightTokens()).isEmpty());
        assertTrue(ThemeContrast.passes(DefaultThemes.defaultTokens()));
        assertTrue(ThemeContrast.passes(DefaultThemes.lightTokens()));
        assertFalse(ThemeContrast.passes(null));
    }

    @Test
    void lowTextContrastRejectsWholeThemeAndFallsBackToDefault() {
        ThemeDefinition definition = new ThemeDefinition(
                "low-text", "rts.ui.theme.custom.name", true,
                Map.of(ThemeKeys.TEXT, 0xFF171C24, ThemeKeys.BG_PANEL, 0xFF171C24),
                Map.of(), true, true);
        ThemeResolution result = ThemeResolver.resolve(DefaultThemes.defaultTokens(), definition);
        assertFalse(result.accepted());
        assertEquals("RTS-UI-005", result.code());
        assertEquals("rts.ui.theme.contrastLow", result.messageKey());
        assertEquals(DefaultThemes.defaultTokens(), result.tokens());
        assertNotEquals(0xFF171C24, result.tokens().colors().get(ThemeKeys.TEXT));
        assertFalse(ThemeContrast.passes(new ThemeTokens(
                "low-text", true,
                with(DefaultThemes.defaultTokens().colors(), ThemeKeys.TEXT, 0xFF171C24),
                DefaultThemes.defaultTokens().metrics(), true, true)));
    }

    @Test
    void lowComponentContrastAlsoRejectsEvenWhenTextPairsPass() {
        ThemeDefinition definition = new ThemeDefinition(
                "low-accent", "rts.ui.theme.custom.name", false,
                Map.of(ThemeKeys.ACCENT, 0xFF171C24), Map.of(), true, true);
        ThemeResolution result = ThemeResolver.resolve(DefaultThemes.defaultTokens(), definition);
        assertFalse(result.accepted());
        assertEquals("RTS-UI-005", result.code());
        assertEquals("rts.ui.theme.contrastLow", result.messageKey());
        assertEquals(DefaultThemes.defaultTokens(), result.tokens());
        ThemeTokens candidate = new ThemeTokens("low-accent", true,
                with(DefaultThemes.defaultTokens().colors(), ThemeKeys.ACCENT, 0xFF171C24),
                DefaultThemes.defaultTokens().metrics(), true, true);
        List<String> failures = ThemeContrast.failures(candidate);
        assertTrue(failures.contains("low:accent/bg.panel"));
        assertFalse(failures.stream().anyMatch(item -> item.startsWith("low:text")));
    }

    private static Map<String, Integer> with(Map<String, Integer> source, String key, int value) {
        java.util.LinkedHashMap<String, Integer> copy = new java.util.LinkedHashMap<>(source);
        copy.put(key, value);
        return copy;
    }
}
