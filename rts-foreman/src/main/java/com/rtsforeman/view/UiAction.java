package com.rtsforeman.view;

/**
 * Small, serialisable UI intents. Commands and HUD widgets only ever post one of these; the
 * actual work happens on the next client tick when {@link ActionBus#drain(net.minecraft.client.Minecraft)}
 * runs. That keeps a chat command from opening a screen while {@code GuiChat} is still closing and
 * keeps widget callbacks free of direct model / screen manipulation.
 */
public enum UiAction {
    /** Open the RTS Foreman preview window through {@code UiHosts}. */
    OPEN_PREVIEW,
    /** Close whichever RTS window is currently open. */
    CLOSE_WINDOW,
    /** Toggle the HUD's forced (dev preview) visibility flag. */
    TOGGLE_HUD_PREVIEW,
    /** Clear the HUD's forced visibility flag. */
    DISABLE_HUD_FORCE
}
