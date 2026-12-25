package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.AiToolSpec;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.Capabilities;
import com.gtnhrts.rts.core.perm.ModuleCheck;
import com.gtnhrts.rts.core.perm.PermissionDecision;
import com.gtnhrts.rts.core.perm.PermissionService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Owner-scoped deterministic registry; deny-by-default unless a P025-backed authorizer allows AI_TOOL. */
public final class ToolRegistry {
    private final Map<String, AiToolSpec> tools = new LinkedHashMap<>();
    private final PermissionService permissions;
    private final List<String> denialCodes = new ArrayList<>();
    /** Real P025 authorization; null means deny all registrations. */
    public ToolRegistry() { this.permissions = null; }
    public ToolRegistry(PermissionService permissions) { this.permissions = Objects.requireNonNull(permissions, "permissions"); }
    public synchronized boolean register(AiToolSpec spec) {
        if (spec == null || tools.containsKey(spec.name())) return false;
        if (!spec.name().startsWith(spec.owner() + ".")) return false;
        if (permissions == null) { denialCodes.add("RTS-PERM-002"); return false; }
        String namespace = spec.owner().equals("ai") ? "rts.ai/tools/" + spec.name() : spec.owner() + "/ai.tools/" + spec.name();
        PermissionDecision decision;
        try { decision = permissions.checkModule(new ModuleCheck(new ModuleId(spec.owner()), Capabilities.AI_TOOL, namespace)); }
        catch (RuntimeException failure) { decision = null; }
        if (decision == null || !decision.allowed()) { denialCodes.add(decision == null ? "RTS-PERM-008" : decision.reasonCode()); return false; }
        tools.put(spec.name(), spec);
        return true;
    }
    public synchronized Optional<AiToolSpec> find(String name) { return Optional.ofNullable(tools.get(name)); }
    public synchronized List<AiToolSpec> all() { return List.copyOf(tools.values()); }
    /** Stable P025 denial reason codes, never raw arguments or exception text. */
    public synchronized List<String> denialCodes() { return List.copyOf(denialCodes); }
}
