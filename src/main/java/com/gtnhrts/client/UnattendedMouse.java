package com.gtnhrts.client;

import net.minecraft.client.Minecraft;
import net.minecraft.util.MouseHelper;

/** Test clients dispatch clicks to widgets. Changing screens must never grab or center the desktop pointer. */
public final class UnattendedMouse extends MouseHelper {
    private final MouseHelper previous;

    private UnattendedMouse(MouseHelper previous) {
        this.previous = previous;
    }

    public static boolean active(Minecraft client) {
        return client != null && client.mouseHelper instanceof UnattendedMouse;
    }

    public static void install(Minecraft client) {
        if (!active(client)) client.mouseHelper = new UnattendedMouse(client.mouseHelper);
    }

    public static void restore(Minecraft client) {
        if (client.mouseHelper instanceof UnattendedMouse mouse) client.mouseHelper = mouse.previous;
    }

    @Override public void grabMouseCursor() { deltaX = deltaY = 0; }
    @Override public void ungrabMouseCursor() { deltaX = deltaY = 0; }
    @Override public void mouseXYChange() { deltaX = deltaY = 0; }
}
