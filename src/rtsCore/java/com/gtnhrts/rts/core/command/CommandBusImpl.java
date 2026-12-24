package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Single-writer idempotent command bus. All state is owned by the constructing main thread; no
 * locks, worker threads or background timers are created. Durable BEGIN/RESULT records are written
 * through {@link CommandLog}; memory caches only what was successfully recorded.
 */
public final class CommandBusImpl implements CommandBus {

    private static final Pattern COMMAND_NAME = Pattern.compile("[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)+");
    private static final Pattern ARG_KEY = Pattern.compile("[a-zA-Z0-9_.-]{1,64}");
    private static final int MAX_ARGS = 32;
    private static final int MAX_ARG_VALUE_LENGTH = 1024;

    private final ScopeId scope;
    private final CommandRegistry registry;
    private final CommandLog log;
    private final MainThread mainThread;
    private final Ticker ticker;
    private final CommandAudit audit;
    private final Map<CommandId, StoredRecord> records = new LinkedHashMap<>();
    private CommandAuthorizer authorizer = new LocalCommandAuthorizer();
    private boolean authorizerSet;
    private boolean blocked;
    private boolean inHandler;

    /**
     * @param scope player scope whose shared intent stream stores this bus's records
     * @param registry handler registry already populated with built-ins and module commands
     * @param log durable append-only port (for example {@link JournalCommandLog})
     * @param diagnostics audit sink, also used for the single replay-blocked ERROR event
     * @param mainThread main-thread assertion port; foreign-thread calls throw {@code RTS-RUN-001}
     * @param ticker current session tick recorded as {@code atTick} and given to handlers
     * @param clock wall clock used only for diagnostic {@code atMs}
     * @param sessionId injected diagnostic session label
     */
    public CommandBusImpl(ScopeId scope, CommandRegistry registry, CommandLog log,
            DiagnosticSink diagnostics, MainThread mainThread, Ticker ticker,
            Clock clock, String sessionId) {
        this.scope = Objects.requireNonNull(scope, "scope");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.log = Objects.requireNonNull(log, "log");
        Objects.requireNonNull(diagnostics, "diagnostics");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(sessionId, "sessionId");
        this.audit = new CommandAudit(diagnostics, clock, sessionId);
        replay();
    }

    /** Replaces the default local policy once at startup. A second explicit call is a wiring error. */
    public void setAuthorizer(CommandAuthorizer replacement) {
        Objects.requireNonNull(replacement, "replacement");
        if (authorizerSet) {
            throw new IllegalStateException("command authorizer already set");
        }
        authorizer = replacement;
        authorizerSet = true;
    }

    @Override
    public CommandResult execute(RtsCommand command) {
        return execute(command, Map.of());
    }

    @Override
    public CommandResult execute(RtsCommand command, Map<String, String> attributes) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(attributes, "attributes");
        mainThread.assertMainThread("command.execute");
        if (inHandler) {
            throw new IllegalStateException("reentrant command execution is not allowed");
        }
        List<String> attributeKeys = sortedAttributeKeys(attributes);
        String digest = CommandRecords.argsDigest(command.name(), command.args());
        long tick = ticker.tick();
        if (blocked) {
            CommandResult result = unresolved(command.id(), CommandCodes.MSG_RECORD_UNREADABLE);
            audit.emit(command, digest, attributeKeys, false, ownerOf(command.name()), result);
            return result;
        }
        if (!validShape(command)) {
            return rejectAndRecord(command, digest, attributeKeys, tick, ownerOf(command.name()),
                    CommandCodes.RTS_CORE_013, CommandCodes.MSG_INVALID_ARGS);
        }
        CommandContext context = new CommandContext(command.id(), command.origin(), command.actor(),
                tick, attributes);
        StoredRecord existing = records.get(command.id());
        if (existing != null) {
            if (!existing.actor.equals(command.actor()) || existing.origin != command.origin()) {
                CommandResult denied = rejected(command.id(), CommandCodes.RTS_CORE_015,
                        CommandCodes.MSG_DENIED);
                audit.emit(command, digest, attributeKeys, false, ownerOf(command.name()), denied);
                return denied;
            }
            if (!existing.argsDigest.equals(digest)) {
                CommandResult conflict = rejected(command.id(), CommandCodes.RTS_CORE_014,
                        CommandCodes.MSG_CONFLICT);
                audit.emit(command, digest, attributeKeys, false, ownerOf(command.name()), conflict);
                return conflict;
            }
            if (existing.result != null) {
                audit.emit(command, digest, existing.attributeKeys, true,
                        ownerOf(command.name()), existing.result);
                return existing.result;
            }
            CommandResult open = unresolved(command.id(), CommandCodes.MSG_UNKNOWN_OUTCOME);
            audit.emit(command, digest, existing.attributeKeys, true,
                    ownerOf(command.name()), open);
            return open;
        }
        Optional<CommandRegistry.CommandRegistration> found = registry.find(command.name());
        if (found.isEmpty()) {
            return rejectAndRecord(command, digest, attributeKeys, tick, "core",
                    CommandCodes.RTS_CORE_013, CommandCodes.MSG_UNKNOWN);
        }
        CommandRegistry.CommandRegistration registration = found.get();
        String owner = registration.owner().value();
        boolean allowed;
        try {
            allowed = authorizer.authorize(command, context);
        } catch (Throwable failure) {
            allowed = false;
        }
        if (!allowed) {
            return rejectAndRecord(command, digest, attributeKeys, tick, owner,
                    CommandCodes.RTS_CORE_015, CommandCodes.MSG_DENIED);
        }
        try {
            log.append(scope, CommandRecords.beginLine(command, tick, attributeKeys));
        } catch (Throwable failure) {
            CommandResult failed = unresolved(command.id(), CommandCodes.MSG_RECORD_FAILED);
            audit.emit(command, digest, attributeKeys, false, owner, failed);
            return failed;
        }
        StoredRecord record = StoredRecord.open(command, digest, attributeKeys, tick);
        records.put(command.id(), record);
        CommandResult raw;
        inHandler = true;
        try {
            raw = registration.handler().handle(context, command);
        } catch (Throwable failure) {
            raw = null;
        } finally {
            inHandler = false;
        }
        CommandResult normalized = normalize(command.id(), raw);
        try {
            log.append(scope, CommandRecords.resultLine(command, tick, attributeKeys, normalized));
        } catch (Throwable failure) {
            CommandResult unknown = unresolved(command.id(), CommandCodes.MSG_UNKNOWN_OUTCOME);
            audit.emit(command, digest, attributeKeys, false, owner, unknown);
            return unknown;
        }
        record.result = normalized;
        audit.emit(command, digest, attributeKeys, false, owner, normalized);
        return normalized;
    }

    @Override
    public Optional<CommandResult> lookup(CommandId id) {
        Objects.requireNonNull(id, "id");
        mainThread.assertMainThread("command.lookup");
        if (blocked) {
            return Optional.empty();
        }
        StoredRecord record = records.get(id);
        if (record == null) {
            return Optional.empty();
        }
        if (record.result == null) {
            return Optional.of(unresolved(id, CommandCodes.MSG_UNKNOWN_OUTCOME));
        }
        return Optional.of(record.result);
    }

    private void replay() {
        List<String> lines;
        try {
            lines = log.replay(scope);
            if (lines == null) {
                throw new CommandCodecException("null-replay-list");
            }
            for (String line : lines) {
                Optional<CommandRecords.ParsedRecord> decoded = CommandRecords.decode(line);
                if (decoded.isPresent()) {
                    apply(decoded.get());
                }
            }
        } catch (Throwable failure) {
            records.clear();
            blocked = true;
            audit.emitReplayBlocked();
        }
    }

    private void apply(CommandRecords.ParsedRecord parsed) {
        StoredRecord existing = records.get(parsed.id());
        if (!parsed.resultPhase()) {
            if (existing != null) {
                throw new CommandCodecException("duplicate-begin");
            }
            records.put(parsed.id(), StoredRecord.from(parsed));
            return;
        }
        if (existing == null) {
            if (parsed.result().accepted()) {
                throw new CommandCodecException("accepted-result-without-begin");
            }
            records.put(parsed.id(), StoredRecord.from(parsed));
            return;
        }
        if (existing.result != null) {
            throw new CommandCodecException("duplicate-result");
        }
        if (!existing.matches(parsed)) {
            throw new CommandCodecException("result-begin-mismatch");
        }
        existing.result = parsed.result();
    }

    private CommandResult rejectAndRecord(RtsCommand command, String digest,
            List<String> attributeKeys, long tick, String owner, String code, String messageKey) {
        CommandResult rejection = rejected(command.id(), code, messageKey);
        try {
            log.append(scope, CommandRecords.resultLine(command, tick, attributeKeys, rejection));
        } catch (Throwable failure) {
            CommandResult failed = unresolved(command.id(), CommandCodes.MSG_RECORD_FAILED);
            audit.emit(command, digest, attributeKeys, false, owner, failed);
            return failed;
        }
        records.put(command.id(), StoredRecord.closed(command, digest, attributeKeys, tick, rejection));
        audit.emit(command, digest, attributeKeys, false, owner, rejection);
        return rejection;
    }

    private static CommandResult normalize(CommandId id, CommandResult raw) {
        if (raw == null || !id.equals(raw.id()) || raw.data() == null) {
            return failed(id);
        }
        if (!raw.accepted() && (raw.code().isEmpty() || raw.messageKey().isEmpty())) {
            return failed(id);
        }
        return raw;
    }

    private static boolean validShape(RtsCommand command) {
        if (command.id() == null || command.name() == null || command.args() == null
                || command.origin() == null || command.actor() == null || command.actor().isEmpty()) {
            return false;
        }
        if (!COMMAND_NAME.matcher(command.name()).matches()
                || command.args().size() > MAX_ARGS) {
            return false;
        }
        for (Map.Entry<String, String> entry : command.args().entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || !ARG_KEY.matcher(key).matches() || value == null || value.isEmpty()
                    || value.length() > MAX_ARG_VALUE_LENGTH) {
                return false;
            }
        }
        return true;
    }

    private static List<String> sortedAttributeKeys(Map<String, String> attributes) {
        TreeSet<String> keys = new TreeSet<>();
        for (Map.Entry<String, String> entry : attributes.entrySet()) {
            keys.add(Objects.requireNonNull(entry.getKey(), "attribute key"));
            Objects.requireNonNull(entry.getValue(), "attribute value");
        }
        return List.copyOf(keys);
    }

    private String ownerOf(String commandName) {
        return registry.find(commandName)
                .map(registration -> registration.owner().value())
                .filter(value -> !value.isEmpty())
                .orElse("core");
    }

    private static CommandResult rejected(CommandId id, String code, String messageKey) {
        return new CommandResult(id, false, code, messageKey, Map.of(), 0L);
    }

    private static CommandResult unresolved(CommandId id, String messageKey) {
        return new CommandResult(id, false, CommandCodes.RTS_CORE_016, messageKey, Map.of(), 0L);
    }

    private static CommandResult failed(CommandId id) {
        return new CommandResult(id, false, CommandCodes.RTS_CMD_001, CommandCodes.MSG_FAILED,
                Map.of(), 0L);
    }

    private static final class StoredRecord {

        private final CommandId id;
        private final String name;
        private final CommandOrigin origin;
        private final String actor;
        private final String argsDigest;
        private final long atTick;
        private final List<String> attributeKeys;
        private CommandResult result;

        private StoredRecord(CommandId id, String name, CommandOrigin origin, String actor,
                String argsDigest, long atTick, List<String> attributeKeys, CommandResult result) {
            this.id = id;
            this.name = name;
            this.origin = origin;
            this.actor = actor;
            this.argsDigest = argsDigest;
            this.atTick = atTick;
            this.attributeKeys = List.copyOf(attributeKeys);
            this.result = result;
        }

        private static StoredRecord open(RtsCommand command, String digest,
                List<String> attributeKeys, long atTick) {
            return new StoredRecord(command.id(), command.name(), command.origin(), command.actor(),
                    digest, atTick, attributeKeys, null);
        }

        private static StoredRecord closed(RtsCommand command, String digest,
                List<String> attributeKeys, long atTick, CommandResult result) {
            return new StoredRecord(command.id(), command.name(), command.origin(), command.actor(),
                    digest, atTick, attributeKeys, result);
        }

        private static StoredRecord from(CommandRecords.ParsedRecord parsed) {
            return new StoredRecord(parsed.id(), parsed.name(), parsed.origin(), parsed.actor(),
                    parsed.argsDigest(), parsed.atTick(), parsed.attributeKeys(), parsed.result());
        }

        private boolean matches(CommandRecords.ParsedRecord parsed) {
            return id.equals(parsed.id()) && name.equals(parsed.name())
                    && origin == parsed.origin() && actor.equals(parsed.actor())
                    && argsDigest.equals(parsed.argsDigest());
        }
    }
}
