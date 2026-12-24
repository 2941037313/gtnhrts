package com.gtnhrts.rts.core.module.lifecycle;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Objects;

/** Captured module-level failure; adapters map it to a DiagnosticEvent. */
public record ModuleFailure(ModuleId moduleId, String code, String messageKey, Throwable cause) {

    public ModuleFailure {
        Objects.requireNonNull(moduleId, "moduleId");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
    }
}
