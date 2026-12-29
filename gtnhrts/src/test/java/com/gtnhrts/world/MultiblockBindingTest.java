package com.gtnhrts.world;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.world.MultiblockBinding.Kind.*;
import static com.gtnhrts.world.StorageAccessConfig.Access.*;
import static org.junit.jupiter.api.Assertions.*;

class MultiblockBindingTest {
    private final BlockPos3 controller = new BlockPos3(-21, 64, 200);
    private final BlockPos3 in = controller.offset(1, 0, 0), out = controller.offset(-1, 0, 0);
    private final BlockPos3 fill = controller.offset(1, 0, 1), drain = controller.offset(-1, 3, 1);
    private final MultiblockBinding binding = new MultiblockBinding(42, Map.of(
            in, new MultiblockBinding.Port(ITEM_IN, 1), out, new MultiblockBinding.Port(ITEM_OUT, 2),
            fill, new MultiblockBinding.Port(FLUID_IN, 3), drain, new MultiblockBinding.Port(FLUID_OUT, 4)));

    private WorldStation station(BlockPos3 pos, boolean manual) {
        return WorldStation.gtMultiblock(pos, "blast", "EBF", 3, 42, 1800, false,
                manual ? List.of(MultiblockBinding.TAG + binding.encode()) : List.of(),
                List.of(in), List.of(out), List.of(fill), List.of(drain));
    }

    @Test void sharedPortsRequireExplicitCompatibleBindingAndOldPlansExpire(@TempDir Path dir) {
        var file = dir.resolve("work.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(file);
        rules.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        assertTrue(rules.setBinding(controller, binding));
        rules = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(binding, rules.binding(controller));
        assertEquals(List.of(drain), rules.binding(controller).positions(FLUID_OUT));
        assertEquals(ALLOWED, rules.stationAccess(station(controller, true), null));
        assertEquals(ATTACHMENT, rules.stationAccess(station(controller, false), null));
        var second = controller.offset(3, 0, 0);
        assertEquals(ATTACHMENT, rules.stationAccess(station(second, false), null));
        assertTrue(rules.setBinding(second, binding));
        assertEquals(1, rules.otherBindingCount(controller, in));
        assertEquals(ALLOWED, rules.stationAccess(station(second, true), null));
        var mismatch = new MultiblockBinding(42, Map.of(
                in, new MultiblockBinding.Port(ITEM_IN, 99), out, binding.ports().get(out)));
        assertFalse(rules.setBinding(second, mismatch));
        var reversed = new MultiblockBinding(42, Map.of(
                in, new MultiblockBinding.Port(ITEM_OUT, 1), fill, binding.ports().get(fill)));
        assertFalse(rules.setBinding(second, reversed));
        assertEquals(binding, rules.binding(second));
        assertTrue(rules.setBinding(second, null));
        assertEquals(0, rules.otherBindingCount(controller, in));
        assertEquals(ATTACHMENT, rules.stationAccess(station(second, false), null));
        rules.setMachineRule(out, StorageAccessConfig.MachineRule.BLACKLIST);
        assertEquals(ATTACHMENT, rules.stationAccess(station(controller, true), null));
        assertFalse(rules.setBinding(controller, binding));
        assertTrue(rules.setBinding(controller, null));
        rules.setMachineRule(out, StorageAccessConfig.MachineRule.DEFAULT);
        assertEquals(ATTACHMENT, rules.stationAccess(station(controller, true), null));
        assertEquals(ALLOWED, rules.stationAccess(station(controller, false), null));
        assertTrue(StorageAccessConfig.createIsolatedForTest(file).bindings().isEmpty());
    }

    @Test void allowMixedIoButRequireBothDirections() {
        assertFalse(MultiblockBinding.complete(Map.of(in, binding.ports().get(in), fill, binding.ports().get(fill))));
        assertTrue(MultiblockBinding.complete(Map.of(out, binding.ports().get(out), fill, binding.ports().get(fill))));
        assertThrows(IllegalArgumentException.class, () -> MultiblockBinding.decode("42;2,2,2:ITEM_IN:1"));
    }
}
