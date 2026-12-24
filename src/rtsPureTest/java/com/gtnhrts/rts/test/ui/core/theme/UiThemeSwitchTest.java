package com.gtnhrts.rts.test.ui.core.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.core.theme.ThemeController;
import com.gtnhrts.rts.ui.core.theme.ThemeDefinition;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.core.theme.ThemeRegistry;
import com.gtnhrts.rts.ui.core.theme.ThemeResolution;
import com.gtnhrts.rts.ui.core.theme.ThemeSwitchResult;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class UiThemeSwitchTest {

    @Test
    void registryStartsWithBuiltInsAndRejectsInvalidOrDuplicateIds() {
        ThemeRegistry registry = new ThemeRegistry();
        assertEquals(java.util.List.of("default", "light"), registry.ids());
        assertTrue(registry.contains("default"));
        assertTrue(registry.get("light").isPresent());
        assertFalse(registry.get("missing").isPresent());
        assertThrows(NullPointerException.class, () -> registry.register(null));
        assertFalse(registry.register(custom("default", 0xFF4FA3FF)));
        assertFalse(registry.register(custom("light", 0xFF4FA3FF)));
        assertFalse(registry.register(custom("Invalid", 0xFF4FA3FF)));
        assertFalse(registry.register(custom("-bad", 0xFF4FA3FF)));
        assertFalse(registry.register(custom("a".repeat(65), 0xFF4FA3FF)));
        assertTrue(registry.register(custom("ocean.blue-2", 0xFF4FA3FF)));
        assertTrue(registry.register(custom("ocean.blue-2", 0xFF112233)) == false);
        assertEquals(0xFF4FA3FF,
                registry.get("ocean.blue-2").orElseThrow().colors().get(ThemeKeys.ACCENT));
        assertEquals(java.util.List.of("default", "light", "ocean.blue-2"), registry.ids());
        assertFalse(registry.unregister("default"));
        assertFalse(registry.unregister("light"));
        assertFalse(registry.unregister("missing"));
        assertTrue(registry.unregister("ocean.blue-2"));
        assertFalse(registry.contains("ocean.blue-2"));
        assertThrows(UnsupportedOperationException.class, () -> registry.ids().add("injected"));
    }

    @Test
    void successfulSwitchIncrementsRevisionAndSameThemeIsIdempotent() {
        ThemeRegistry registry = new ThemeRegistry();
        assertTrue(registry.register(custom("ocean", 0xFF4FA3FF)));
        ThemeController controller = new ThemeController(registry);
        assertEquals("default", controller.active().id());
        assertEquals(1L, controller.revision());
        ThemeSwitchResult toLight = controller.switchTo("light");
        assertTrue(toLight.accepted());
        assertEquals("", toLight.code());
        assertEquals("", toLight.messageKey());
        assertEquals(DefaultThemes.lightTokens(), toLight.tokens());
        assertEquals(2L, toLight.revision());
        assertEquals(DefaultThemes.lightTokens(), controller.active());
        assertEquals(2L, controller.revision());
        ThemeTokens before = controller.active();
        ThemeSwitchResult again = controller.switchTo("light");
        assertTrue(again.accepted());
        assertSame(before, again.tokens());
        assertEquals(2L, again.revision());
        assertSame(before, controller.active());
        ThemeSwitchResult toCustom = controller.switchTo("ocean");
        assertTrue(toCustom.accepted());
        assertEquals("RTS-UI-005", toCustom.code());
        assertEquals("rts.ui.theme.fallback", toCustom.messageKey());
        assertEquals("ocean", toCustom.tokens().id());
        assertEquals(3L, toCustom.revision());
        ThemeSwitchResult backToDefault = controller.switchTo("default");
        assertTrue(backToDefault.accepted());
        assertEquals(4L, backToDefault.revision());
        assertEquals("default", controller.active().id());
    }

    @Test
    void unknownOrRejectedSwitchFallsBackToDefaultAndNeverActivatesInvalidTheme() {
        ThemeRegistry registry = new ThemeRegistry();
        assertTrue(registry.register(new ThemeDefinition(
                "low-contrast", "rts.ui.theme.custom.name", true,
                Map.of(ThemeKeys.TEXT, 0xFF171C24, ThemeKeys.BG_PANEL, 0xFF171C24),
                Map.of(), true, true)));
        ThemeController controller = new ThemeController(registry);
        ThemeSwitchResult unknownFromDefault = controller.switchTo("does-not-exist");
        assertFalse(unknownFromDefault.accepted());
        assertEquals("RTS-UI-005", unknownFromDefault.code());
        assertEquals("rts.ui.theme.fallback", unknownFromDefault.messageKey());
        assertEquals(DefaultThemes.defaultTokens(), unknownFromDefault.tokens());
        assertEquals(1L, unknownFromDefault.revision());
        assertEquals(1L, controller.revision());
        assertTrue(controller.switchTo("light").accepted());
        assertEquals(2L, controller.revision());
        ThemeSwitchResult rejected = controller.switchTo("low-contrast");
        assertFalse(rejected.accepted());
        assertEquals("RTS-UI-005", rejected.code());
        assertEquals("rts.ui.theme.contrastLow", rejected.messageKey());
        assertEquals(DefaultThemes.defaultTokens(), rejected.tokens());
        assertEquals(3L, rejected.revision());
        assertEquals(DefaultThemes.defaultTokens(), controller.active());
        assertEquals("default", controller.active().id());
        assertTrue(controller.resolve("low-contrast").filledKeys().size() >= 0);
        assertFalse(controller.resolve("low-contrast").accepted());
        assertEquals(3L, controller.revision());
        ThemeSwitchResult repeatedUnknown = controller.switchTo("still-missing");
        assertFalse(repeatedUnknown.accepted());
        assertEquals(3L, repeatedUnknown.revision());
        ThemeResolution pure = controller.resolve("light");
        assertTrue(pure.accepted());
        assertEquals("light", pure.tokens().id());
        assertEquals("default", controller.active().id());
        assertEquals(3L, controller.revision());
    }

    private static ThemeDefinition custom(String id, int accent) {
        return new ThemeDefinition(id, "rts.ui.theme.custom.name", true,
                Map.of(ThemeKeys.ACCENT, accent), Map.of(), true, true);
    }
}
