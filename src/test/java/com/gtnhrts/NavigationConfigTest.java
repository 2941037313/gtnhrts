package com.gtnhrts;

import com.gtnhrts.navigation.FlightSafety;
import com.gtnhrts.navigation.MovementStrategy;
import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NavigationConfigTest {
    @Test void taskPositionRoundTripsAndDefaultsToAutomaticDocking() {
        int oldX = RtsConfig.taskPanelX, oldY = RtsConfig.taskPanelY;
        try {
            var cfg = new Configuration();
            RtsConfig.readTaskPosition(cfg);
            assertEquals(-1, RtsConfig.taskPanelX);
            assertEquals(-1, RtsConfig.taskPanelY);
            RtsConfig.taskPanelX = 1234;
            RtsConfig.taskPanelY = 10000;
            RtsConfig.writeTaskPosition(cfg);
            RtsConfig.readTaskPosition(new Configuration());
            RtsConfig.readTaskPosition(cfg);
            assertEquals(1234, RtsConfig.taskPanelX);
            assertEquals(10000, RtsConfig.taskPanelY);
        } finally {
            RtsConfig.taskPanelX = oldX;
            RtsConfig.taskPanelY = oldY;
        }
    }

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

    @Test void safeFlightIsTheDefaultEvenForPlayersWhoPreferFlying() {
        var config = new Configuration();
        assertEquals(FlightSafety.SAFE, RtsConfig.readFlightSafety(config));
        for (boolean autoTakeoff : new boolean[]{true, false}) {
            var old = new Configuration();
            old.get("baritone", "autoTakeoff", false).set(autoTakeoff);
            RtsConfig.migrateNavigation(old);
            RtsConfig.readMovementStrategy(old);
            assertEquals(FlightSafety.SAFE, RtsConfig.readFlightSafety(old));
        }
        config.get("navigation", "movementStrategy", "SMART").set("FLIGHT");
        assertEquals(MovementStrategy.FLIGHT, RtsConfig.readMovementStrategy(config));
        assertEquals(FlightSafety.SAFE, RtsConfig.readFlightSafety(config));
        var choice = config.get("navigation", "flightSafety", "SAFE");
        choice.set("aggressive");
        assertEquals(FlightSafety.AGGRESSIVE, RtsConfig.readFlightSafety(config));
        assertEquals("AGGRESSIVE", choice.getString());
        assertEquals(MovementStrategy.FLIGHT, RtsConfig.readMovementStrategy(config));
        choice.set("unknown");
        assertEquals(FlightSafety.SAFE, RtsConfig.readFlightSafety(config));
        assertEquals("SAFE", choice.getString());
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
