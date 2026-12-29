package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.gtnhrts.building.power.PowerTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1 预备：多方块能源仓的纯逻辑口径（单仓 1A、双 LV 仓 4A→MV 档、动力仓/重复格过滤）。 */
class MultiblockEnergyTest {
    @Test
    void singleLvHatchOnlySuppliesOneAmp() {
        List<EnergyPort> ports = Collections.singletonList(EnergyPort.input(p(0, 0, 0), 32, 2));
        assertEquals(1, MultiblockEnergy.effectiveAmps(ports));
        assertEquals(32, MultiblockEnergy.averageVoltage(ports));
        assertEquals(32L, MultiblockEnergy.ratedEuT(ports));
        assertEquals(1, MultiblockEnergy.processingTier(ports));

        List<PowerDemand> demands = MultiblockEnergy.demands(ports, "EBF");
        assertEquals(1, demands.size());
        PowerDemand d = demands.get(0);
        assertEquals(p(0, 0, 0), d.sinkPos);
        assertEquals(32, d.effectiveVoltage());
        assertEquals(1, d.amps, "single hatch is capped to 1A");
        assertEquals(32L, d.euPerTick);
        assertEquals(1, d.tier);
        assertTrue(d.estimated);
        assertTrue(d.demandSource.startsWith("multiblock-hatch:"));
    }

    @Test
    void twoLvHatchesGiveFourAmpsAndReachMvTier() {
        List<EnergyPort> ports = Arrays.asList(EnergyPort.input(p(0, 0, 0), 32, 2),
                EnergyPort.input(p(1, 0, 0), 32, 2));
        assertEquals(4, MultiblockEnergy.effectiveAmps(ports));
        assertEquals(32, MultiblockEnergy.averageVoltage(ports));
        assertEquals(128L, MultiblockEnergy.ratedEuT(ports));
        assertEquals(2, MultiblockEnergy.processingTier(ports), "32V×4A=128 → MV");

        List<PowerDemand> demands = MultiblockEnergy.demands(ports, "EBF");
        assertEquals(2, demands.size());
        assertEquals(2, demands.get(0).amps);
        assertEquals(64L, demands.get(0).euPerTick);
        assertEquals(32, demands.get(0).effectiveVoltage());
        assertEquals(2, demands.get(1).amps);
        assertEquals(64L, demands.get(1).euPerTick);
    }

    @Test
    void singleMvHatchIsTier2ButOnlyOneAmp() {
        List<EnergyPort> ports = Collections.singletonList(EnergyPort.input(p(3, 4, 5), 128, 2));
        assertEquals(1, MultiblockEnergy.effectiveAmps(ports));
        assertEquals(128L, MultiblockEnergy.ratedEuT(ports));
        assertEquals(2, MultiblockEnergy.processingTier(ports));
        PowerDemand d = MultiblockEnergy.demands(ports, "m").get(0);
        assertEquals(128, d.effectiveVoltage());
        assertEquals(1, d.amps);
        assertEquals(128L, d.euPerTick);
    }

    @Test
    void tierRoundsDownAndCapsAtEight() {
        // 3 个 LV 2A 仓 = 32V × 6A = 192 EU/t → 仍是 MV，不到 HV(512)
        List<EnergyPort> three = Arrays.asList(EnergyPort.input(p(0, 0, 0), 32, 2),
                EnergyPort.input(p(1, 0, 0), 32, 2), EnergyPort.input(p(2, 0, 0), 32, 2));
        assertEquals(192L, MultiblockEnergy.ratedEuT(three));
        assertEquals(2, MultiblockEnergy.processingTier(three));

        // 8 个 LV 2A 仓 = 512 EU/t → HV
        List<EnergyPort> eight = new ArrayList<>();
        for (int i = 0; i < 8; i++) eight.add(EnergyPort.input(p(i, 0, 0), 32, 2));
        assertEquals(512L, MultiblockEnergy.ratedEuT(eight));
        assertEquals(3, MultiblockEnergy.processingTier(eight));

        // 空 → 口径默认 1
        assertEquals(1, MultiblockEnergy.processingTier(Collections.<EnergyPort>emptyList()));
        assertEquals(0, MultiblockEnergy.effectiveAmps(null));
        assertTrue(MultiblockEnergy.demands(null, "x").isEmpty());
    }

    @Test
    void dynamosAndDuplicatePositionsAreIgnored() {
        List<EnergyPort> ports = Arrays.asList(
                EnergyPort.input(p(0, 0, 0), 32, 2),
                EnergyPort.input(p(0, 0, 0), 32, 2), // 同一仓被两个控制器扫到 → 去重
                EnergyPort.dynamo(p(5, 0, 0), 32, 4),
                null);
        assertEquals(1, MultiblockEnergy.inputs(ports).size());
        assertEquals(1, MultiblockEnergy.effectiveAmps(ports), "duplicate hatch must not be counted twice");
        assertEquals(32L, MultiblockEnergy.ratedEuT(ports));
        assertEquals(1, MultiblockEnergy.demands(ports, "m").size());
        assertFalse(EnergyPort.dynamo(p(5, 0, 0), 32, 4).isInput());
    }

    @Test
    void exportedHatchDemandsCanBePlannedByPowerPlanner() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 h1 = p(0, 0, 4);
        BlockPos3 h2 = p(2, 0, 4);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 6).set(s, PowerGrid.SOURCE)
                .set(h1, PowerGrid.SINK).set(h2, PowerGrid.SINK).build();
        List<EnergyPort> ports = Arrays.asList(EnergyPort.input(h1, 32, 2), EnergyPort.input(h2, 32, 2));
        PowerPlanRequest req = PowerPlanRequest.builder().demands(MultiblockEnergy.demands(ports, "EBF"))
                .ampSafety(1.0).build();
        // 仓需求是 V×A 的满额功率（64 EU/t/仓）：用零线损 4A 线才能端到端 64 EU/t
        CableCatalog lossless4 = CableCatalog.of(Collections.singletonList(
                new CableSpec("copper4_lossless", 32, 4, 0, true)));
        PowerPlan plan = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), lossless4);
        assertTrue(plan.feasible(), plan.toString());
        assertEquals(2, plan.routes.size());
        assertEquals(Integer.valueOf(4), plan.ampReservations.get(s));
        for (PowerRoute r : plan.routes) assertEquals(2, r.amps);
    }
}
