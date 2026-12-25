package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.ui.host.McUiBackend;
import net.minecraftforge.common.MinecraftForge;

/**
 * Instance-scoped Forge entry. Construction/registration does not open a screen or run page code;
 * actual client runtime registration is not invoked by headless r2Test and remains P147 work.
 */
public final class ForgeUiBootstrap {
    private final McUiBackend backend; private final UiScreenHooks hooks; private boolean registered;
    public ForgeUiBootstrap(McUiBackend backend) { if (backend == null) throw new IllegalArgumentException("backend"); this.backend = backend; this.hooks = new UiScreenHooks(backend); }
    public UiScreenHooks hooks() { return hooks; }
    public UiKeyBindings keyBindings() { return hooks.keys(); }
    public boolean available() { return backend.available(); }
    public synchronized boolean register() {
        if (registered || !backend.available()) return false;
        try { MinecraftForge.EVENT_BUS.register(hooks); registered = true; backend.attach(backend.host()); return true; }
        catch (RuntimeException failure) { registered = false; return false; }
    }
    public synchronized void dispose() {
        if (registered) { try { MinecraftForge.EVENT_BUS.unregister(hooks); } catch (RuntimeException ignored) { } }
        registered = false; backend.detach();
    }
    public synchronized boolean registered() { return registered; }
}
