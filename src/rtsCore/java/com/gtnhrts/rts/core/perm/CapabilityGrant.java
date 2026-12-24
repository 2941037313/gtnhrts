package com.gtnhrts.rts.core.perm;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Immutable grant. The compact constructor rejects malformed declarations with IAE. */
public record CapabilityGrant(
        PermissionSubject subject,
        Set<String> capabilities,
        Set<String> namespaces,
        Set<String> commands) {

    private static final String COMMAND_NAME = "[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+";
    private static final String COMMAND_PREFIX = "[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*";

    public CapabilityGrant {
        Objects.requireNonNull(subject, "subject");
        capabilities = copyNamed(capabilities, "capabilities");
        if (capabilities.isEmpty()) {
            throw new IllegalArgumentException("capabilities must not be empty");
        }
        Set<String> allowed = subject.kind() == SubjectKind.PLAYER
                ? Capabilities.allowedForPlayer()
                : Capabilities.allowedForModule();
        for (String capability : capabilities) {
            if (!Capabilities.isKnown(capability) || !allowed.contains(capability)) {
                throw new IllegalArgumentException("unknown or disallowed capability: " + capability);
            }
        }
        namespaces = copyNamed(namespaces, "namespaces");
        if (subject.kind() == SubjectKind.PLAYER) {
            if (!namespaces.isEmpty()) {
                throw new IllegalArgumentException("a player grant has no namespaces");
            }
        } else {
            for (String namespace : namespaces) {
                if (!Capabilities.ownsNamespace(subject.moduleId(), namespace)) {
                    throw new IllegalArgumentException("namespace is not owned by module");
                }
            }
        }
        commands = copyNamed(commands, "commands");
        for (String command : commands) {
            validateCommand(subject, command);
        }
        if (capabilities.contains(Capabilities.HTTP_ROUTE)
                && !(subject.kind() == SubjectKind.MODULE && "ai".equals(subject.moduleId().value()))) {
            throw new IllegalArgumentException("http.route is reserved to the ai module");
        }
    }

    private static void validateCommand(PermissionSubject subject, String command) {
        boolean core = subject.kind() == SubjectKind.MODULE && "core".equals(subject.moduleId().value());
        if ("*".equals(command)) {
            if (subject.kind() != SubjectKind.PLAYER && !core) {
                throw new IllegalArgumentException("only the player baseline or core may use *");
            }
            return;
        }
        String base;
        if (command.endsWith(".*")) {
            base = command.substring(0, command.length() - 2);
            if (!base.matches(COMMAND_PREFIX)) {
                throw new IllegalArgumentException("malformed command prefix");
            }
        } else {
            base = command;
            if (!command.matches(COMMAND_NAME)) {
                throw new IllegalArgumentException("malformed command name");
            }
        }
        String adminProbe = command.endsWith(".*") ? base + "." : base;
        if (subject.kind() == SubjectKind.MODULE && Capabilities.isAdminCommand(adminProbe)) {
            throw new IllegalArgumentException("module whitelist may not name administrative commands");
        }
    }

    private static Set<String> copyNamed(Set<String> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        for (String value : source) {
            Objects.requireNonNull(value, name + " entry");
            if (value.isEmpty()) {
                throw new IllegalArgumentException(name + " entries must not be empty");
            }
            copy.add(value);
        }
        return Collections.unmodifiableSet(copy);
    }

    public boolean hasCapability(String capability) {
        return capabilities.contains(capability);
    }

    public boolean allowsCommand(String commandName) {
        for (String command : commands) {
            if ("*".equals(command) || command.equals(commandName)) {
                return true;
            }
            if (command.endsWith(".*")
                    && commandName.startsWith(command.substring(0, command.length() - 1))) {
                return true;
            }
        }
        return false;
    }
}
