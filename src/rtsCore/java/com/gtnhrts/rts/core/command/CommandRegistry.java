package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Owner-checked command name registry; first registration wins and conflicts never throw. */
public interface CommandRegistry {

    boolean register(String name, ModuleId owner, CommandHandler handler);

    Optional<CommandRegistration> find(String name);

    Set<String> names();

    /** Immutable registration entry returned by {@link #find(String)}. */
    record CommandRegistration(String name, ModuleId owner, CommandHandler handler) {

        public CommandRegistration {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(handler, "handler");
        }
    }
}
