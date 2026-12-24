package com.gtnhrts.rts.test.ui.core.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.core.theme.ThemeContrast;
import com.gtnhrts.rts.ui.core.theme.ThemeDefinition;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.core.theme.ThemeResolution;
import com.gtnhrts.rts.ui.core.theme.ThemeResolver;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class UiThemeTokensTest {

    @Test
    void defaultAndLightThemesContainAllFrozenKeysAndPassContrast() {
        ThemeTokens dark = DefaultThemes.defaultTokens();
        ThemeTokens light = DefaultThemes.lightTokens();
        assertEquals("default", dark.id());
        assertTrue(dark.dark());
        assertTrue(dark.glass());
        assertTrue(dark.animation());
        assertEquals("light", light.id());
        assertFalse(light.dark());
        assertTrue(light.glass());
        assertTrue(light.animation());
        assertEquals(14, dark.colors().size());
        assertEquals(14, light.colors().size());
        assertEquals(7, dark.metrics().size());
        assertEquals(7, light.metrics().size());
        assertEquals(ThemeKeys.COLOR_KEY_SET, dark.colors().keySet());
        assertEquals(ThemeKeys.METRIC_KEY_SET, dark.metrics().keySet());
        assertEquals(ThemeKeys.COLOR_KEY_SET, light.colors().keySet());
        assertEquals(ThemeKeys.METRIC_KEY_SET, light.metrics().keySet());
        assertEquals(0xFF10141A, dark.colors().get(ThemeKeys.BG_SCREEN));
        assertEquals(0xFFF3F5F8, light.colors().get(ThemeKeys.BG_SCREEN));
        assertEquals(0xFF7AD1FF, dark.colors().get(ThemeKeys.MAP_PATH));
        assertEquals(0xFF1F6FD0, light.colors().get(ThemeKeys.MAP_PATH));
        assertEquals(0x99070A0F, dark.colors().get(ThemeKeys.SCRIM));
        assertEquals(0x66000000, light.colors().get(ThemeKeys.SCRIM));
        for (String metric : ThemeKeys.METRIC_KEYS) {
            assertEquals(dark.metrics().get(metric), light.metrics().get(metric));
        }
        assertEquals(2.0d, dark.metrics().get(ThemeKeys.RADIUS_SM));
        assertEquals(4.0d, dark.metrics().get(ThemeKeys.RADIUS_MD));
        assertEquals(8.0d, dark.metrics().get(ThemeKeys.RADIUS_LG));
        assertEquals(1.0d, dark.metrics().get(ThemeKeys.BORDER_WIDTH));
        assertEquals(0.82d, dark.metrics().get(ThemeKeys.GLASS_ALPHA));
        assertEquals(1.0d, dark.metrics().get(ThemeKeys.FONT_SCALE));
        assertEquals(4.0d, dark.metrics().get(ThemeKeys.SPACING));
        assertTrue(ThemeContrast.passes(dark));
        assertTrue(ThemeContrast.passes(light));
    }

    @Test
    void partialOverrideKeepsOtherDefaultsAndReportsFilledKeys() {
        ThemeDefinition definition = new ThemeDefinition(
                "accent-only", "rts.ui.theme.custom.name", true,
                Map.of(ThemeKeys.ACCENT, 0xFF66CCFF),
                Map.of(ThemeKeys.BORDER_WIDTH, 2.5d), true, true);
        ThemeResolution result = ThemeResolver.resolve(DefaultThemes.defaultTokens(), definition);
        assertTrue(result.accepted());
        assertEquals("RTS-UI-005", result.code());
        assertEquals("rts.ui.theme.fallback", result.messageKey());
        ThemeTokens tokens = result.tokens();
        assertEquals("accent-only", tokens.id());
        assertEquals(0xFF66CCFF, tokens.colors().get(ThemeKeys.ACCENT));
        assertEquals(2.5d, tokens.metrics().get(ThemeKeys.BORDER_WIDTH));
        assertEquals(DefaultThemes.defaultTokens().colors().get(ThemeKeys.BG_PANEL),
                tokens.colors().get(ThemeKeys.BG_PANEL));
        assertEquals(DefaultThemes.defaultTokens().metrics().get(ThemeKeys.RADIUS_MD),
                tokens.metrics().get(ThemeKeys.RADIUS_MD));
        assertEquals(19, result.filledKeys().size());
        assertFalse(result.filledKeys().contains(ThemeKeys.ACCENT));
        assertFalse(result.filledKeys().contains(ThemeKeys.BORDER_WIDTH));
        assertTrue(result.filledKeys().contains(ThemeKeys.BG_PANEL));
        assertTrue(result.filledKeys().contains(ThemeKeys.GLASS_ALPHA));
        assertThrows(UnsupportedOperationException.class,
                () -> tokens.colors().put("injected", 0));
        assertThrows(UnsupportedOperationException.class,
                () -> tokens.metrics().put("injected", 1.0d));
        assertThrows(UnsupportedOperationException.class,
                () -> result.filledKeys().add("injected"));
    }

    @Test
    void invalidTypesUnknownKeysAndOutOfRangeMetricsFallBackPerKey() {
        Map<String, Object> rawColors = new LinkedHashMap<>();
        rawColors.put(ThemeKeys.ACCENT, 0xFF66CCFF);
        rawColors.put(ThemeKeys.BG_PANEL, 0xFF223344);
        rawColors.put(ThemeKeys.DANGER, "not-an-integer");
        rawColors.put("unknown.color", 7);
        Map<String, Object> rawMetrics = new LinkedHashMap<>();
        rawMetrics.put(ThemeKeys.BORDER_WIDTH, 2.5d);
        rawMetrics.put(ThemeKeys.RADIUS_SM, -1.0d);
        rawMetrics.put(ThemeKeys.RADIUS_MD, Double.NaN);
        rawMetrics.put(ThemeKeys.RADIUS_LG, Double.POSITIVE_INFINITY);
        rawMetrics.put(ThemeKeys.GLASS_ALPHA, 1.5d);
        rawMetrics.put(ThemeKeys.FONT_SCALE, 3.0d);
        rawMetrics.put(ThemeKeys.SPACING, 65.0d);
        rawMetrics.put("unknown.metric", 1.0d);
        @SuppressWarnings({"rawtypes", "unchecked"})
        ThemeDefinition definition = new ThemeDefinition(
                "mixed", "rts.ui.theme.custom.name", true,
                (Map) rawColors, (Map) rawMetrics, true, true);

        ThemeResolution result = ThemeResolver.resolve(DefaultThemes.defaultTokens(), definition);
        assertTrue(result.accepted());
        assertEquals("RTS-UI-005", result.code());
        assertEquals("rts.ui.theme.fallback", result.messageKey());
        ThemeTokens tokens = result.tokens();
        assertEquals(0xFF66CCFF, tokens.colors().get(ThemeKeys.ACCENT));
        assertEquals(0xFF223344, tokens.colors().get(ThemeKeys.BG_PANEL));
        assertEquals(DefaultThemes.defaultTokens().colors().get(ThemeKeys.DANGER),
                tokens.colors().get(ThemeKeys.DANGER));
        assertFalse(tokens.colors().containsKey("unknown.color"));
        assertEquals(2.5d, tokens.metrics().get(ThemeKeys.BORDER_WIDTH));
        assertEquals(2.0d, tokens.metrics().get(ThemeKeys.RADIUS_SM));
        assertEquals(4.0d, tokens.metrics().get(ThemeKeys.RADIUS_MD));
        assertEquals(8.0d, tokens.metrics().get(ThemeKeys.RADIUS_LG));
        assertEquals(0.82d, tokens.metrics().get(ThemeKeys.GLASS_ALPHA));
        assertEquals(1.0d, tokens.metrics().get(ThemeKeys.FONT_SCALE));
        assertEquals(4.0d, tokens.metrics().get(ThemeKeys.SPACING));
        assertFalse(tokens.metrics().containsKey("unknown.metric"));
        assertTrue(result.filledKeys().contains(ThemeKeys.DANGER));
        assertTrue(result.filledKeys().contains("unknown.color"));
        assertTrue(result.filledKeys().contains(ThemeKeys.RADIUS_SM));
        assertTrue(result.filledKeys().contains(ThemeKeys.RADIUS_MD));
        assertTrue(result.filledKeys().contains(ThemeKeys.RADIUS_LG));
        assertTrue(result.filledKeys().contains(ThemeKeys.GLASS_ALPHA));
        assertTrue(result.filledKeys().contains(ThemeKeys.FONT_SCALE));
        assertTrue(result.filledKeys().contains(ThemeKeys.SPACING));
        assertTrue(result.filledKeys().contains("unknown.metric"));
        assertFalse(result.filledKeys().contains(ThemeKeys.ACCENT));
        assertFalse(result.filledKeys().contains(ThemeKeys.BG_PANEL));
        assertFalse(result.filledKeys().contains(ThemeKeys.BORDER_WIDTH));
    }

    @Test
    void completeValidDefinitionResolvesWithoutDiagnostic() {
        ThemeDefinition definition = new ThemeDefinition(
                "full-valid", "rts.ui.theme.custom.name", true,
                DefaultThemes.defaultTokens().colors(), DefaultThemes.defaultTokens().metrics(), true, true);
        ThemeResolution result = ThemeResolver.resolve(null, definition);
        assertTrue(result.accepted());
        assertEquals("", result.code());
        assertEquals("", result.messageKey());
        assertTrue(result.filledKeys().isEmpty());
        assertEquals("full-valid", result.tokens().id());
        assertEquals(DefaultThemes.defaultTokens().colors(), result.tokens().colors());
    }
}
