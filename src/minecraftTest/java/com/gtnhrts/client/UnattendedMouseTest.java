package com.gtnhrts.client;

import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.util.MouseHelper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UnattendedMouseTest {
    @Test void enteringWorldAndOpeningScreensNeverRequireANativeMouse() {
        var client = mock(Minecraft.class);
        var previous = mock(MouseHelper.class);
        client.mouseHelper = previous;
        assertFalse(UnattendedMouse.active(client));

        UnattendedMouse.install(client);
        var mouse = client.mouseHelper;
        UnattendedMouse.install(client);
        assertSame(mouse, client.mouseHelper);
        try (var game = mockStatic(Minecraft.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(client);
            new AutoInputGuard().onClientTick(new TickEvent.ClientTickEvent(TickEvent.Phase.END));
            assertSame(mouse, client.mouseHelper);
            for (Runnable operation : new Runnable[] {
                    mouse::grabMouseCursor, mouse::mouseXYChange, mouse::ungrabMouseCursor }) {
                mouse.deltaX = 12;
                mouse.deltaY = -5;
                operation.run();
                assertEquals(0, mouse.deltaX);
                assertEquals(0, mouse.deltaY);
            }
        }
        UnattendedMouse.restore(client);
        assertSame(previous, client.mouseHelper);
        verifyNoInteractions(previous);
    }

    @Test void interactiveClientKeepsItsOwnMouseHelper() {
        var player = mock(Minecraft.class);
        player.mouseHelper = new MouseHelper();
        var normal = player.mouseHelper;
        var automated = mock(Minecraft.class);
        UnattendedMouse.install(automated);
        assertTrue(UnattendedMouse.active(automated));
        assertFalse(UnattendedMouse.active(player));
        UnattendedMouse.restore(player);
        assertSame(normal, player.mouseHelper);
        UnattendedMouse.restore(automated);
        assertNull(automated.mouseHelper);
    }
}
