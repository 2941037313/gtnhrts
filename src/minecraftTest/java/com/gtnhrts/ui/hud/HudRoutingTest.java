package com.gtnhrts.ui.hud;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.screen.Builder3DHud.GlobalToastBus;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.settings.GameSettings;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class HudRoutingTest {
    @BeforeEach
    @AfterEach
    void clearPendingNotices() {
        GlobalToastBus.clearForTest();
    }

    @Test
    void pendingNoticeIsForwardedOnceAndAlreadyPublishedNoticesAreNotRepeated() {
        try (var bridge = mockStatic(MuoniumIslandBridge.class);
             var island = mockStatic(RtsDynamicIsland.class)) {
            var view = mock(RtsDynamicIsland.class);
            island.when(RtsDynamicIsland::get).thenReturn(view);
            GlobalToastBus.post("正在检查库存");
            RtsHudOverlay.drainGlobalToastToIsland(1000L);
            RtsHudOverlay.drainGlobalToastToIsland(1010L);
            GlobalToastBus.postWithMeta("正在检查库存", "info", true);
            RtsHudOverlay.drainGlobalToastToIsland(1020L);
            bridge.verify(() -> MuoniumIslandBridge.publishNotice("GTNH-RTS", "正在检查库存", "info"), times(1));
        }
    }

    @Test
    void eventHandlersDrawOnceAndRespectGuiBuilderAndHudSwitches() {
        var hud = new RtsHudOverlay();
        var start = new TickEvent.RenderTickEvent(TickEvent.Phase.START, 0);
        var text = new RenderGameOverlayEvent.Post(new RenderGameOverlayEvent(0, null, 0, 0),
                RenderGameOverlayEvent.ElementType.TEXT);
        boolean previous = RtsConfig.showHud;
        try (var game = mockStatic(Minecraft.class);
             var controller = mockStatic(ClientRtsController.class);
             var angelica = mockStatic(AngelicaHudHook.class);
             var prewarm = mockStatic(UiPrewarmer.class);
             var island = mockStatic(RtsDynamicIsland.class)) {
            var mc = mock(Minecraft.class);
            mc.thePlayer = mock(EntityClientPlayerMP.class);
            mc.theWorld = mock(WorldClient.class);
            mc.gameSettings = mock(GameSettings.class);
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            var builder = mock(ClientRtsController.class);
            controller.when(ClientRtsController::get).thenReturn(builder);
            var view = mock(RtsDynamicIsland.class);
            island.when(RtsDynamicIsland::get).thenReturn(view);
            prewarm.when(UiPrewarmer::isGpuPrewarmComplete).thenReturn(true);
            RtsConfig.showHud = true;

            hud.onRenderTick(start);
            hud.onRenderOverlay(text);
            RtsHudOverlay.onAngelicaPostRenderHud();
            verify(view).renderHud(mc, false);

            hud.onRenderTick(start);
            angelica.when(AngelicaHudHook::isHudCacheOverrideActive).thenReturn(true);
            hud.onRenderOverlay(text);
            verifyNoMoreInteractions(view);
            angelica.when(AngelicaHudHook::isHudCacheOverrideActive).thenReturn(false);
            RtsHudOverlay.onAngelicaPostRenderHud();
            verify(view, times(2)).renderHud(mc, false);

            hud.onRenderTick(start);
            mc.currentScreen = new GuiChat();
            hud.onRenderOverlay(text);
            RtsHudOverlay.onAngelicaPostRenderHud();
            var gui = new GuiScreenEvent.DrawScreenEvent.Post(mc.currentScreen, 0, 0, 0);
            hud.onGuiDrawPost(gui);
            hud.onGuiDrawPost(gui);
            verify(view).renderHud(mc, true);

            hud.onRenderTick(start);
            mc.currentScreen = new GuiScreen();
            hud.onGuiDrawPost(new GuiScreenEvent.DrawScreenEvent.Post(mc.currentScreen, 0, 0, 0));
            mc.currentScreen = null;
            when(builder.isEnabled()).thenReturn(true);
            hud.onRenderOverlay(text);
            when(builder.isEnabled()).thenReturn(false);
            RtsConfig.showHud = false;
            RtsHudOverlay.onAngelicaPostRenderHud();
            RtsConfig.showHud = true;
            mc.gameSettings.hideGUI = true;
            hud.onRenderOverlay(text);
            mc.gameSettings.hideGUI = false;
            mc.gameSettings.showDebugInfo = true;
            RtsHudOverlay.onAngelicaPostRenderHud();
            verifyNoMoreInteractions(view);
        } finally {
            RtsConfig.showHud = previous;
            hud.onRenderTick(start);
        }
    }
}
