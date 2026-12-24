package com.gtnhrts.rts.test.ui.kit.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.theme.Easing;
import com.gtnhrts.rts.ui.kit.theme.GlassSpec;
import com.gtnhrts.rts.ui.kit.theme.MotionSpec;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class UiThemeKitSpecTest {

    @Test
    void glassAndMotionProjectDefaultTokens() {
        ThemeStyle style = ThemeStyle.of(DefaultThemes.defaultTokens());
        GlassSpec glass = style.glass();
        assertTrue(glass.enabled());
        assertEquals(0.82d, glass.alpha(), 1.0e-12d);
        assertEquals(0xFF171C24, glass.tintArgb());
        assertEquals(0xFF2E3846, glass.edgeArgb());
        assertEquals(1.0d, glass.borderWidth(), 1.0e-12d);
        assertEquals(4.0d, glass.cornerRadius(), 1.0e-12d);
        assertEquals(glass, GlassSpec.of(DefaultThemes.defaultTokens()));
        MotionSpec motion = style.motion();
        assertTrue(motion.enabled());
        assertEquals(2, motion.fastTicks());
        assertEquals(4, motion.normalTicks());
        assertEquals(8, motion.slowTicks());
        assertEquals(motion, MotionSpec.of(DefaultThemes.defaultTokens()));
        assertEquals("default", style.id());
        assertTrue(style.dark());
        assertEquals(0xFF4FA3FF, style.argb(ThemeKeys.ACCENT));
        assertEquals(0.82d, style.metric(ThemeKeys.GLASS_ALPHA), 1.0e-12d);
    }

    @Test
    void disabledGlassIsOpaqueAndDisabledMotionUsesZeroTicks() {
        ThemeTokens tokens = new ThemeTokens("flat", true,
                DefaultThemes.defaultTokens().colors(), DefaultThemes.defaultTokens().metrics(),
                false, false);
        ThemeStyle style = ThemeStyle.of(tokens);
        GlassSpec glass = style.glass();
        assertFalse(glass.enabled());
        assertEquals(1.0d, glass.alpha(), 0.0d);
        assertEquals(0xFF171C24, glass.tintArgb());
        assertEquals(0xFF2E3846, glass.edgeArgb());
        assertEquals(1.0d, glass.borderWidth(), 0.0d);
        assertEquals(4.0d, glass.cornerRadius(), 0.0d);
        assertEquals(glass, GlassSpec.of(tokens));
        MotionSpec motion = style.motion();
        assertFalse(motion.enabled());
        assertEquals(0, motion.fastTicks());
        assertEquals(0, motion.normalTicks());
        assertEquals(0, motion.slowTicks());
        assertEquals(motion, MotionSpec.of(tokens));
    }

    @Test
    void easingClampsInputsAndMatchesCurveVectors() {
        double[] inputs = {-0.2d, 0.0d, 0.25d, 0.5d, 0.75d, 1.0d, 1.5d};
        double[] linear = {0.0d, 0.0d, 0.25d, 0.5d, 0.75d, 1.0d, 1.0d};
        double[] easeOut = {0.0d, 0.0d, 0.4375d, 0.75d, 0.9375d, 1.0d, 1.0d};
        double[] easeInOut = {0.0d, 0.0d, 0.125d, 0.5d, 0.875d, 1.0d, 1.0d};
        for (int i = 0; i < inputs.length; i++) {
            assertEquals(linear[i], Easing.LINEAR.apply(inputs[i]), 1.0e-12d);
            assertEquals(easeOut[i], Easing.EASE_OUT.apply(inputs[i]), 1.0e-12d);
            assertEquals(easeInOut[i], Easing.EASE_IN_OUT.apply(inputs[i]), 1.0e-12d);
            assertEquals(Easing.EASE_OUT.apply(inputs[i]), Easing.EASE_OUT.ease(inputs[i]), 0.0d);
            assertTrue(Double.isFinite(Easing.LINEAR.apply(inputs[i])));
        }
        for (Easing easing : Easing.values()) {
            assertEquals(0.0d, easing.apply(0.0d), 0.0d);
            assertEquals(1.0d, easing.apply(1.0d), 0.0d);
            assertEquals(0.0d, easing.apply(-0.5d), 0.0d);
            assertEquals(1.0d, easing.apply(2.0d), 0.0d);
            assertEquals(0.0d, easing.apply(Double.NaN), 0.0d);
            double previous = -1.0d;
            for (int step = 0; step <= 100; step++) {
                double value = easing.apply(step / 100.0d);
                assertTrue(value >= previous);
                assertTrue(value >= 0.0d && value <= 1.0d);
                previous = value;
            }
        }
        assertEquals(java.util.List.of(Easing.LINEAR, Easing.EASE_OUT, Easing.EASE_IN_OUT),
                java.util.List.of(Easing.values()));
    }

    @Test
    void themeStyleFallsBackForMissingWrongOrOutOfRangeTokens() {
        Map<String, Object> rawColors = new LinkedHashMap<>();
        rawColors.put(ThemeKeys.ACCENT, 0xFF00AA88);
        rawColors.put(ThemeKeys.BG_PANEL, "wrong-type");
        rawColors.put("unknown.color", 0xFF000000);
        Map<String, Object> rawMetrics = new LinkedHashMap<>();
        rawMetrics.put(ThemeKeys.RADIUS_MD, -3.0d);
        rawMetrics.put(ThemeKeys.BORDER_WIDTH, Double.NaN);
        rawMetrics.put(ThemeKeys.GLASS_ALPHA, 1.7d);
        rawMetrics.put(ThemeKeys.SPACING, "wrong-type");
        rawMetrics.put("unknown.metric", 9.0d);
        @SuppressWarnings({"rawtypes", "unchecked"})
        ThemeTokens broken = new ThemeTokens("broken", true, (Map) rawColors, (Map) rawMetrics, true, true);
        ThemeStyle style = ThemeStyle.of(broken);
        assertEquals("broken", style.id());
        assertEquals(0xFF00AA88, style.argb(ThemeKeys.ACCENT));
        assertEquals(DefaultThemes.defaultTokens().colors().get(ThemeKeys.BG_PANEL),
                style.argb(ThemeKeys.BG_PANEL));
        assertEquals(DefaultThemes.defaultTokens().colors().get(ThemeKeys.TEXT), style.argb(ThemeKeys.TEXT));
        assertEquals(0xFF171C24, style.argb("never.defined"));
        assertEquals(4.0d, style.metric(ThemeKeys.RADIUS_MD), 0.0d);
        assertEquals(1.0d, style.metric(ThemeKeys.BORDER_WIDTH), 0.0d);
        assertEquals(0.82d, style.metric(ThemeKeys.GLASS_ALPHA), 0.0d);
        assertEquals(4.0d, style.metric(ThemeKeys.SPACING), 0.0d);
        assertEquals(8.0d, style.metric(ThemeKeys.RADIUS_LG), 0.0d);
        assertEquals(1.0d, style.metric("never.defined"), 0.0d);
        assertEquals(0.82d, style.glass().alpha(), 1.0e-12d);
        assertEquals(0xFF171C24, style.glass().tintArgb());
        assertEquals(4.0d, style.glass().cornerRadius(), 0.0d);
        assertTrue(style.motion().enabled());
        ThemeStyle nullTokens = ThemeStyle.of(null);
        assertEquals("default", nullTokens.id());
        assertEquals(0xFF10141A, nullTokens.argb(ThemeKeys.BG_SCREEN));
        assertThrows(UnsupportedOperationException.class, () -> style.colors().put("x", 1));
        assertThrows(UnsupportedOperationException.class, () -> style.metrics().put("x", 1.0d));
    }
}
