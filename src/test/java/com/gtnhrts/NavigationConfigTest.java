package com.gtnhrts;

import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NavigationConfigTest {
    @Test void migratesOnceAndKeepsExistingNavigationValues() {
        Configuration cfg = new Configuration();
        cfg.get("baritone", "autoTakeoff", false).set(true);
        cfg.get("baritone", "allowSprint", true).set(false);
        cfg.get("baritone", "pathPrimaryTimeoutMs", 1500).set(2400);
        cfg.get("navigation", "allowSprint", true).set(true);

        RtsConfig.migrateNavigation(cfg);
        RtsConfig.migrateNavigation(cfg);

        assertFalse(cfg.hasCategory("baritone"));
        assertTrue(cfg.get("navigation", "autoTakeoff", false).getBoolean());
        assertTrue(cfg.get("navigation", "allowSprint", false).getBoolean());
        assertEquals(2400, cfg.get("navigation", "pathPrimaryTimeoutMs", 0).getInt());
    }
}
