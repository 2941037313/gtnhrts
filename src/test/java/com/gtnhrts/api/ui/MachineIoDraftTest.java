package com.gtnhrts.api.ui;

import com.gtnhrts.api.ui.MachineIoDraft.Endpoint;
import com.gtnhrts.api.ui.MachineIoDraft.Point;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLine.PortBinding;
import com.gtnhrts.production.lines.ProductionLine.PortRole;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MachineIoDraftTest {
    private static final BlockPos3 MACHINE = new BlockPos3(10, 62, 15);
    private static final BlockPos3 IN = new BlockPos3(27, 65, 9);
    private static final BlockPos3 OUT = new BlockPos3(-12, 64, 30);

    private static Endpoint chest(BlockPos3 pos) {
        return new Endpoint(pos, StationType.STORAGE, null);
    }

    private static MachineIoDraft pickAll(StationType type) {
        MachineIoDraft io = new MachineIoDraft(1);
        assertTrue(io.pick(new Endpoint(MACHINE, type, null), List.of(), null).ok);
        assertTrue(io.pick(chest(IN), List.of(), null).ok);
        assertTrue(io.pick(chest(OUT), List.of(), null).ok);
        assertTrue(io.ready());
        return io;
    }

    @Test
    void bindsDistantChestsWithoutBlockingMachinesBetweenThem() {
        for (StationType type : List.of(StationType.GT_SINGLEBLOCK, StationType.GT_MULTIBLOCK, StationType.VANILLA_FURNACE)) {
            ProductionLine line = pickAll(type).build("ore", "洗矿", null);
            assertEquals(ProductionLine.Mode.SINGLE_MACHINE_PROXY, line.mode);
            assertEquals(MACHINE, line.machinePos);
            assertTrue(line.isInputPort(IN));
            assertTrue(line.isOutputPort(OUT));
            assertFalse(line.blocksPublicMachineAt(MACHINE));
            assertFalse(line.blocksPublicMachineAt(new BlockPos3(12, 64, 14)));
            assertNull(line.region);
            assertFalse(line.blocksPublicDepositAt(IN));
            assertFalse(line.blocksPublicStorageFetchAt(IN));
            assertFalse(line.blocksPublicDepositAt(OUT));
            assertFalse(line.blocksPublicStorageFetchAt(OUT));
        }
    }

    @Test
    void rejectsInvalidPointsWithoutAdvancingAndTreatsBothChestHalvesAsOne() {
        MachineIoDraft io = new MachineIoDraft(3);
        assertFalse(io.pick(chest(IN), List.of(), null).ok);
        assertEquals(Point.MACHINE, io.next());
        Endpoint machine = new Endpoint(MACHINE, StationType.GT_MULTIBLOCK, null);
        assertTrue(io.pick(machine, List.of(), null).ok);
        assertFalse(io.pick(machine, List.of(), null).ok);
        assertFalse(io.pick(chest(WorldStation.AE2_WIRELESS_POS), List.of(), null).ok);
        BlockPos3 other = new BlockPos3(IN.x + 1, IN.y, IN.z);
        assertTrue(io.pick(new Endpoint(IN, StationType.STORAGE, other), List.of(), null).ok);
        assertFalse(io.pick(chest(IN), List.of(), null).ok);
        assertFalse(io.pick(new Endpoint(other, StationType.STORAGE, IN), List.of(), null).ok);
        assertEquals(Point.OUTPUT, io.next());
        assertThrows(IllegalStateException.class, () -> io.build("x", "x", null));
        assertTrue(io.pick(chest(OUT), List.of(), null).ok);
    }

    @Test
    void reselectAndUndoOnlyAffectTheChosenEndpoint() {
        MachineIoDraft io = pickAll(StationType.GT_SINGLEBLOCK);
        io.select(Point.INPUT);
        assertFalse(io.ready());
        assertTrue(io.pick(chest(new BlockPos3(9, 62, 2)), List.of(), null).ok);
        io.undo();
        assertEquals(Point.INPUT, io.next());
        assertNull(io.pos(Point.INPUT));
        assertEquals(OUT, io.pos(Point.OUTPUT));
        assertEquals(MACHINE, io.pos(Point.MACHINE));
        assertTrue(io.pick(chest(IN), List.of(), null).ok);
        assertTrue(io.ready());
    }

    @Test
    void anotherLineCannotStealBoundMachineOrPairedChest() {
        ProductionLine old = pickAll(StationType.GT_SINGLEBLOCK).build("old", "已有", null);
        MachineIoDraft io = new MachineIoDraft(2);
        Endpoint hit = new Endpoint(MACHINE, StationType.GT_SINGLEBLOCK, null);
        assertFalse(io.pick(hit, List.of(old), null).ok);
        assertTrue(io.pick(hit, List.of(old), old.id).ok);
        Endpoint otherHalf = new Endpoint(new BlockPos3(28, 65, 9), StationType.STORAGE, IN);
        assertFalse(io.pick(otherHalf, List.of(old), null).ok);
        assertFalse(io.pick(chest(OUT), List.of(old), null).ok);
    }

    @Test
    void bothEditorsAllowSharedOutputOnlyForMachineProxies() {
        ProductionLine old = pickAll(StationType.GT_SINGLEBLOCK).build("old", "已有", null);
        BlockPos3 second = MACHINE.offset(1, 0, 0);
        BlockPos3 otherHalf = OUT.offset(1, 0, 0);
        var draft = UnifiedBindDraft.externalIoForMachine(second, "第二台");
        assertFalse(draft.pickMachineEndpointForTest(otherHalf, StationType.STORAGE, OUT, List.of(old)).ok);
        draft.setMode(UnifiedBindDraft.Mode.IO_OUTPUT);
        assertFalse(draft.pickMachineEndpointForTest(IN, StationType.STORAGE, null, List.of(old)).ok);
        assertTrue(draft.pickMachineEndpointForTest(otherHalf, StationType.STORAGE, OUT, List.of(old)).ok);
        assertEquals(1, draft.ioOutputs().size());

        MachineIoDraft io = new MachineIoDraft(1);
        assertTrue(io.pick(new Endpoint(second, StationType.GT_SINGLEBLOCK, null), List.of(old), null).ok);
        assertTrue(io.pick(chest(IN.offset(2, 0, 0)), List.of(old), null).ok);
        var region = new PassiveBlacklistStore.Region("独占", 1, 1, 1, 5, 5, 5);
        var passive = ProductionLine.passive("p", "被动", region, old.outputPorts, List.of());
        var box = ProductionLine.blackBox("b", "黑盒", region, List.of(), old.outputPorts, List.of());
        assertFalse(io.pick(chest(OUT), List.of(passive), null).ok);
        assertFalse(io.pick(chest(OUT), List.of(box), null).ok);
        assertFalse(io.pick(new Endpoint(OUT, StationType.STORAGE, IN), List.of(old), null).ok);
        assertTrue(io.pick(chest(OUT), List.of(old), null).ok);
        assertTrue(io.ready());
    }

    @Test
    void changingJustTheOutputKeepsTheMachineAndInputChest() {
        ProductionLine old = pickAll(StationType.GT_MULTIBLOCK).build("test", "测试", null);
        MachineIoDraft io = new MachineIoDraft(3);
        io.preview(old);
        assertTrue(io.ready());
        io.select(Point.OUTPUT);
        BlockPos3 newOutput = new BlockPos3(51, 78, -3);
        assertTrue(io.pick(chest(newOutput), List.of(old), old.id).ok);
        ProductionLine changed = io.build(old.id, old.name, old);
        assertEquals(MACHINE, changed.machinePos);
        assertTrue(changed.isInputPort(IN));
        assertTrue(changed.isOutputPort(newOutput));
        assertFalse(changed.isOutputPort(OUT));
    }

    @Test
    void emptyLegacyBoxSelectionDoesNotDisableNearbyMachinesAfterRepair() {
        PassiveBlacklistStore.Region region = new PassiveBlacklistStore.Region("旧选区", 1, 1, 1, 5, 5, 5);
        ProductionLine old = ProductionLine.singleMachineProxy("legacy", "旧机器", MACHINE, List.of(), List.of(), region);
        MachineIoDraft io = new MachineIoDraft(2);
        io.preview(old);
        assertFalse(io.ready());
        ProductionLine fixed = pickAll(StationType.GT_MULTIBLOCK).build(old.id, old.name, old);
        assertFalse(fixed.blocksPublicMachineAt(new BlockPos3(3, 3, 3)));
        assertFalse(fixed.blocksPublicStorageFetchAt(IN));
    }

    @Test
    void rebindRetainsFiltersExtraPortsAndExplicitProtection() {
        PassiveBlacklistStore.Region region = new PassiveBlacklistStore.Region("车间", 1, 1, 1, 5, 5, 5);
        PortBinding filter = PortBinding.filtered(new BlockPos3(50, 64, 8), PortRole.INPUT_PORT, Set.of("ore"), "矿石");
        PortBinding extra = PortBinding.generic(new BlockPos3(51, 64, 8), PortRole.INPUT_PORT);
        ProductionLine old = new ProductionLine("old", "已有", ProductionLine.Mode.SINGLE_MACHINE_PROXY,
                region, MACHINE, List.of(filter, extra), List.of(PortBinding.ae2Output()), List.of(), List.of(), false);
        ProductionLine changed = pickAll(StationType.GT_SINGLEBLOCK).build("other", "new", old);
        assertEquals("old", changed.id);
        assertEquals("已有", changed.name);
        assertFalse(changed.enabled);
        assertSame(region, changed.region);
        assertEquals(Set.of("ore"), changed.inputPorts.get(0).filterKeys);
        assertEquals("矿石", changed.inputPorts.get(0).label);
        assertSame(extra, changed.inputPorts.get(1));
        assertTrue(changed.isInputPort(IN));
        assertTrue(changed.isOutputPort(OUT));
        assertEquals(OUT.toString(), changed.outputPorts.get(0).label);
    }
}
