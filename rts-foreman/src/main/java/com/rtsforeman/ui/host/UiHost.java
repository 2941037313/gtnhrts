package com.rtsforeman.ui.host;

import net.minecraft.client.Minecraft;

/**
 * Abstraction over "the place our RTS windows are opened". There is exactly one implementation for
 * now ({@link SingleWindowHost}); {@code UiHosts.get()} is the only entry point callers should use.
 *
 * <p>Contract: opening never happens synchronously from a command — producers post an action to
 * {@code view.ActionBus}, which calls {@link #open(WindowRequest)} on the next client tick. While
 * {@link #current()} is non-null, {@code InputMode.current(mc)} reports {@code RTS_PANEL}.</p>
 */
public interface UiHost {

    /** Open the requested window, replacing any window this host currently owns. */
    void open(WindowRequest request);

    /** Close the window this host currently owns, if it is still the screen on display. */
    void close();

    /**
     * The window this host owns and that is <em>actually still shown</em>, or null. This validates
     * the live {@code mc.currentScreen} (it must be a ModularUI2 {@code IMuiScreen} wrapping our
     * screen), so pressing ESC makes this return null immediately.
     */
    UiWindow current();

    /**
     * Per-tick reconciliation: clear the cached window if Minecraft is no longer showing it (ESC,
     * close button, another screen opening on top of ours, ...). Called from
     * {@code ClientTickHandler} at the END of every client tick, and safe to call at any time.
     */
    void reconcile(Minecraft mc);
}
