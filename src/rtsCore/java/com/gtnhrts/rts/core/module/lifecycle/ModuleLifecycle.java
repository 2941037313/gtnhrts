package com.gtnhrts.rts.core.module.lifecycle;

import com.gtnhrts.rts.api.module.ModuleState;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Explicit state-transition guard for the module lifecycle. */
public final class ModuleLifecycle {

    private ModuleLifecycle() {}

    public static void transition(ModuleEntry entry, ModuleState target, String reasonCode,
            String messageKey, List<String> missing, boolean restartRequired) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(missing, "missing");
        if (entry.state() != target && !allowed(entry.state()).contains(target)) {
            throw new IllegalStateException("illegal module transition " + entry.state() + " -> " + target);
        }
        entry.apply(target, reasonCode, messageKey, missing, restartRequired);
    }

    public static boolean isTerminal(ModuleState state) {
        return state == ModuleState.FAILED || state == ModuleState.UNAVAILABLE;
    }

    public static boolean isRunnable(ModuleState state) {
        return state == ModuleState.ENABLED;
    }

    private static Set<ModuleState> allowed(ModuleState from) {
        return switch (from) {
            case DISCOVERED -> EnumSet.of(ModuleState.DISABLED, ModuleState.LOADING,
                    ModuleState.UNAVAILABLE, ModuleState.FAILED);
            case LOADING -> EnumSet.of(ModuleState.ENABLED, ModuleState.FAILED,
                    ModuleState.UNAVAILABLE);
            case ENABLED -> EnumSet.of(ModuleState.STOPPING, ModuleState.FAILED);
            case STOPPING -> EnumSet.of(ModuleState.DISABLED, ModuleState.FAILED);
            case DISABLED, FAILED, UNAVAILABLE -> EnumSet.noneOf(ModuleState.class);
        };
    }
}
