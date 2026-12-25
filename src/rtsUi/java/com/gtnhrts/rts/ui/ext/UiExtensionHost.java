package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ext.*;
import com.gtnhrts.rts.api.module.*;
import java.util.*;

/** Instance-level extension host; it only reads P007 contributions and filters by live module snapshot. */
public final class UiExtensionHost {
    private final ExtensionRegistry registry;
    private final ModuleId caller;
    private final ExtensionRegistryAdapter.ModuleStateSource states;
    private final ExtensionRegistryAdapter.Authorization authorization;
    private final DiagnosticSink diagnostics;
    private final UiBackendRegistry backends;
    private final Set<ModuleId> suppressed = new LinkedHashSet<>();
    private ContributionIndex index = new ContributionIndex();
    private UiExtensionHost(ExtensionRegistry registry, ModuleId caller, ExtensionRegistryAdapter.ModuleStateSource states,
            ExtensionRegistryAdapter.Authorization authorization, DiagnosticSink diagnostics, UiBackendRegistry backends) {
        this.registry = Objects.requireNonNull(registry, "registry"); this.caller = caller;
        this.states = states == null ? ExtensionRegistryAdapter.NO_STATE : states;
        this.authorization = authorization == null ? ExtensionRegistryAdapter.DENY_ALL : authorization;
        this.diagnostics = diagnostics;
        this.backends = backends;
        refresh();
    }
    public static UiExtensionHost attach(ExtensionRegistry registry, ModuleId caller,
            ExtensionRegistryAdapter.ModuleStateSource states, ExtensionRegistryAdapter.Authorization authorization,
            DiagnosticSink diagnostics) {
        return new UiExtensionHost(registry, caller, states, authorization, diagnostics, null);
    }
    /** Gate extension reading on a startup backend selection; no UI keeps every entry unloaded/hidden. */
    public static UiExtensionHost attach(ExtensionRegistry registry, ModuleId caller,
            ExtensionRegistryAdapter.ModuleStateSource states, ExtensionRegistryAdapter.Authorization authorization,
            DiagnosticSink diagnostics, UiBackendRegistry backends) {
        return new UiExtensionHost(registry, caller, states, authorization, diagnostics, backends);
    }
    /** Explicit refresh only; callers wire P008/P115 state changes here, no listener/thread/polling. */
    public void refresh() {
        if (backends != null) {
            UiBackendSelection selected = backends.select();
            if (!selected.uiAvailable()) { index = new ContributionIndex(); return; }
        }
        ExtensionRegistryAdapter.ModuleStateSource live = id -> suppressed.contains(id) ? null : states.state(id);
        ExtensionRegistryAdapter.Authorization allowed = id -> !suppressed.contains(id) && authorization.permitted(id);
        index = new ExtensionRegistryAdapter(registry, live, allowed, diagnostics).read(caller);
    }
    public ContributionIndex index() { return index; }
    public List<Contribution<UiPageContribution>> pages() { return index.pages(); }
    public List<Contribution<UiPanelContribution>> panels() { return index.panels(); }
    public List<Contribution<UiOverlayContribution>> overlays() { return index.overlays(); }
    public List<Contribution<UiCommandContribution>> commands() { return index.commands(); }
    public boolean suppressed(ModuleId owner) { return suppressed.contains(owner); }
    /** Hides/removes active index entries without touching P007/P008 data or re-registering anything. */
    public int disable(ModuleId owner) {
        if (owner == null) return 0;
        int before = index.size(); suppressed.add(owner); refresh();
        int removed = before - index.size();
        if (removed < 0) removed = 0;
        return removed;
    }
    public boolean enable(ModuleId owner) {
        if (owner == null || !suppressed.remove(owner)) return false;
        refresh(); return true;
    }
}
