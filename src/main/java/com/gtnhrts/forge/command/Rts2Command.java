package com.gtnhrts.forge.command;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.core.command.CommandCodes;
import com.gtnhrts.rts.core.command.CommandRegistry;
import com.gtnhrts.rts.core.command.Rts2CommandParser;
import com.gtnhrts.rts.core.command.Rts2Request;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;

/**
 * Forge 1.7.10 client command {@code /rts2}. All parsing and authorization stay in the pure core;
 * this class only reads the local player, calls the bus and forwards localized feedback.
 */
public final class Rts2Command implements ICommand {

    public static final String NAME = "rts2";
    public static final String USAGE = "/rts2 <command> [key=value ...]";

    private final CommandBus bus;
    private final CommandRegistry registry;
    private final Rts2CommandBridge.CommandFeedback feedback;
    private final Supplier<CommandId> ids;
    private final DiagnosticSink diagnostics;

    public Rts2Command(CommandBus bus, CommandRegistry registry,
            Rts2CommandBridge.CommandFeedback feedback, Supplier<CommandId> ids,
            DiagnosticSink diagnostics) {
        this.bus = Objects.requireNonNull(bus, "bus");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.feedback = Objects.requireNonNull(feedback, "feedback");
        this.ids = Objects.requireNonNull(ids, "ids");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    @Override
    public String getCommandName() {
        return NAME;
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return USAGE;
    }

    @Override
    public List<String> getCommandAliases() {
        return Collections.emptyList();
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.thePlayer == null) {
            safeSend(CommandCodes.MSG_NOT_READY, Collections.emptyMap());
            return;
        }
        Optional<Rts2Request> parsed = Rts2CommandParser.parse(args);
        if (parsed.isEmpty()) {
            safeSend(CommandCodes.MSG_USAGE, Collections.emptyMap());
            return;
        }
        try {
            CommandId id = ids.get();
            if (id == null) {
                throw new IllegalStateException("command id supplier returned null");
            }
            Rts2Request request = parsed.get();
            RtsCommand command = new RtsCommand(id, request.name(), request.args(),
                    CommandOrigin.CHAT, minecraft.thePlayer.getUniqueID().toString());
            CommandResult result = bus.execute(command);
            Map<String, String> data = new LinkedHashMap<>(result.data());
            data.put("code", result.code());
            String messageKey = result.messageKey().isEmpty()
                    ? CommandCodes.MSG_OK : result.messageKey();
            feedback.send(messageKey, Collections.unmodifiableMap(data));
        } catch (Throwable failure) {
            reportInternalError(failure);
            safeSend(CommandCodes.MSG_INTERNAL_ERROR, Collections.singletonMap("code",
                    CommandCodes.RTS_CMD_001));
        }
    }

    private void reportInternalError(Throwable failure) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("messageKey", CommandCodes.MSG_INTERNAL_ERROR);
        fields.put("exceptionClass", failure.getClass().getName());
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "core", CommandCodes.RTS_CMD_001,
                    Severity.ERROR, "command.rts2.chat", "command", fields,
                    failure.getClass().getName(), null));
        } catch (Throwable ignored) {
            // A failing diagnostic sink must not escape the client command thread.
        }
    }

    private void safeSend(String messageKey, Map<String, String> data) {
        try {
            feedback.send(messageKey, data);
        } catch (Throwable ignored) {
            // Chat feedback is best effort at the Forge boundary.
        }
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        return true;
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args == null || args.length != 1 || args[0] == null) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        String prefix = "rts2.";
        for (String name : registry.names()) {
            if (name.startsWith(prefix) && name.substring(prefix.length()).startsWith(args[0])) {
                result.add(name.substring(prefix.length()));
            }
        }
        Collections.sort(result);
        return result;
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return false;
    }

    @Override
    public int compareTo(Object other) {
        if (other instanceof ICommand) {
            return getCommandName().compareTo(((ICommand) other).getCommandName());
        }
        return getCommandName().compareTo(String.valueOf(other));
    }
}
