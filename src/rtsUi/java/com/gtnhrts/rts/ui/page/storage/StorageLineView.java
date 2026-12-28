package com.gtnhrts.rts.ui.page.storage;

import com.gtnhrts.rts.api.plan.LineMode;
import java.util.List;
import java.util.Objects;

/** Read-only production-line and external-IO binding view; contains no coordinates or inventory. */
public final class StorageLineView {
    public record QueueSummary(String queueId, int entries, int confirmedDone, int targetCount, boolean running,
            boolean paused, boolean unknown, boolean outputBlocked) {
        public QueueSummary {
            queueId = queueId == null ? "" : queueId;
            if (entries < 0 || confirmedDone < 0 || targetCount < 0) throw new IllegalArgumentException("queue counts");
        }
    }

    public record Binding(String bindingId, String lineId, String endpointId, String containerRef,
            String baselineStatus, boolean bound, boolean unknown) {
        public Binding {
            if (bindingId == null || bindingId.isBlank() || lineId == null || lineId.isBlank()
                    || endpointId == null || endpointId.isBlank() || containerRef == null)
                throw new IllegalArgumentException("binding identity required");
            baselineStatus = baselineStatus == null ? "" : baselineStatus;
        }
    }

    public record Line(String lineId, String name, LineMode mode, boolean enabled, QueueSummary queue,
            List<Binding> bindings, boolean readOnly, boolean unknown) {
        public Line {
            if (lineId == null || lineId.isBlank() || name == null) throw new IllegalArgumentException("line identity");
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(queue, "queue");
            bindings = List.copyOf(Objects.requireNonNull(bindings, "bindings"));
            for (Binding binding : bindings) Objects.requireNonNull(binding, "binding");
        }
        public boolean passive() { return mode == LineMode.PASSIVE; }
    }

    public record Snapshot(String revision, List<Line> lines, boolean available, String reasonKey) {
        public Snapshot {
            Objects.requireNonNull(revision, "revision");
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
            for (Line line : lines) Objects.requireNonNull(line, "line");
            reasonKey = reasonKey == null ? "" : reasonKey;
        }
    }

    @FunctionalInterface
    public interface Source { Snapshot read(); }

    private final Source source;
    private Snapshot snapshot = new Snapshot("", List.of(), true, "");
    private boolean unavailable;

    public StorageLineView(Source source) { this.source = Objects.requireNonNull(source, "source"); }

    public Snapshot refresh() {
        Snapshot next;
        try { next = source.read(); } catch (RuntimeException failure) { next = null; }
        if (next == null) { unavailable = true; return snapshot; }
        snapshot = next;
        unavailable = !next.available();
        return snapshot;
    }

    public Snapshot snapshot() { return snapshot; }
    public boolean unavailable() { return unavailable; }
    public List<Line> visible(StorageViewState state) {
        if (unavailable) return List.of();
        String mode = state == null ? "" : state.filter(StorageViewState.FILTER_MODE);
        if (mode.isEmpty()) return snapshot.lines();
        return snapshot.lines().stream().filter(line -> line.mode().name().equals(mode)).toList();
    }
    public List<Line> lines() { return snapshot.lines(); }
    public Line find(String lineId) {
        for (Line line : snapshot.lines()) if (line.lineId().equals(lineId)) return line;
        return null;
    }
    public String placeholderKey() {
        if (unavailable) return snapshot.reasonKey().isBlank() ? "rts.ui.storage.catalog.unavailable" : snapshot.reasonKey();
        return snapshot.lines().isEmpty() ? "rts.ui.storage.empty.noLines" : "";
    }
    public static String modeKey(LineMode mode) {
        if (mode == null) return "rts.ui.storage.line.unbound";
        return switch (mode) {
            case PROXY -> "rts.ui.storage.line.mode.proxy";
            case BLACK_BOX -> "rts.ui.storage.line.mode.blackbox";
            case PASSIVE -> "rts.ui.storage.line.mode.passive";
        };
    }
    public static String bindingPlaceholder(Binding binding) {
        return binding == null || !binding.bound() ? "rts.ui.storage.line.unbound" : "";
    }
    public static boolean passiveObservationOnly(Line line) {
        return line != null && line.mode() == LineMode.PASSIVE;
    }
}
