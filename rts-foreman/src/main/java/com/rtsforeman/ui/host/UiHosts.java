package com.rtsforeman.ui.host;

/**
 * Static access point for the UI host. {@code InputMode} and {@code ActionBus} call
 * {@link #get()} so no Minecraft/UI code needs to know about the concrete host class.
 */
public final class UiHosts {

    private UiHosts() {}

    /** The single window host; never null. */
    public static UiHost get() {
        return SingleWindowHost.INSTANCE;
    }
}
