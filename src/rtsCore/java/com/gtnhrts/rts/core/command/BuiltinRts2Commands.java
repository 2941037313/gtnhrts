package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.nav.PlayerControl;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Registers the two read-only/request-only built-ins owned by {@code core}. Status reads live rows
 * on every call and never caches them. Stop records an emergency-stop request; it never claims
 * that world actions were rolled back or that tasks already finished were undone.
 */
public final class BuiltinRts2Commands {

    private BuiltinRts2Commands() {
    }

    /**
     * Registers {@code rts2.status} and {@code rts2.stop}. {@code statusSource} may be null when the
     * module registry is unavailable; status then fails explicitly with {@code RTS-CMD-002}.
     * {@code rtsServices} is queried lazily so P019 can be registered after this call.
     */
    public static void register(CommandRegistry registry, StatusSource statusSource,
            RtsServices rtsServices, String coreVersion) {
        Objects.requireNonNull(registry, "registry");
        ModuleId core = new ModuleId("core");
        String version = coreVersion == null ? "" : coreVersion;
        registry.register("rts2.status", core, (context, command) ->
                status(context, command, statusSource, rtsServices, version));
        registry.register("rts2.stop", core, (context, command) ->
                stop(context, command, rtsServices));
    }

    private static CommandResult status(CommandContext context, RtsCommand command,
            StatusSource statusSource, RtsServices rtsServices, String version) {
        if (!command.args().isEmpty()) {
            return rejected(command, CommandCodes.RTS_CORE_013, CommandCodes.MSG_INVALID_ARGS);
        }
        if (statusSource == null) {
            return rejected(command, CommandCodes.RTS_CMD_002, CommandCodes.MSG_NOT_READY);
        }
        List<StatusSource.StatusRow> rows = statusSource.rows();
        if (rows == null) {
            return failed(command);
        }
        List<StatusSource.StatusRow> ordered = new ArrayList<>();
        for (StatusSource.StatusRow row : rows) {
            if (row == null) {
                return failed(command);
            }
            ordered.add(row);
        }
        ordered.sort(Comparator.comparing(StatusSource.StatusRow::id));
        Map<String, String> data = new LinkedHashMap<>();
        data.put("version", version);
        data.put("modules", formatRows(ordered));
        Optional<PlayerControl> control = rtsServices == null
                ? Optional.empty() : rtsServices.find(PlayerControl.class);
        if (control.isPresent()) {
            PlayerControl player = control.get();
            data.put("player.owner", player.owner().name());
            data.put("player.reason", player.reason().name());
        }
        return new CommandResult(command.id(), true, "", CommandCodes.MSG_STATUS_OK, data, 0L);
    }

    private static CommandResult stop(CommandContext context, RtsCommand command,
            RtsServices rtsServices) {
        if (!command.args().isEmpty()) {
            return rejected(command, CommandCodes.RTS_CORE_013, CommandCodes.MSG_INVALID_ARGS);
        }
        Optional<PlayerControl> control = rtsServices == null
                ? Optional.empty() : rtsServices.find(PlayerControl.class);
        if (control.isEmpty()) {
            return rejected(command, CommandCodes.RTS_CMD_002, CommandCodes.MSG_STOP_UNAVAILABLE);
        }
        PlayerControl player = control.get();
        player.requestEmergencyStop(context.tick());
        Map<String, String> data = new LinkedHashMap<>();
        data.put("player.owner", player.owner().name());
        return new CommandResult(command.id(), true, "", CommandCodes.MSG_STOP_ACCEPTED, data, 0L);
    }

    private static String formatRows(List<StatusSource.StatusRow> rows) {
        StringBuilder out = new StringBuilder();
        for (StatusSource.StatusRow row : rows) {
            if (out.length() > 0) {
                out.append(';');
            }
            out.append(row.id()).append('@').append(row.version()).append('=')
                    .append(row.state().name());
            if (row.reasonCode() != null && !row.reasonCode().isEmpty()) {
                out.append('(').append(row.reasonCode()).append(')');
            }
        }
        return out.toString();
    }

    private static CommandResult rejected(RtsCommand command, String code, String messageKey) {
        return new CommandResult(command.id(), false, code, messageKey, Map.of(), 0L);
    }

    private static CommandResult failed(RtsCommand command) {
        return new CommandResult(command.id(), false, CommandCodes.RTS_CMD_001,
                CommandCodes.MSG_FAILED, Map.of(), 0L);
    }
}
