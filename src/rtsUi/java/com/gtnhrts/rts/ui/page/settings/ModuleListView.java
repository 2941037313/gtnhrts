package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** View projection over read-only P028 status/descriptor data plus an activity probe port. */
public final class ModuleListView {
    @FunctionalInterface public interface ActivityPort { boolean hasInFlight(ModuleId id); }
    private static final Set<String> STANDARD_LOCKED = Set.of("core", "automation", "architect", "ui");
    private final List<ModuleRow> rows;
    public ModuleListView(List<ModuleDescriptor> descriptors, List<ModuleStatus> statuses, ActivityPort activity, Set<ModuleId> retainedData) { this(descriptors, statuses, activity, retainedData, ModuleState.UNAVAILABLE, "rts.ui.settings.module.unavailable"); }
    public ModuleListView(List<ModuleDescriptor> descriptors, List<ModuleStatus> statuses, ActivityPort activity, Set<ModuleId> retainedData, ModuleState absentState, String absentKey) {
        Objects.requireNonNull(descriptors); Objects.requireNonNull(statuses); Objects.requireNonNull(activity); Set<ModuleId> retained = retainedData == null ? Set.of() : Set.copyOf(retainedData);
        Map<ModuleId,ModuleStatus> byId = new LinkedHashMap<>(); for (ModuleStatus s : statuses) if (s != null) byId.put(s.id(), s);
        List<ModuleRow> built = new ArrayList<>();
        for (ModuleDescriptor d : descriptors) {
            if (d == null) continue; ModuleStatus s = byId.get(d.id());
            ModuleState state = s == null ? absentState : s.state(); boolean required = d.required() || STANDARD_LOCKED.contains(d.id().value());
            String reason = s == null ? "MODULE_MISSING" : s.reasonCode() == null ? "" : s.reasonCode();
            String messageKey = s == null ? absentKey : s.messageKey() == null ? "" : s.messageKey();
            List<String> missing = s == null ? List.of() : s.missing();
            boolean inFlight; try { inFlight = activity.hasInFlight(d.id()); } catch (RuntimeException probeFailed) { inFlight = true; }
            built.add(new ModuleRow(d.id(), "rts.ui.settings.module." + d.id().value(), d.version(), state, d.defaultEnabled(), state == ModuleState.ENABLED, required, reason, messageKey, inFlight, d.requires(), d.optionalMods(), missing, retained.contains(d.id()) || state == ModuleState.DISABLED));
        }
        built.sort(Comparator.comparing((ModuleRow r) -> !r.id().value().equals("core")).thenComparing(r -> !r.required()).thenComparing(r -> r.id().value()));
        this.rows = List.copyOf(built);
    }
    public List<ModuleRow> rows() { return rows; }
    public Optional<ModuleRow> find(ModuleId id) { return rows.stream().filter(r -> r.id().equals(id)).findFirst(); }
    public ModuleDetailView detail(ModuleId id) { return new ModuleDetailView(find(id).orElseThrow(() -> new IllegalArgumentException("unknown module"))); }
}
