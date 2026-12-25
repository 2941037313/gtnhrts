package com.gtnhrts.rts.addons.ai.provider;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.util.Objects;

public record ProviderTool(String name, String description, String parametersJson) {
    public ProviderTool {
        Objects.requireNonNull(name, "name"); Objects.requireNonNull(description, "description"); Objects.requireNonNull(parametersJson, "parametersJson");
        if (!name.matches("[A-Za-z0-9_.-]{1,64}") || description.length() > 1024 || parametersJson.length() > 8192) throw new IllegalArgumentException("invalid tool definition");
        try { if (!(CanonicalJson.parse(parametersJson) instanceof Json.Obj)) throw new IllegalArgumentException("schema object required"); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("invalid tool schema"); }
    }
}
