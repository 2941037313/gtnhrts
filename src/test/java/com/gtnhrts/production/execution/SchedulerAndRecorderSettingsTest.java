package com.gtnhrts.production.execution;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.scheduling.HeuristicJobScheduler;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.core.settings.SettingsSectionId;
import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SchedulerAndRecorderSettingsTest {
    @Test void oldStrategiesUseTheSameJobAndKeepRecorderAndFluidPreferences() {
        String carrier = RtsConfig.preferredFluidContainer;
        boolean recorder = RtsConfig.productionRecorderEnabled;
        try {
            RtsConfig.readSchedulingAndRecorderConfig(new Configuration());
            assertEquals("AUTO", RtsConfig.preferredFluidContainer);
            assertTrue(RtsConfig.productionRecorderEnabled);
            assertEquals("AUTO", RtsConfig.normalizeFluidContainer("gregtech:gt.blockmachines@99999"));
            assertEquals("METAL", RtsConfig.normalizeFluidContainer("metal"));
            assertEquals(SettingsSectionId.CRAFT, SettingsId.PREFERRED_FLUID_CONTAINER.section);
            assertEquals(SettingsSectionId.CRAFT, SettingsId.PRODUCTION_RECORDER.section);

            for (String legacy : List.of("HEURISTIC", "CONSTRAINT", "ORTOOLS")) {
                var cfg = new Configuration();
                cfg.get("execution", "schedulingStrategy", legacy);
                cfg.get("execution", "orToolsServerUrl", "http://127.0.0.1:25599/solve");
                cfg.get("execution", "preferredFluidContainer", "gregtech:gt.blockmachines@120");
                cfg.get("execution", "productionRecorderEnabled", false);
                cfg.get("execution", "otherSetting", 37);

                RtsConfig.readSchedulingAndRecorderConfig(cfg);
                var plan = ProductionPlan.ok(ItemKey.of("minecraft:iron_ingot"), 1, List.of(), Map.of(), Map.of(), null);
                assertInstanceOf(HeuristicJobScheduler.class, new ProductionJob(plan).getScheduler(), legacy);
                RtsConfig.writeSchedulingAndRecorderConfig(cfg);
                RtsConfig.preferredFluidContainer = "AUTO";
                RtsConfig.productionRecorderEnabled = true;
                RtsConfig.readSchedulingAndRecorderConfig(cfg);
                assertEquals("gregtech:gt.blockmachines@120", RtsConfig.preferredFluidContainer, legacy);
                assertFalse(RtsConfig.productionRecorderEnabled, legacy);
                assertFalse(cfg.hasKey("execution", "schedulingStrategy"), legacy);
                assertFalse(cfg.hasKey("execution", "orToolsServerUrl"), legacy);
                assertEquals(37, cfg.get("execution", "otherSetting", -1).getInt());
            }
        } finally {
            RtsConfig.preferredFluidContainer = carrier;
            RtsConfig.productionRecorderEnabled = recorder;
        }
    }
}
