package com.gtnhrts;

import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ThemeMigrationTest {
    @Test void newAndExistingInstallationsDefaultToPatternsOnceAndRememberChanges() {
        for (var legacy : new Boolean[]{null, true, false}) {
            var cfg = new Configuration();
            if (legacy != null) cfg.get("crafting", "requirePatterns", false).set(legacy);
            assertTrue(RtsConfig.readPatternPolicy(cfg));
            assertTrue(cfg.hasKey("crafting", "patternPolicyVersion"));
            assertTrue(cfg.get("crafting", "requirePatterns", false).getBoolean());
            RtsConfig.writePatternPolicy(cfg, false);
            assertFalse(RtsConfig.readPatternPolicy(cfg));
            RtsConfig.writeUiTheme(cfg, "trm-clear");
            assertEquals("trm-clear", RtsConfig.readUiTheme(cfg));
        }
    }

    @Test void installAndSaveRememberAnExplicitChoiceOfIron() {
        var fresh = new Configuration();
        assertEquals("classic-dark", RtsConfig.readUiTheme(fresh));
        assertTrue(fresh.hasKey("ui", "uiThemeVersion"));
        assertFalse(fresh.hasKey("ui", "uiCustomPaletteJson"));
        RtsConfig.writeUiTheme(fresh, "trm-dark");
        assertEquals("trm-dark", RtsConfig.readUiTheme(fresh));

        var saved = new Configuration();
        RtsConfig.writeUiTheme(saved, "trm-dark");
        assertEquals("trm-dark", RtsConfig.readUiTheme(saved));
        RtsConfig.writeUiTheme(saved, null);
        assertEquals("classic-dark", RtsConfig.readUiTheme(saved));
        saved.get("ui", "uiThemeId", "").set("unknown");
        assertEquals("classic-dark", RtsConfig.readUiTheme(saved));
    }

    @Test void anEnabledOverrideFlagAloneDoesNotMakeTheOldDefaultCustom() {
        for (String palette : List.of("", "{}", "{\"trm-dark\":{}}",
                "{\"trm-light\":{\"accent\":-1}}", "{\"trm-dark\":{\"accent\":null}}",
                "{\"trm-dark\":{\"invalid\":1}}", "{bad-json")) {
            var cfg = oldConfig("trm-dark", palette, true);
            assertEquals("classic-dark", RtsConfig.readUiTheme(cfg), palette);
            assertEquals("classic-dark", cfg.get("ui", "uiThemeId", "").getString());
            assertPreserved(cfg, palette, true);
            cfg.get("ui", "uiThemeId", "").set("trm-dark");
            assertEquals("trm-dark", RtsConfig.readUiTheme(cfg));
        }
    }

    @Test void migratedUsersCanSwitchBackEvenIfTheyHadNoPaletteFields() {
        var cfg = new Configuration();
        cfg.get("ui", "uiThemeId", "").set("trm-dark");
        assertEquals("classic-dark", RtsConfig.readUiTheme(cfg));
        assertFalse(cfg.hasKey("ui", "uiUsePaletteOverrides"));
        assertFalse(cfg.hasKey("ui", "uiCustomPaletteJson"));
        RtsConfig.writeUiTheme(cfg, "trm-dark");
        assertEquals("trm-dark", RtsConfig.readUiTheme(cfg));
    }

    @Test void preserveCozyAndSavedIronColorsEvenWhenOverridesAreDisabled() {
        String palette = "{\"trm-dark\":{\"ink\":-128,\"bg\":\"bad\"},\"trm-light\":{\"accent\":-1}}";
        for (boolean enabled : new boolean[]{false, true}) {
            for (String id : List.of("trm-dark", "trm-light")) {
                var cfg = oldConfig(id, palette, enabled);
                assertEquals(id, RtsConfig.readUiTheme(cfg));
                assertEquals(id, RtsConfig.readUiTheme(cfg));
                assertPreserved(cfg, palette, enabled);
            }
            assertEquals("trm-light", RtsConfig.readUiTheme(oldConfig("trm-light", "", enabled)));
            assertEquals("classic-dark", RtsConfig.readUiTheme(oldConfig("trm-dark", "", enabled)));
        }
    }

    private static Configuration oldConfig(String id, String palette, boolean enabled) {
        var cfg = new Configuration();
        cfg.get("ui", "uiThemeId", "").set(id);
        cfg.get("ui", "uiCustomPaletteJson", "").set(palette);
        cfg.get("ui", "uiUsePaletteOverrides", true).set(enabled);
        cfg.get("ui", "uiLayoutLocked", false).set(true);
        return cfg;
    }

    private static void assertPreserved(Configuration cfg, String palette, boolean enabled) {
        assertEquals(palette, cfg.get("ui", "uiCustomPaletteJson", "").getString());
        assertEquals(enabled, cfg.get("ui", "uiUsePaletteOverrides", !enabled).getBoolean());
        assertTrue(cfg.get("ui", "uiLayoutLocked", false).getBoolean());
    }
}
