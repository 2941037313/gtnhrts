package com.gtnhrts.rts.api.build;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Read-only capability probe result for a build tool. The frozen P006 rules are enforced here: a
 * read-only tool can never execute ({@code readOnly => !canExecute}) and a non-empty
 * {@code deniedReasons} list is a hard denial that requires {@code canExecute=false}. The other
 * fields are observed probe facts (tier, range, stored charge, energy sufficiency, modes) and are
 * not promises of execution. Collections are immutable copies.
 */
public record ToolCapability(
        ToolKind kind,
        boolean readOnly,
        boolean canExecute,
        int tier,
        int rangeBlocks,
        long charge,
        boolean energySufficient,
        Set<String> modes,
        List<String> deniedReasons) {

    public ToolCapability {
        Objects.requireNonNull(kind, "kind");
        modes = Set.copyOf(Objects.requireNonNull(modes, "modes"));
        deniedReasons = List.copyOf(Objects.requireNonNull(deniedReasons, "deniedReasons"));
        if (readOnly && canExecute) {
            throw new IllegalArgumentException("a read-only tool cannot execute");
        }
        if (!deniedReasons.isEmpty() && canExecute) {
            throw new IllegalArgumentException("canExecute must be false when deniedReasons is non-empty");
        }
    }
}
