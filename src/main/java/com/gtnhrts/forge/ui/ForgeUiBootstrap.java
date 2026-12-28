package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.ui.host.McUiBackend;
import cpw.mods.fml.common.FMLCommonHandler;
import net.minecraftforge.common.MinecraftForge;

/**
 * Instance-scoped Forge entry. Construction/registration does not open a screen or run page code;
 * actual client runtime registration is not invoked by headless r2Test and remains P147 work.
 */
public final class ForgeUiBootstrap {
    private final McUiBackend backend; private final UiScreenHooks hooks; private boolean registered;
    public ForgeUiBootstrap(McUiBackend backend) { this(backend, new UiScreenHooks(backend)); }
    ForgeUiBootstrap(McUiBackend backend, UiScreenHooks hooks) {
        this.backend = backend;
        this.hooks = hooks;
    }
    public UiScreenHooks hooks() { return hooks; }
    public UiKeyBindings keyBindings() { return hooks.keys(); }
    public boolean available() { return backend.available(); }
    public synchronized boolean register() {
        if (registered || !backend.available()) return false;
        try {
            backend.attach(backend.host());
            MinecraftForge.EVENT_BUS.register(hooks);
            registered = true;
            FMLCommonHandler.instance().bus().register(hooks);
            return true;
        } catch (RuntimeException | LinkageError failure) { dispose(); throw failure; }
    }
    public synchronized void dispose() {
        if (registered) {
            try { MinecraftForge.EVENT_BUS.unregister(hooks); } catch (RuntimeException ignored) { }
            try { FMLCommonHandler.instance().bus().unregister(hooks); } catch (RuntimeException ignored) { }
        }
        registered = false; backend.detach();
    }
    public synchronized boolean registered() { return registered; }
}
