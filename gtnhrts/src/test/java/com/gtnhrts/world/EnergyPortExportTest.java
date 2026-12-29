package com.gtnhrts.world;

import com.gtnhrts.building.power.EnergyPort;
import com.gtnhrts.building.power.MultiblockEnergy;
import com.gtnhrts.building.power.PowerDemand;
import com.gtnhrts.building.power.PowerDirs;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1：MultiblockPower 逐仓视图 → WorldStation 的 EnergyPort 导出（旧构造/旧 tag 兼容）。 */
class EnergyPortExportTest {
    private static final BlockPos3 A = new BlockPos3(0, 64, 0);
    private static final BlockPos3 B = new BlockPos3(1, 64, 0);
    private static final BlockPos3 C = new BlockPos3(2, 64, 0);
    private static final BlockPos3 CTRL = new BlockPos3(10, 64, 10);

    @Test
    void multiblockPowerExposesEachHatchOnceWithItsFaces() {
        MultiblockPower power = new MultiblockPower();
        power.add(A, 32, 2);
        assertEquals(1, power.energyPorts().size());
        EnergyPort first = power.energyPorts().get(0);
        assertEquals(A, first.pos);
        assertEquals(32, first.voltage);
        assertEquals(2, first.amps);
        assertFalse(first.dynamo);
        assertEquals(PowerDirs.ALL, first.acceptMask, "old add() defaults to six faces");

        int faces = 1 << PowerDirs.UP;
        power.add(B, 32, 2, faces);
        power.add(A, 64, 4, 1 << PowerDirs.DOWN); // duplicate coordinate: ignored exactly like before
        List<EnergyPort> ports = power.energyPorts();
        assertEquals(2, ports.size());
        assertEquals(B, ports.get(1).pos);
        assertEquals(faces, ports.get(1).acceptMask);
        assertFalse(ports.get(0).pos.equals(B));
    }

    @Test
    void portsViewKeepsProcessingTierSemantics() {
        MultiblockPower singleLv = new MultiblockPower();
        singleLv.add(A, 32, 2);
        assertEquals(1, singleLv.processingTier());
        assertEquals(1, MultiblockEnergy.processingTier(singleLv.energyPorts()));
        assertEquals(1, MultiblockEnergy.effectiveAmps(singleLv.energyPorts()), "single hatch only gives 1A");

        MultiblockPower dualLv = new MultiblockPower();
        dualLv.add(A, 32, 2);
        dualLv.add(B, 32, 2);
        assertEquals(2, dualLv.processingTier(), "32V × 4A = 128 → MV");
        assertEquals(MultiblockEnergy.processingTier(dualLv.energyPorts()), dualLv.processingTier());
        assertEquals(4, MultiblockEnergy.effectiveAmps(dualLv.energyPorts()),
                "two 2A hats add up to 4A; only a single hatch is capped to 1A");

        MultiblockPower singleMv = new MultiblockPower();
        singleMv.add(A, 128, 2);
        assertEquals(2, singleMv.processingTier());
        assertEquals(1, MultiblockEnergy.effectiveAmps(singleMv.energyPorts()));
        assertEquals(128L, singleMv.energyPorts().get(0).voltage * (long) MultiblockEnergy.effectiveAmps(singleMv.energyPorts()));

        MultiblockPower empty = new MultiblockPower();
        assertTrue(empty.energyPorts().isEmpty());
        assertEquals(1, empty.processingTier(), "empty keeps the old tier-1 default");
        assertEquals(1, MultiblockEnergy.processingTier(empty.energyPorts()));
    }

    @Test
    void acceptMaskSurvivesIntoMultiblockDemands() {
        int faces = 1 << PowerDirs.WEST;
        EnergyPort port = EnergyPort.input(A, 128, 2, faces);
        assertEquals(faces, port.acceptMask);
        assertEquals(PowerDirs.ALL, EnergyPort.input(B, 32, 1).acceptMask);
        assertEquals(PowerDirs.ALL, EnergyPort.input(C, 32, 1, 0).acceptMask, "0 faces = unknown → ALL");
        assertEquals(faces, port.withAcceptMask(faces).acceptMask);
        assertEquals(PowerDirs.ALL, port.withAcceptMask(PowerDirs.ALL).acceptMask);
        assertNotEquals(port, port.withAcceptMask(PowerDirs.ALL), "face mask is part of port identity");

        EnergyPort maskless = port.withAcceptMask(PowerDirs.ALL);
        List<PowerDemand> fromMasked = MultiblockEnergy.demands(Collections.singletonList(port), "m");
        assertEquals(faces, fromMasked.get(0).acceptSides);
        List<PowerDemand> fromDefault = MultiblockEnergy.demands(Collections.singletonList(maskless), "m");
        assertEquals(PowerDirs.ALL, fromDefault.get(0).acceptSides);
    }

    @Test
    void oldWorldStationConstructorsKeepEnergyPortsEmpty() {
        WorldStation single = WorldStation.gtMachine(CTRL, "gt.recipe.macerator", "Macerator", 1, 500, -1);
        assertTrue(single.energyPorts.isEmpty());
        assertTrue(single.getEnergyPorts().isEmpty());
        assertEquals(1, single.energyProcessingTier(), "empty ports keep the tier-1 default");

        WorldStation oldMulti = WorldStation.gtMultiblock(CTRL, "gt.recipe.blastfurnace", "EBF", 3, 1000, 0,
                false, Collections.<String>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList());
        assertTrue(oldMulti.energyPorts.isEmpty());
        assertEquals(3, oldMulti.tier, "old station tier semantics unchanged");
        assertTrue(oldMulti.isUnderpowered() == false);
    }

    @Test
    void newConstructorAndFactoryCarryPortsAndDerivedPropertiesPreserveThem() {
        List<EnergyPort> ports = Arrays.asList(EnergyPort.input(A, 32, 2), EnergyPort.input(B, 32, 2));
        WorldStation multi = WorldStation.gtMultiblock(CTRL, "gt.recipe.blastfurnace", "EBF", 2, 1000, 0,
                false, Collections.<String>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), ports);
        assertEquals(2, multi.energyPorts.size());
        assertEquals(2, multi.energyProcessingTier());
        assertEquals(ports, multi.getEnergyPorts());

        WorldStation tagged = multi.withExtraTag("gt:maint=1,2,3").withCleanroom(true);
        assertEquals(ports, tagged.energyPorts, "withExtraTag / withCleanroom must preserve the hatch view");
        assertEquals(2, tagged.energyProcessingTier());
        assertTrue(tagged.insideCleanroom);
        assertTrue(tagged.extraMachineIds.contains("gt:maint=1,2,3"));

        WorldStation replaced = multi.withEnergyPorts(Collections.singletonList(EnergyPort.input(C, 128, 2)));
        assertEquals(1, replaced.energyPorts.size());
        assertEquals(C, replaced.energyPorts.get(0).pos);
        assertEquals(128, replaced.energyPorts.get(0).voltage);
        assertEquals(2, multi.energyPorts.size(), "withEnergyPorts must not mutate the original");
        assertEquals(2, replaced.energyProcessingTier(),
                "single MV hatch: 128V × 1A (single-hatch cap) → MV tier 2");
    }

    @Test
    void energyPortsParticipateInPlanningPropertiesEquality() {
        WorldStation bare = WorldStation.gtMultiblock(CTRL, "gt.recipe.blastfurnace", "EBF", 2, 1000, 0,
                false, Collections.<String>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList());
        WorldStation onePort = bare.withEnergyPorts(Collections.singletonList(EnergyPort.input(A, 32, 2)));
        WorldStation samePort = bare.withEnergyPorts(Collections.singletonList(EnergyPort.input(A, 32, 2)));
        assertEquals(bare.planningProperties(), bare.withEnergyPorts(Collections.<EnergyPort>emptyList())
                .planningProperties(), "old station and explicit-empty are identical");
        assertNotEquals(bare.planningProperties(), onePort.planningProperties(),
                "hatch changes must invalidate planning caches");
        assertEquals(onePort.planningProperties(), samePort.planningProperties());
        assertNotSame(onePort.energyPorts, samePort.energyPorts);
    }

    @Test
    void defensivelyCopiesPortLists() {
        List<EnergyPort> mutable = new java.util.ArrayList<>();
        mutable.add(EnergyPort.input(A, 32, 2));
        WorldStation st = WorldStation.gtMultiblock(CTRL, "gt.recipe.blastfurnace", "EBF", 1, 1000, 0,
                false, Collections.<String>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), mutable);
        mutable.clear();
        assertEquals(1, st.energyPorts.size(), "station must snapshot the port list");
        try {
            st.energyPorts.add(EnergyPort.input(B, 32, 2));
            throw new AssertionError("energyPorts list must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }
}
