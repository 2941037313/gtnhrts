package com.gtnhrts.forge;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.util.Objects;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Advances R2 only on the client tick END phase; no server tick listener is registered. */
public final class ForgeTickBridge {

    private static final Logger LOGGER = LogManager.getLogger("gtnhrts.r2");
    private final R2Runtime runtime;

    public ForgeTickBridge(R2Runtime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event == null || event.phase != TickEvent.Phase.END) {
            return;
        }
        try {
            runtime.tick();
        } catch (RuntimeException failure) {
            LOGGER.warn("R2 tick boundary failure {}", failure.getClass().getName());
        }
    }
}
