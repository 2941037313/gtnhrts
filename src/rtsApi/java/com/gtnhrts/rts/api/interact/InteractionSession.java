package com.gtnhrts.rts.api.interact;

/** Opaque interaction session handle; holds no Minecraft references. */
public interface InteractionSession {

    String sessionId();

    InteractionTarget target();

    SessionState state();

    /** Confirmed window identity; null until the server window is confirmed. */
    WindowIdentity identity();

    long openedAtTick();
}
