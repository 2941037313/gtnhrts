package com.gtnhrts.world;

import com.gtnhrts.production.lines.FacilityDraft;
import com.gtnhrts.production.lines.ProductionLineStore;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityHopper;
import net.minecraft.world.World;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LineChestRoleTest {
    @Test void ordinaryAndOutputChestsStayPublicNextToHoppersUnlessExplicitlyBuffered() {
        var world = mock(World.class);
        var pos = new BlockPos3(4, 65, 3);
        var lines = ProductionLineStore.get();
        var registry = StationRegistry.get();
        when(world.getTileEntity(4, 65, 3)).thenReturn(new TileEntityChest());
        when(world.getTileEntity(4, 64, 3)).thenReturn(new TileEntityHopper());
        lines.clearAllInMemory();
        try {
            assertFalse(registry.isAutomationBufferStorage(world, pos));
            var draft = new FacilityDraft("site", "测试", pos.up(), null);
            draft.addPort(pos, false, false, "");
            lines.putLine(draft.build());
            assertFalse(registry.isAutomationBufferStorage(world, pos));
            draft.outputs.clear();
            draft.buffers.add(pos);
            lines.putLine(draft.build());
            assertTrue(registry.isAutomationBufferStorage(world, pos));
            when(world.getTileEntity(4, 64, 3)).thenReturn(null);
            assertTrue(registry.isAutomationBufferStorage(world, pos));
            assertTrue(lines.isBlockedFromPublicDeposit(pos));
            assertTrue(lines.isBlockedFromPublicStorageFetch(pos));
        } finally {
            lines.clearAllInMemory();
        }
    }
}
