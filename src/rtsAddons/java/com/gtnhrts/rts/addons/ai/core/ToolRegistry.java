package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.AiToolSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/** Owner-scoped deterministic registry; deny-by-default unless a P025-backed authorizer allows AI_TOOL. */
public final class ToolRegistry {
    private final Map<String, AiToolSpec> tools = new LinkedHashMap<>();
    private final Predicate<AiToolSpec> authorizer;
    public ToolRegistry() { this(spec -> false); }
    public ToolRegistry(Predicate<AiToolSpec> authorizer) { this.authorizer = Objects.requireNonNull(authorizer, "authorizer"); }
    public synchronized boolean register(AiToolSpec spec) {
        if (spec == null || tools.containsKey(spec.name())) return false;
        if (!spec.name().startsWith(spec.owner() + ".")) return false;
        boolean allowed;
        try { allowed = authorizer.test(spec); } catch (RuntimeException denied) { allowed = false; }
        if (!allowed) return false;
        tools.put(spec.name(), spec);
        return true;
    }
    public synchronized Optional<AiToolSpec> find(String name) { return Optional.ofNullable(tools.get(name)); }
    public synchronized List<AiToolSpec> all() { return List.copyOf(tools.values()); }
}
