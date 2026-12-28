package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.ui.host.McUiBackend;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import java.util.function.IntConsumer;
import org.lwjgl.input.Keyboard;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.GuiOpenEvent;

/** Forge event subscriber: forwards only client-tick and screen-focus transitions to P107. */
public final class UiScreenHooks {
    private final McUiBackend backend; private final UiKeyBindings keys = new UiKeyBindings(); private long clientTick;
    private final IntConsumer pressed;
    public UiScreenHooks(McUiBackend backend) { this(backend, key -> {}); }
    UiScreenHooks(McUiBackend backend, IntConsumer pressed) {
        if (backend == null) throw new IllegalArgumentException("backend");
        this.backend = backend;
        this.pressed = pressed;
    }
    @SubscribeEvent public void onKey(InputEvent.KeyInputEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.currentScreen != null || mc.thePlayer == null || mc.theWorld == null
                || !mc.inGameHasFocus || !Keyboard.getEventKeyState() || Keyboard.isRepeatEvent()) return;
        if (Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL)
                || Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU)
                || Keyboard.isKeyDown(Keyboard.KEY_LMETA) || Keyboard.isKeyDown(Keyboard.KEY_RMETA)) return;
        if (Keyboard.getEventKey() > 0) pressed.accept(Keyboard.getEventKey());
    }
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
