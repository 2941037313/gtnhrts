package com.gtnhrts.rts.automation.production.line.store;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.production.line.store.LineBindingValidator.Rejection;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.LoadState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Read-only live reconciliation after restart/relogin. Each recover/confirmed/snapshot call pulls a
 * fresh P029 world snapshot and P055 topology through LiveView and asks the injected LiveCheck for
 * site-specific facts (machine/container type, loops/shared groups). No store record is modified;
 * only CONFIRMED+enabled non-passive bindings are returned by confirmedBindings().
 */
public final class LineRecoveryService {
    public enum Status {
        CONFIRMED,
        STALE,
        MISSING
    }

    /**
     * Facts checked by a live adapter. located/portsPresent/machinePresent false means MISSING;
     * a present but differing type/port/group/external container is STALE. reasons are stable tokens.
     */
    public record LiveResult(boolean located, boolean machinePresent, boolean machineTypeMatches,
            boolean portsPresent, boolean portsMatch, boolean loopAndSharedGroupSafe,
            boolean externalIoMatches, List<String> reasons) {
        public LiveResult {
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
        }

        public static LiveResult healthy() {
            return new LiveResult(true, true, true, true, true, true, true, List.of());
        }

        public boolean allMatched() {
            return located && machinePresent && machineTypeMatches && portsPresent && portsMatch
                    && loopAndSharedGroupSafe && externalIoMatches;
        }
    }

    @FunctionalInterface
    public interface LiveCheck {
        LiveResult check(LineBinding binding, List<ExternalIoBinding> externalIo, WorldSnapshot world,
                PortTopology topology);
    }

    @FunctionalInterface
    public interface LiveView {
        LiveObservation current();
    }

    /** One fresh observation batch; either component may be null when that live source is unavailable. */
    public record LiveObservation(WorldSnapshot world, PortTopology topology) {
    }

    public record Entry(String lineId, Status status, LineBinding binding, List<ExternalIoBinding> externalIo,
            List<String> reasons, boolean enabled) {
        public Entry {
            Objects.requireNonNull(lineId, "lineId");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(binding, "binding");
            externalIo = List.copyOf(Objects.requireNonNull(externalIo, "externalIo"));
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
        }

        public boolean usable() {
            return enabled && status == Status.CONFIRMED && binding.mode() != LineMode.PASSIVE;
        }
    }

    public record Report(ScopeId scope, long storeRevision, long worldRevision, long topologyRevision,
            List<Entry> entries, LoadState bindingStoreState, LoadState externalStoreState) {
        public Report {
            Objects.requireNonNull(scope, "scope");
            entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
            Objects.requireNonNull(bindingStoreState, "bindingStoreState");
            Objects.requireNonNull(externalStoreState, "externalStoreState");
        }

        /** Only enabled, live-confirmed, non-passive bindings; never cached records or passive outputs. */
        public List<LineBinding> confirmedBindings() {
            return entries.stream().filter(Entry::usable).map(Entry::binding).toList();
        }

        public List<Entry> stale() {
            return entries.stream().filter(e -> e.status() == Status.STALE).toList();
        }

        public List<Entry> missing() {
            return entries.stream().filter(e -> e.status() == Status.MISSING).toList();
        }

        public Optional<Entry> entry(String lineId) {
            return entries.stream().filter(e -> e.lineId().equals(lineId)).findFirst();
        }

        public List<ExternalIoBinding> confirmedExternalIo() {
            return entries.stream().filter(Entry::usable).flatMap(e -> e.externalIo().stream()).toList();
        }
    }

    private final LineBindingStore bindings;
    private final ExternalIoStore externalIo;
    private final LiveView live;
    private final LiveCheck check;
    private final DiagnosticSink sink;
    private final AtomicLong diagnosticsSeq = new AtomicLong();

    public LineRecoveryService(LineBindingStore bindings, ExternalIoStore externalIo, LiveView live,
            LiveCheck check, DiagnosticSink sink) {
        this.bindings = Objects.requireNonNull(bindings, "bindings");
        this.externalIo = Objects.requireNonNull(externalIo, "externalIo");
        this.live = Objects.requireNonNull(live, "live");
        this.check = Objects.requireNonNull(check, "check");
        this.sink = Objects.requireNonNull(sink, "sink");
        if (!bindings.scope().equals(externalIo.scope())) {
            throw new IllegalArgumentException("binding and external-io stores must use the same scope");
        }
    }

    /** Pulls live world/topology now; never returns cached recovery status. */
    public Report recover(ScopeId requested) {
        ScopeId scope = bindings.scope();
        if (!scope.equals(Objects.requireNonNull(requested, "requested"))) {
            throw new IllegalArgumentException("recovery scope does not match store scope");
        }
        LineBindingStore.Snapshot bindingSnapshot = bindings.snapshot();
        ExternalIoStore.Snapshot externalSnapshot = externalIo.snapshot();
        if (bindingSnapshot.state() != LoadState.READY) {
            return new Report(scope, bindingSnapshot.revision(), -1L, -1L, List.of(), bindingSnapshot.state(),
                    externalSnapshot.state());
        }
        LiveObservation observation;
        try {
            observation = live.current();
        } catch (RuntimeException unavailable) {
            observation = null;
        }
        WorldSnapshot world = observation == null ? null : observation.world();
        PortTopology topology = observation == null ? null : observation.topology();
        long worldRevision = world == null ? -1L : world.revision();
        long topologyRevision = topology == null ? -1L : topology.revision();
        List<Entry> entries = new ArrayList<>();
        for (LineBinding binding : bindingSnapshot.bindings()) {
            List<ExternalIoBinding> rows = externalSnapshot.externalIo().stream()
                    .filter(e -> e.lineId().equals(binding.lineId())).toList();
            entries.add(evaluate(binding, rows, world, topology, externalSnapshot.state()));
        }
        for (ExternalIoBinding orphan : externalSnapshot.externalIo()) {
            if (bindingSnapshot.bindings().stream().noneMatch(b -> b.lineId().equals(orphan.lineId()))) {
                Map<String, String> fields = new LinkedHashMap<>();
                fields.put("lineId", orphan.lineId());
                fields.put("bindingId", orphan.bindingId());
                fields.put("status", Status.MISSING.name());
                fields.put("reasons", "external_line_missing");
                emit("recovery-missing", Severity.WARN, fields);
            }
        }
        return new Report(scope, bindingSnapshot.revision(), worldRevision, topologyRevision, entries,
                bindingSnapshot.state(), externalSnapshot.state());
    }

    /** Read model includes stored records plus fresh recovery status for each record. */
    public Report snapshot(ScopeId scope) {
        return recover(scope);
    }

    /** Fresh live-confirmed projection; safe read-only input for P070/P073/P111 planning gates. */
    public List<LineBinding> confirmed(ScopeId scope) {
        return recover(scope).confirmedBindings();
    }

    private Entry evaluate(LineBinding binding, List<ExternalIoBinding> rows, WorldSnapshot world,
            PortTopology topology, LoadState externalState) {
        List<String> reasons = new ArrayList<>();
        Status status;
        Optional<Rejection> invalid = LineBindingValidator.validateBinding(binding);
        if (invalid.isPresent()) {
            status = Status.STALE;
            reasons.add("invalid_binding:" + invalid.get().detail());
        } else if (binding.mode() == LineMode.PASSIVE) {
            status = Status.STALE;
            reasons.add("passive_read_only_no_supply");
        } else {
            if (externalState != LoadState.READY) reasons.add("external_store_" + externalState.name().toLowerCase());
            LineBindingValidator.Accepted<ExternalIoBinding> validExternal =
                    LineBindingValidator.validateExternalIos(rows, Map.of(binding.lineId(), binding));
            if (!validExternal.rejected().isEmpty()) {
                reasons.add("external_binding_invalid");
            }
            if (world == null) reasons.add("live_world_unavailable");
            if (topology == null) reasons.add("live_topology_unavailable");
            if (!reasons.isEmpty()) {
                status = Status.STALE;
            } else {
                LiveResult result;
                try {
                    result = check.check(binding, validExternal.accepted(), world, topology);
                } catch (RuntimeException failure) {
                    result = null;
                }
                if (result == null) {
                    status = Status.STALE;
                    reasons.add("live_check_unavailable");
                } else if (!result.located()) {
                    status = Status.MISSING;
                    reasons.add("binding_not_located");
                    reasons.addAll(result.reasons());
                } else if (!result.machinePresent()) {
                    status = Status.MISSING;
                    reasons.add("machine_missing");
                    reasons.addAll(result.reasons());
                } else if (!result.portsPresent()) {
                    status = Status.MISSING;
                    reasons.add("ports_missing");
                    reasons.addAll(result.reasons());
                } else if (!result.allMatched()) {
                    status = Status.STALE;
                    if (!result.machineTypeMatches()) reasons.add("machine_type_drift");
                    if (!result.portsMatch()) reasons.add("port_drift");
                    if (!result.loopAndSharedGroupSafe()) reasons.add("loop_or_shared_group_conflict");
                    if (!result.externalIoMatches()) reasons.add("external_container_drift");
                    reasons.addAll(result.reasons());
                } else {
                    status = Status.CONFIRMED;
                }
            }
        }
        List<String> unique = List.copyOf(new LinkedHashSet<>(reasons));
        Entry entry = new Entry(binding.lineId(), status, binding, rows, unique, binding.enabled());
        if (status != Status.CONFIRMED && binding.enabled() && binding.mode() != LineMode.PASSIVE) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("lineId", binding.lineId());
            fields.put("status", status.name());
            fields.put("reasons", String.join(",", unique));
            emit(status == Status.MISSING ? "recovery-missing" : "recovery-stale", Severity.WARN, fields);
        }
        return entry;
    }

    private void emit(String token, Severity severity, Map<String, String> fields) {
        sink.emit(new DiagnosticEvent(diagnosticsSeq.incrementAndGet(), 0L, "automation.production.line.store",
                "rts.automation.production.line.store." + token, severity, "recover", "line-store", fields, null, null));
    }
}
