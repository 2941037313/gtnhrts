package com.gtnhrts.rts.automation.step1.storage;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.command.CommandCodes;
import com.gtnhrts.rts.core.command.CommandRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Synchronous command handlers for {@code step1.storage.check}, {@code step1.storage.fetch} and
 * {@code step1.storage.deposit}. They validate args strictly, create and START a real TaskService
 * task ({@code step1.inventory_check} / {@code step1.storage_transfer}) and return the accepted
 * terminal acknowledgement with {@code taskId}; world completion is reported by the task, never
 * faked here. No inventory is touched by a command.
 *
 * <p>Register <b>once</b> at module load (see {@link #register(CommandRegistry, ModuleId, Supplier,
 * TaskService)}); every invocation resolves the current world-scoped {@link Step1StorageService}
 * from the supplier and rejects with {@code RTS-CMD-002} when no world is active. Identical
 * CommandIds are idempotent through the P015 CommandBus; a second distinct CommandId creates a
 * second task, so UI should reuse the requestId when retrying. No attributes are required; a
 * {@code dryRun} attribute is rejected because storage moves are not dry-runnable.</p>
 */
public final class Step1StorageCommands {
    public static final List<String> COMMANDS = List.of(Step1StorageCodes.CMD_CHECK,
            Step1StorageCodes.CMD_FETCH, Step1StorageCodes.CMD_DEPOSIT);
    private static final Set<String> TRANSFER_ARGS = Set.of(Step1StorageRequests.PARAM_STORAGE,
            Step1StorageRequests.PARAM_ITEM, Step1StorageRequests.PARAM_COUNT);
    private static final int MAX_STORAGE_ID_LENGTH = 128;
    private static final long MAX_ITEM_LENGTH = Step1StorageKeys.MAX_CANONICAL_LENGTH;

    private final Supplier<Step1StorageService> sessions;
    private final TaskService tasks;
    private final Runnable onAccepted;

    public Step1StorageCommands(Supplier<Step1StorageService> sessions, TaskService tasks) {
        this(sessions, tasks, null);
    }

    public Step1StorageCommands(Supplier<Step1StorageService> sessions, TaskService tasks,
            Runnable onAccepted) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.onAccepted = onAccepted;
    }

    /**
     * Registers the three W3 commands once and returns the instance. Throws when a name is already
     * owned by another module so a wiring conflict is visible at startup instead of silently
     * leaving a stale handler.
     */
    public static Step1StorageCommands register(CommandRegistry registry, ModuleId owner,
            Supplier<Step1StorageService> sessions, TaskService tasks) {
        return register(registry, owner, sessions, tasks, null);
    }

    /**
     * Register-once overload with an explicit-start callback: a command accepted from a player-owned
     * screen records user intent so W7 can re-arm after the screen closes (the task stays queued
     * READY while the player owns the screen and never steals focus).
     */
    public static Step1StorageCommands register(CommandRegistry registry, ModuleId owner,
            Supplier<Step1StorageService> sessions, TaskService tasks, Runnable onAccepted) {
        Step1StorageCommands commands = new Step1StorageCommands(sessions, tasks, onAccepted);
        int registered = commands.register(registry, owner);
        if (registered != COMMANDS.size()) {
            throw new IllegalStateException("step1.storage command registration conflict: " + registered);
        }
        return commands;
    }

    /** Registers owned command names; returns the number newly registered. */
    public int register(CommandRegistry registry, ModuleId owner) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(owner, "owner");
        int count = 0;
        if (registry.register(Step1StorageCodes.CMD_CHECK, owner, this::check)) count++;
        if (registry.register(Step1StorageCodes.CMD_FETCH, owner, this::fetch)) count++;
        if (registry.register(Step1StorageCodes.CMD_DEPOSIT, owner, this::deposit)) count++;
        return count;
    }

    /** Synchronous handler body; the command bus invokes it on the main thread. */
    public CommandResult handle(CommandContext context, RtsCommand command) {
        if (command == null) throw new IllegalArgumentException("command required");
        if (Step1StorageCodes.CMD_CHECK.equals(command.name())) return check(context, command);
        if (Step1StorageCodes.CMD_FETCH.equals(command.name())) return fetch(context, command);
        if (Step1StorageCodes.CMD_DEPOSIT.equals(command.name())) return deposit(context, command);
        return invalidArgs(command, Step1StorageCodes.MSG_BAD_ARGS);
    }

    private CommandResult check(CommandContext context, RtsCommand command) {
        if (!commonValid(context, command) || !command.args().isEmpty()) {
            return invalidArgs(command, Step1StorageCodes.MSG_BAD_ARGS);
        }
        Step1StorageService session = readySession(command);
        if (session == null) return sessionRejected(command);
        return createAndStart(command, new TaskSpec(Step1StorageService.INVENTORY_CHECK_KIND,
                Step1StorageCodes.TITLE_CHECK, null, Map.of()), Map.of());
    }

    private CommandResult fetch(CommandContext context, RtsCommand command) {
        return transfer(context, command, Step1TransferDirection.FETCH);
    }

    private CommandResult deposit(CommandContext context, RtsCommand command) {
        return transfer(context, command, Step1TransferDirection.DEPOSIT);
    }

    private CommandResult transfer(CommandContext context, RtsCommand command,
            Step1TransferDirection direction) {
        if (!commonValid(context, command)) return invalidArgs(command, Step1StorageCodes.MSG_BAD_ARGS);
        if (!TRANSFER_ARGS.equals(command.args().keySet())) {
            return invalidArgs(command, Step1StorageCodes.MSG_BAD_ARGS);
        }
        String storageId = command.args().get(Step1StorageRequests.PARAM_STORAGE);
        if (!validStorageId(storageId)) return invalidArgs(command, Step1StorageCodes.MSG_BAD_STORAGE);
        String itemText = command.args().get(Step1StorageRequests.PARAM_ITEM);
        final com.gtnhrts.rts.api.resource.ItemKey item;
        try {
            if (itemText == null || itemText.length() > MAX_ITEM_LENGTH) {
                throw new IllegalArgumentException("item too long");
            }
            item = Step1StorageKeys.parseItem(itemText);
        } catch (RuntimeException invalid) {
            return invalidArgs(command, Step1StorageCodes.MSG_BAD_ITEM);
        }
        final int count;
        try {
            count = Step1StorageRequests.parseCount(command.args().get(Step1StorageRequests.PARAM_COUNT));
        } catch (RuntimeException invalid) {
            return invalidArgs(command, Step1StorageCodes.MSG_BAD_COUNT);
        }
        Step1StorageService session = readySession(command);
        if (session == null) return sessionRejected(command);
        Step1StorageService.ResolvedStorage resolved;
        try {
            resolved = session.resolveStorage(storageId);
        } catch (RuntimeException unavailable) {
            resolved = null;
        }
        if (resolved == null) {
            Map<String, String> data = new LinkedHashMap<>();
            data.put("code", Step1StorageCodes.RES_UNKNOWN);
            data.put("storage", storageId);
            return new CommandResult(command.id(), false, Step1StorageCodes.RES_UNKNOWN,
                    Step1StorageCodes.MSG_UNKNOWN_STORAGE, data, 0L);
        }
        if (!resolved.usable()) {
            Map<String, String> data = new LinkedHashMap<>();
            data.put("code", resolved.code());
            data.put("storage", storageId);
            return new CommandResult(command.id(), false, resolved.code(), resolved.messageKey(), data, 0L);
        }
        Step1StorageRequests.TransferArgs args = new Step1StorageRequests.TransferArgs(resolved.ref(), item,
                count, direction);
        Map<String, String> params;
        try {
            params = Step1StorageRequests.encodeParams(args);
        } catch (RuntimeException invalid) {
            return invalidArgs(command, Step1StorageCodes.MSG_BAD_ARGS);
        }
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("direction", direction.token());
        extra.put("storage", resolved.ref().id().value());
        extra.put("count", Integer.toString(count));
        return createAndStart(command, new TaskSpec(Step1StorageService.STORAGE_TRANSFER_KIND,
                Step1StorageCodes.TITLE_TRANSFER, null, params), extra);
    }

    /** Shared command-origin/context checks: PLAYER_UI only and no dry-run attribute. */
    private static boolean commonValid(CommandContext context, RtsCommand command) {
        if (context == null || command == null || !context.id().equals(command.id())) return false;
        if (command.origin() != CommandOrigin.PLAYER_UI || context.origin() != CommandOrigin.PLAYER_UI) {
            return false;
        }
        return !context.attributes().containsKey("dryRun");
    }

    /** Resolves the current world session; null means "not ready" (caller rejects RTS-CMD-002). */
    private Step1StorageService readySession(RtsCommand command) {
        Step1StorageService session;
        try {
            session = sessions.get();
        } catch (RuntimeException unavailable) {
            session = null;
        }
        if (session == null || !session.installed()) return null;
        try {
            if (!session.worldAvailable()) return null;
            if (!session.commandAllowed()) return null;
            if (Step1StorageService.hasRecoveringTask(tasks)) return null;
            if (Step1StorageService.hasActiveCraftOrder(tasks)) return null;
        } catch (RuntimeException unavailable) {
            return null;
        }
        return session;
    }

    private CommandResult sessionRejected(RtsCommand command) {
        return new CommandResult(command.id(), false, Step1StorageCodes.NOT_READY,
                Step1StorageCodes.MSG_NOT_READY,
                Map.of("code", Step1StorageCodes.NOT_READY), 0L);
    }

    /** Creates the task and immediately STARTs it; the returned terminal is only acceptance. */
    private CommandResult createAndStart(RtsCommand command, TaskSpec spec, Map<String, String> extraData) {
        TaskOutcome created;
        try {
            created = tasks.create(spec);
        } catch (RuntimeException unavailable) {
            return new CommandResult(command.id(), false, CommandCodes.RTS_CMD_001,
                    CommandCodes.MSG_INTERNAL_ERROR, Map.of("code", CommandCodes.RTS_CMD_001), 0L);
        }
        if (created == null || !created.accepted()) {
            String code = created == null || created.failure() == null ? CommandCodes.RTS_CMD_001
                    : created.failure().code();
            String messageKey = created == null || created.failure() == null
                    ? CommandCodes.MSG_FAILED : created.failure().messageKey();
            return new CommandResult(command.id(), false, code, messageKey, Map.of("code", code),
                    created == null ? 0L : Math.max(0L, created.revision()));
        }
        TaskId taskId = created.taskId();
        TaskOutcome started;
        try {
            started = tasks.apply(taskId, TaskAction.START, created.revision());
        } catch (RuntimeException unavailable) {
            started = null;
        }
        if (started == null || !started.accepted()) {
            String code = started == null || started.failure() == null ? CommandCodes.RTS_CMD_001
                    : started.failure().code();
            String messageKey = started == null || started.failure() == null
                    ? CommandCodes.MSG_FAILED : started.failure().messageKey();
            cancelQuietly(taskId);
            return new CommandResult(command.id(), false, code, messageKey, Map.of("code", code),
                    started == null ? Math.max(0L, created.revision()) : Math.max(0L, started.revision()));
        }
        Map<String, String> data = new LinkedHashMap<>();
        data.put("taskId", taskId.canonical());
        data.put("kind", spec.kind().id());
        if (extraData != null) data.putAll(extraData);
        if (onAccepted != null) {
            try {
                onAccepted.run();
            } catch (RuntimeException ignored) {
                // Intent tracking is best-effort; the task is already queued READY.
            }
        }
        return new CommandResult(command.id(), true, "", Step1StorageCodes.MSG_OK, data,
                Math.max(0L, started.revision()));
    }

    private void cancelQuietly(TaskId taskId) {
        try {
            TaskView view = tasks.find(taskId).orElse(null);
            if (view != null && !view.state().isTerminal()) {
                tasks.apply(taskId, TaskAction.CANCEL, view.revision());
            }
        } catch (RuntimeException ignored) {
            // The task stays DRAFT and can be cancelled by the user; the command is already rejected.
        }
    }

    private static CommandResult invalidArgs(RtsCommand command, String messageKey) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("code", Step1StorageCodes.INVALID_ARGS);
        return new CommandResult(command.id(), false, Step1StorageCodes.INVALID_ARGS, messageKey, data, 0L);
    }

    private static boolean validStorageId(String value) {
        if (value == null || value.isBlank() || value.length() > MAX_STORAGE_ID_LENGTH) return false;
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) return false;
        }
        return true;
    }
}
