package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Projection of P028 descriptor/status plus UI activity flags; never contains a module instance. */
public record ModuleRow(ModuleId id, String nameKey, String version, ModuleState state, boolean defaultEnabled,
        boolean enabled, boolean required, String reasonCode, String messageKey, boolean hasInFlight,
        Set<ModuleId> requires, Set<String> optionalMods, List<String> missing, boolean dataRetained) {
    public ModuleRow {
        Objects.requireNonNull(id); Objects.requireNonNull(nameKey); Objects.requireNonNull(version); Objects.requireNonNull(state);
        reasonCode = reasonCode == null ? "" : reasonCode; messageKey = messageKey == null ? "" : messageKey;
        requires = Set.copyOf(Objects.requireNonNull(requires)); optionalMods = Set.copyOf(Objects.requireNonNull(optionalMods));
        missing = List.copyOf(Objects.requireNonNull(missing));
    }
    public boolean unavailable() { return state == ModuleState.UNAVAILABLE; }
}
