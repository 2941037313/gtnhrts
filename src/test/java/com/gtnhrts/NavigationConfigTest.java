package com.gtnhrts;

import com.gtnhrts.navigation.MovementStrategy;
import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NavigationConfigTest {
    @Test void newPlayersUseSmartFlightAndOldSwitchesOnlyMigrateOnce() {
        var fresh = new Configuration();
        assertEquals(MovementStrategy.SMART,RtsConfig.readMovementStrategy(fresh));
        for (boolean old : new boolean[]{true,false}) {
            var cfg = new Configuration();
            cfg.get("baritone","autoTakeoff",false).set(old);
            RtsConfig.migrateNavigation(cfg);
            assertEquals(old ? MovementStrategy.SMART : MovementStrategy.WALK, RtsConfig.readMovementStrategy(cfg));
            assertFalse(cfg.hasKey("navigation","autoTakeoff"));
            cfg.get("navigation","movementStrategy","SMART").set("FLIGHT");
            cfg.get("navigation","autoTakeoff",false).set(false);
            assertEquals(MovementStrategy.FLIGHT,RtsConfig.readMovementStrategy(cfg));
            assertEquals(MovementStrategy.FLIGHT,RtsConfig.readMovementStrategy(cfg));
        }
    }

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
