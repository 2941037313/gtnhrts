package com.gtnhrts;

import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 仿真设置（电压等级 / 维度复选）的配置读写与规范化（无头测试，用内存 Configuration 验证往返）。
 */
class RtsConfigSimulationTest {
    @Test
    void simulationSettingsDefaultAndRoundTripThroughConfiguration() {
        Configuration cfg = new Configuration();
        RtsConfig.simulationMaxVoltageTier = -1;
        RtsConfig.simulationDimensions = new String[] { "Overworld" };
        RtsConfig.saveSimulationSettings(cfg);

        RtsConfig.simulationMaxVoltageTier = 4;
        RtsConfig.simulationDimensions = new String[] { "Moon" };
        RtsConfig.loadSimulationSettings(cfg);
        assertEquals(-1, RtsConfig.simulationMaxVoltageTier, "默认 -1 = 自动（按已绑定站点推断）");
        assertArrayEquals(new String[] { "Overworld" }, RtsConfig.simulationDimensions, "默认只勾主世界");

        RtsConfig.simulationMaxVoltageTier = 3;
        RtsConfig.simulationDimensions = new String[] { "Overworld", "Moon" };
        RtsConfig.saveSimulationSettings(cfg);
        RtsConfig.simulationMaxVoltageTier = -1;
        RtsConfig.simulationDimensions = new String[0];
        RtsConfig.loadSimulationSettings(cfg);
        assertEquals(3, RtsConfig.simulationMaxVoltageTier);
        assertArrayEquals(new String[] { "Overworld", "Moon" }, RtsConfig.simulationDimensions);

        // 空数组 = 一个维度都不勾；必须能保存并读回（不能退回默认 Overworld）。
        RtsConfig.simulationDimensions = new String[0];
        RtsConfig.saveSimulationSettings(cfg);
        RtsConfig.simulationDimensions = new String[] { "Overworld" };
        RtsConfig.loadSimulationSettings(cfg);
        assertArrayEquals(new String[0], RtsConfig.simulationDimensions);

        // 越界电压等级写入时钳制到 -1..9。
        RtsConfig.simulationMaxVoltageTier = 99;
        RtsConfig.saveSimulationSettings(cfg);
        RtsConfig.simulationMaxVoltageTier = -1;
        RtsConfig.loadSimulationSettings(cfg);
        assertEquals(9, RtsConfig.simulationMaxVoltageTier);
        RtsConfig.simulationMaxVoltageTier = -1;
    }

    @Test
    void normalizeSimulationDimensionsTrimsDedupesAndFiltersBlanks() {
        assertArrayEquals(new String[] { "Overworld" }, RtsConfig.normalizeSimulationDimensions(null));
        assertArrayEquals(new String[0], RtsConfig.normalizeSimulationDimensions(new String[0]));
        // 去重时保留第一次出现的原始写法（由 UI 勾选写入时就是 dimensionChoices() 的规范名）。
        assertArrayEquals(new String[] { "Overworld", "twilight_forest" },
                RtsConfig.normalizeSimulationDimensions(new String[] {
                        " Overworld ", "twilight_forest", "", null, "OVERWORLD", "Twilight Forest"
                }));
    }
}
