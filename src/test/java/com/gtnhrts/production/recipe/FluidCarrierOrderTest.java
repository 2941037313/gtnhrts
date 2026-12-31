package com.gtnhrts.production.recipe;

import com.gtnhrts.RtsConfig;
import cpw.mods.fml.relauncher.FMLInjectionData;
import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FluidCarrierOrderTest {
    private static final String CELL = "IC2:itemFluidCell@0";
    private static final String TANK = "gregtech:gt.blockmachines@120";
    private static final String FLASK = "gregtech:gt.Volumetric_Flask_Infinite@0~64000";

    @Test void sameOrderAfterConfigReloadAndNewDiscovery(@TempDir Path dir) {
        var old = RtsConfig.fluidCarrierOrder;
        var oldPref = RtsConfig.preferredFluidContainer;
        boolean recorder = RtsConfig.productionRecorderEnabled;
        try (var forge = org.mockito.Mockito.mockStatic(FMLInjectionData.class)) {
            Object[] injected = new Object[7];
            injected[6] = dir.toFile();
            forge.when(FMLInjectionData::data).thenReturn(injected);
            var order = new FluidCarrierOrder().including(List.of(CELL, TANK, FLASK, CELL));
            var moved = order.move(FLASK, CELL).toggle(CELL);
            assertEquals(List.of(FLASK, CELL, TANK), moved.models());
            assertEquals(-1, moved.priority(CELL, 99));
            assertSame(moved, moved.move(CELL, TANK));
            var file = dir.resolve("carriers.cfg").toFile();
            var cfg = new Configuration(file);
            RtsConfig.fluidCarrierOrder = moved;
            RtsConfig.writeSchedulingAndRecorderConfig(cfg);
            cfg.save();
            RtsConfig.fluidCarrierOrder = new FluidCarrierOrder();
            var reloaded = new Configuration(file);
            reloaded.load();
            RtsConfig.readSchedulingAndRecorderConfig(reloaded);
            var next = RtsConfig.fluidCarrierOrder.including(List.of(CELL, TANK, FLASK, "mod:new_tank@1"));
            assertArrayEquals(new String[]{FLASK, "!" + CELL, TANK, "mod:new_tank@1"}, next.save());
            assertFalse(next.enabled(CELL));
            assertTrue(next.toggle(CELL).priority(CELL, 0) > next.priority(TANK, 0));
            assertTrue(next.enabled("mod:new_tank@1"));
        } finally {
            RtsConfig.fluidCarrierOrder = old;
            RtsConfig.preferredFluidContainer = oldPref;
            RtsConfig.productionRecorderEnabled = recorder;
        }
    }

    @Test void allDisabledStaysDisabledAndFlaskSizesDoNotOverrideEachOther() {
        var other = FLASK.replace("64000", "8000");
        var order = new FluidCarrierOrder(CELL, TANK, FLASK, other).toggle(FLASK);
        assertTrue(order.enabled(other));
        for (var key : List.of(other, CELL, TANK)) order = order.toggle(key);
        assertTrue(order.customized());
        for (var key : order.models()) assertFalse(order.enabled(key));
        assertEquals(List.of(CELL, TANK, FLASK, other), order.toggle(TANK).models());
    }
}
