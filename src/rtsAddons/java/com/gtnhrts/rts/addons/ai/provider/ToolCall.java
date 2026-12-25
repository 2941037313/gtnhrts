package com.gtnhrts.rts.addons.ai.provider;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.util.Objects;

/** Complete provider tool call only: arguments must be a parsed JSON object. */
public record ToolCall(String id, String name, String argumentsJson) {
    public ToolCall {
        Objects.requireNonNull(id, "id"); Objects.requireNonNull(name, "name"); Objects.requireNonNull(argumentsJson, "argumentsJson");
        if (!id.matches("[A-Za-z0-9_.:-]{1,128}") || !name.matches("[A-Za-z0-9_.-]{1,64}") || argumentsJson.length() > 16_384)
            throw new IllegalArgumentException("invalid tool call");
        try { if (!(CanonicalJson.parse(argumentsJson) instanceof Json.Obj)) throw new IllegalArgumentException(); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("incomplete or invalid tool arguments"); }
    }
}
