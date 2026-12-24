package com.gtnhrts.forge.command;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.core.command.CommandRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.relauncher.Side;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraftforge.client.ClientCommandHandler;

/**
 * Thin client-only registration bridge for {@code /rts2}. It registers one local client command;
 * it never registers a server command, network channel or server-side handler.
 */
public final class Rts2CommandBridge {

    /** P014 adapter that presents a command result through the localized chat pipeline. */
    @FunctionalInterface
    public interface CommandFeedback {

        void send(String messageKey, Map<String, String> data);
    }

    private static boolean registered;

    private Rts2CommandBridge() {
    }

    /**
     * Registers {@code /rts2} once on a Minecraft client. A non-client side and repeated calls are
     * ignored. A null {@code idSupplier} uses random command ids.
     */
    public static synchronized void register(CommandBus bus, CommandRegistry registry,
            CommandFeedback feedback, Supplier<CommandId> idSupplier, DiagnosticSink diagnostics) {
        Objects.requireNonNull(bus, "bus");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(feedback, "feedback");
        Objects.requireNonNull(diagnostics, "diagnostics");
        if (FMLCommonHandler.instance().getSide() != Side.CLIENT) {
            return;
        }
        if (registered) {
            return;
        }
        Supplier<CommandId> ids = idSupplier == null
                ? () -> new CommandId(UUID.randomUUID()) : idSupplier;
        ClientCommandHandler.instance.registerCommand(new Rts2Command(bus, registry, feedback, ids,
                diagnostics));
        registered = true;
    }
}
