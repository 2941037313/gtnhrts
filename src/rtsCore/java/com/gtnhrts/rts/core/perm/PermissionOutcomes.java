package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandResult;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Maps a denied authorization decision to the first sanitized CommandResult. */
public final class PermissionOutcomes {

    private PermissionOutcomes() {
    }

    public static CommandResult commandDenied(
            CommandId id, PermissionDecision decision, long revision) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(decision, "decision");
        if (!decision.denied()) {
            throw new IllegalArgumentException("commandDenied requires a denied decision");
        }
        Map<String, String> data = new LinkedHashMap<>();
        data.put("deny", decision.reasonCode());
        data.put("capability", decision.capability());
        data.put("subject", decision.subjectRef());
        data.put("policyRevision", Long.toString(decision.policyRevision()));
        return new CommandResult(id, false, PermissionCodes.COMMAND_DENIED, decision.messageKey(),
                Collections.unmodifiableMap(data), revision);
    }
}
