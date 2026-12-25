package com.gtnhrts.rts.automation.interact.diag;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.world.Observation;
import java.util.*;

/** Read-only same-tick facts assembled by P041/P042/P043/P046/P049; contains no live port. */
public record InteractionDiagFacts(String sessionId, String operationId, InteractionDiagPhase phase, String reasonCode,
        WindowEvidence window, ClickReceipt click, CloseReceipt close, Observation observation, ControlOwner controlOwner,
        long observedAtTick, Map<String, String> extra) {
    private static final Set<String> EXTRA_KEYS = Set.of("stage", "code", "attempt");
    public InteractionDiagFacts {
        Objects.requireNonNull(sessionId, "sessionId");
        if (sessionId.isBlank()) throw new IllegalArgumentException("sessionId required");
        Objects.requireNonNull(phase, "phase");
        if (observedAtTick < 0L) throw new IllegalArgumentException("observedAtTick must be >= 0");
        operationId = operationId == null ? "" : operationId;
        if (reasonCode != null) {
            if (reasonCode.isBlank() || !InteractionDiagCodes.isKnown(reasonCode))
                throw new IllegalArgumentException("unknown interaction diagnostic code");
        }
        if (extra == null) extra = Map.of();
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (String key : extra.keySet()) if (key == null || !EXTRA_KEYS.contains(key))
            throw new IllegalArgumentException("invalid extra diagnostic field");
        for (String key : List.of("stage", "code", "attempt")) {
            if (!extra.containsKey(key)) continue;
            String value = extra.get(key);
            if (value == null || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0
                    || value.indexOf(',') >= 0 || value.length() > 64)
                throw new IllegalArgumentException("invalid extra diagnostic field");
            copy.put(key, value);
        }
        extra = Collections.unmodifiableMap(copy);
    }
}
