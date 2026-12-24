package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * In-memory command registry populated by module {@code onLoad} hooks on the main thread. Invalid
 * or duplicate registrations retain the first entry and emit {@code RTS-MOD-010} without throwing
 * through the module loader.
 */
public final class CommandRegistryImpl implements CommandRegistry {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)+");

    private final Map<String, CommandRegistration> registrations = new LinkedHashMap<>();
    private final DiagnosticSink diagnostics;

    public CommandRegistryImpl(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    @Override
    public synchronized boolean register(String name, ModuleId owner, CommandHandler handler) {
        if (name == null || !NAME.matcher(name).matches()) {
            deny(owner, "invalid-name", name);
            return false;
        }
        if (owner == null) {
            deny(null, "null-owner", name);
            return false;
        }
        if (handler == null) {
            deny(owner, "null-handler", name);
            return false;
        }
        if (registrations.containsKey(name)) {
            deny(owner, "duplicate-name", name);
            return false;
        }
        registrations.put(name, new CommandRegistration(name, owner, handler));
        return true;
    }

    @Override
    public synchronized Optional<CommandRegistration> find(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(registrations.get(name));
    }

    @Override
    public synchronized Set<String> names() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(registrations.keySet()));
    }

    private void deny(ModuleId owner, String detail, String commandName) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("detail", detail);
        fields.put("messageKey", "rts.core.module.registrationDenied");
        if (commandName != null && commandName.length() <= 128) {
            fields.put("command", commandName);
        }
        DiagnosticEvent event = new DiagnosticEvent(0L, 0L, owner == null ? "core" : owner.value(),
                CommandCodes.RTS_MOD_010, Severity.WARN, null, "module", fields, null, null);
        try {
            diagnostics.emit(event);
        } catch (Throwable ignored) {
            // Registration reporting must never escape into a module loader or replace the first registration.
        }
    }
}
