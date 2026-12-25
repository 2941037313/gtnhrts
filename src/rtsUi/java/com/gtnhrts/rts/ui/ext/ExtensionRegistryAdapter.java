package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ext.*;
import com.gtnhrts.rts.api.module.*;
import java.util.*;

/**
 * Read-only bridge over P007 ExtensionRegistry. P007 has no module-state/authority query, so
 * explicit read-only ports are required; this adapter never contributes, executes or mutates it.
 */
public final class ExtensionRegistryAdapter {
    @FunctionalInterface public interface ModuleStateSource { ModuleState state(ModuleId module); }
    @FunctionalInterface public interface Authorization { boolean permitted(ModuleId module); }
    public static final ModuleStateSource NO_STATE = id -> null;
    public static final Authorization DENY_ALL = id -> false;
    private final ExtensionRegistry registry;
    private final ModuleStateSource states;
    private final Authorization authorization;
    private final DiagnosticSink diagnostics;
    public ExtensionRegistryAdapter(ExtensionRegistry registry, ModuleStateSource states, Authorization authorization,
            DiagnosticSink diagnostics) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.states = states == null ? NO_STATE : states;
        this.authorization = authorization == null ? DENY_ALL : authorization;
        this.diagnostics = diagnostics;
    }
    public ContributionIndex read(ModuleId caller) {
        ContributionIndex index = new ContributionIndex();
        for (ExtensionPoint<?> point : UiExtensionPoints.ALL) readPoint(point, caller, index);
        return index;
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void readPoint(ExtensionPoint<?> point, ModuleId caller, ContributionIndex index) {
        List<Contribution<?>> raw;
        try { raw = new ArrayList<>((List) registry.contributions(point)); }
        catch (RuntimeException | LinkageError failure) { reject(point.id(), "registryError", null); return; }
        for (Contribution<?> contribution : raw) {
            if (contribution == null) { reject(point.id(), "nullContribution", null); continue; }
            String reason = ContributionValidator.validate(contribution, point, caller, states.state(contribution.owner()));
            if (reason == null && !authorization.permitted(contribution.owner())) reason = "unauthorized";
            if (reason != null) { reject(point.id(), reason, contribution.owner()); continue; }
            if (!index.add(contribution)) reject(point.id(), "duplicateOrConflict", contribution.owner());
        }
    }
    private void reject(String pointId, String reason, ModuleId owner) {
        if (diagnostics == null) return;
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("reason", reason); fields.put("point", pointId);
        fields.put("owner", owner == null ? "" : owner.value());
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.ext", ContributionValidator.REJECT_CODE, Severity.WARN,
                ContributionValidator.REJECT_KEY, "ui-ext", fields, null, null)); } catch (RuntimeException ignored) { }
    }
}
