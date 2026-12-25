package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.ui.host.McUiBackend;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.GuiOpenEvent;

/** Forge event subscriber: forwards only client-tick and screen-focus transitions to P107. */
public final class UiScreenHooks {
    private final McUiBackend backend; private final UiKeyBindings keys = new UiKeyBindings(); private long clientTick;
    public UiScreenHooks(McUiBackend backend) { if (backend == null) throw new IllegalArgumentException("backend"); this.backend = backend; }
    public UiKeyBindings keys() { return keys; }
    @SubscribeEvent public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        clientTick++;
        try { backend.tick(clientTick); } catch (RuntimeException failure) { backend.host(); if (backend.host() != null) backend.host().onFocusLost(); }
    }
    @SubscribeEvent public void onGuiOpen(GuiOpenEvent event) {
        try {
            if (backend.host() == null || !backend.host().isScreenOpen()) return;
            Minecraft mc = Minecraft.getMinecraft();
            if (event.gui != null && mc != null && mc.currentScreen != null && mc.currentScreen != event.gui && !(event.gui instanceof com.gtnhrts.rts.ui.host.McUiScreen)) backend.host().onFocusLost();
        } catch (RuntimeException ignored) { }
    }
}
