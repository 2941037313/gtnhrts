package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.*;

/** UI-only command description. There is deliberately no handler, argument value or token field. */
public record UiCommandContribution(String type, ModuleId owner, String labelKey, List<String> argKeys,
        boolean dangerous, boolean requiresConfirm) {
    public UiCommandContribution {
        Objects.requireNonNull(type, "type"); Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(labelKey, "labelKey");
        argKeys = Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(argKeys, "argKeys")));
    }
}
